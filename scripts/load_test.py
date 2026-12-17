import argparse
import json
import statistics
import time
import urllib.error
import urllib.request
import uuid
from collections import Counter
from concurrent.futures import ThreadPoolExecutor, as_completed

JOHN_ID = "22222222-2222-2222-2222-222222222222"
EICAR_PAYLOAD = b"X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*"


def build_sample_file(index: int, shared_template: bytes) -> tuple[str, str, bytes]:
    mode = index % 6
    if mode == 0:
        return (
            f"shared_contract_{index % 3}.txt",
            "text/plain",
            shared_template + f"_variant_{index % 3}".encode("utf-8"),
        )
    if mode == 1:
        body = f"Quarterly report #{index} - all financial figures verified.".encode("utf-8")
        return f"report_{index}.txt", "text/plain", body
    if mode == 2:
        body = f"<html><body><h1>Notice {index}</h1><script>alert({index})</script></body></html>".encode("utf-8")
        return f"notice_{index}.html", "text/html", body
    if mode == 3:
        body = f"%PDF-1.7\n1 0 obj << /Type /Catalog /OpenAction << /S /JavaScript >> >> endobj\n%%{index}".encode("latin-1")
        return f"form_{index}.pdf", "application/pdf", body
    if mode == 4:
        return f"eicar_{index}.txt", "text/plain", EICAR_PAYLOAD
    spoofed_exe = b"MZ\x90\x00\x03\x00\x00\x00fake_binary_" + str(index).encode("utf-8")
    return f"invoice_{index}.pdf", "application/pdf", spoofed_exe


def encode_multipart(field_name: str, files: list[tuple[str, str, bytes]]) -> tuple[bytes, str]:
    boundary = f"----SandboxBoundary{uuid.uuid4().hex}"
    chunks: list[bytes] = []
    for filename, content_type, data in files:
        chunks.append(f"--{boundary}\r\n".encode("utf-8"))
        chunks.append(
            f'Content-Disposition: form-data; name="{field_name}"; filename="{filename}"\r\n'.encode("utf-8")
        )
        chunks.append(f"Content-Type: {content_type}\r\n\r\n".encode("utf-8"))
        chunks.append(data)
        chunks.append(b"\r\n")
    chunks.append(f"--{boundary}--\r\n".encode("utf-8"))
    return b"".join(chunks), f"multipart/form-data; boundary={boundary}"


def post_multipart(
        url: str,
        body: bytes,
        content_type: str,
        user_id: str,
        idempotency_key: str | None = None,
) -> tuple[int, dict, float]:
    headers = {
        "Content-Type": content_type,
        "X-User-Id": user_id,
    }
    if idempotency_key:
        headers["Idempotency-Key"] = idempotency_key
    req = urllib.request.Request(url, data=body, method="POST", headers=headers)
    start = time.perf_counter()
    with urllib.request.urlopen(req, timeout=30) as resp:
        raw = resp.read().decode("utf-8")
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        return resp.status, json.loads(raw), elapsed_ms


def get_json(url: str) -> dict:
    req = urllib.request.Request(url, method="GET")
    with urllib.request.urlopen(req, timeout=15) as resp:
        return json.loads(resp.read().decode("utf-8"))


def run_load_test(base_url: str, single_count: int, batch_count: int, batch_size: int, workers: int) -> None:
    shared_template = f"Standard NDA template {uuid.uuid4()}".encode("utf-8")
    doc_ids: list[str] = []
    latencies_ms: list[float] = []
    dedup_hits = 0
    errors = 0

    print(f"Starting load test against {base_url} (workers={workers})...")
    t0 = time.perf_counter()

    with ThreadPoolExecutor(max_workers=workers) as pool:
        futures = []

        for i in range(single_count):
            sample = build_sample_file(i, shared_template)
            body, ctype = encode_multipart("file", [sample])
            futures.append(
                pool.submit(post_multipart, f"{base_url}/api/v1/documents", body, ctype, JOHN_ID, str(uuid.uuid4()))
            )

        for b in range(batch_count):
            batch_files = [
                build_sample_file(single_count + b * batch_size + j, shared_template)
                for j in range(batch_size)
            ]
            body, ctype = encode_multipart("files", batch_files)
            futures.append(
                pool.submit(post_multipart, f"{base_url}/api/v1/documents/batch", body, ctype, JOHN_ID, None)
            )

        for future in as_completed(futures):
            try:
                _, payload, elapsed_ms = future.result()
                latencies_ms.append(elapsed_ms)
                if "items" in payload:
                    dedup_hits += payload["deduplicatedCount"]
                    for item in payload["items"]:
                        doc_ids.append(item["id"])
                else:
                    if payload.get("deduplicated"):
                        dedup_hits += 1
                    doc_ids.append(payload["id"])
            except Exception as exc:
                errors += 1
                print(f"Request error: {exc}")

    upload_duration_s = time.perf_counter() - t0
    total_docs = len(doc_ids)
    print(
        f"\nUploaded {total_docs} documents in {upload_duration_s:.2f}s "
        f"({total_docs / max(upload_duration_s, 0.001):.1f} docs/sec)"
    )
    print(f"HTTP requests={len(latencies_ms)}, errors={errors}, fast-path SHA-256 cache hits={dedup_hits}")
    if latencies_ms:
        sorted_lat = sorted(latencies_ms)
        p95_idx = min(int(len(sorted_lat) * 0.95), len(sorted_lat) - 1)
        print(
            f"HTTP latency: avg={statistics.mean(sorted_lat):.1f}ms, "
            f"p50={statistics.median(sorted_lat):.1f}ms, "
            f"p95={sorted_lat[p95_idx]:.1f}ms, "
            f"max={sorted_lat[-1]:.1f}ms"
        )

    print("\nPolling read replicas until async pipeline completes...")
    deadline = time.time() + 30.0
    final_statuses: dict[str, str] = {}
    while time.time() < deadline and len(final_statuses) < total_docs:
        for doc_id in doc_ids:
            if doc_id in final_statuses:
                continue
            try:
                doc = get_json(f"{base_url}/api/v1/documents/{doc_id}")
                status = doc["status"]
                if status in ("RELEASED", "BLOCKED"):
                    final_statuses[doc_id] = status
            except urllib.error.HTTPError:
                pass
        if len(final_statuses) < total_docs:
            time.sleep(0.3)

    status_counts = Counter(final_statuses.values())
    pending = total_docs - len(final_statuses)
    if pending > 0:
        status_counts["PENDING"] = pending

    print("Final document verdicts:", dict(status_counts))
    if pending == 0 and errors == 0:
        print("SUCCESS: all documents reached final status (RELEASED / BLOCKED)")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Load test for Document Sandbox Platform")
    parser.add_argument("--url", default="http://localhost:8080")
    parser.add_argument("--singles", type=int, default=40)
    parser.add_argument("--batches", type=int, default=10)
    parser.add_argument("--batch-size", type=int, default=8)
    parser.add_argument("--workers", type=int, default=12)
    args = parser.parse_args()

    run_load_test(args.url, args.singles, args.batches, args.batch_size, args.workers)