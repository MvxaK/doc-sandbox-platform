import concurrent.futures
import json
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid

API_URL = "http://localhost:8080/api/v1/documents"
USER_ID = "22222222-2222-2222-2222-222222222222"
TOTAL_REQUESTS = 120
CONCURRENCY = 4
KILL_AT_COMPLETED = 25


def upload_one(idx: int, prefix: str, start: float, idempotency_key: str, payload: str) -> dict:
    filename = f"{prefix}_{idx:03d}.txt"
    boundary = f"----DocSandboxKill{idx}"
    body = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="file"; filename="{filename}"\r\n'
        f"Content-Type: text/plain\r\n\r\n"
        f"{payload}\r\n"
        f"--{boundary}--\r\n"
    ).encode("utf-8")

    req = urllib.request.Request(
        API_URL,
        data=body,
        method="POST",
        headers={
            "Content-Type": f"multipart/form-data; boundary={boundary}",
            "X-User-Id": USER_ID,
            "Idempotency-Key": idempotency_key,
        },
    )
    t0 = time.monotonic()
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            data = json.loads(resp.read().decode("utf-8"))
            return {
                "t": time.monotonic() - start,
                "idx": idx,
                "filename": filename,
                "key": idempotency_key,
                "payload": payload,
                "status": resp.status,
                "id": data.get("id"),
                "ms": int((time.monotonic() - t0) * 1000),
            }
    except urllib.error.HTTPError as e:
        return {
            "t": time.monotonic() - start,
            "idx": idx,
            "filename": filename,
            "key": idempotency_key,
            "payload": payload,
            "status": e.code,
            "id": None,
            "ms": int((time.monotonic() - t0) * 1000),
        }
    except Exception as e:
        return {
            "t": time.monotonic() - start,
            "idx": idx,
            "filename": filename,
            "key": idempotency_key,
            "payload": payload,
            "status": f"ERR:{type(e).__name__}",
            "id": None,
            "ms": int((time.monotonic() - t0) * 1000),
        }


def kill_now(container: str, start: float):
    elapsed = time.monotonic() - start
    print(f"\n>>> t={elapsed:5.2f}s KILLING LEADER CONTAINER: {container} <<<\n", flush=True)
    subprocess.run(["docker", "kill", container], check=False)


def main():
    if len(sys.argv) < 2:
        print("Usage: python scripts/kill_leader_test.py <leader_container_name>")
        sys.exit(1)

    leader_container = sys.argv[1]
    prefix = f"midkill_{int(time.time())}"
    start = time.monotonic()
    kill_triggered = threading.Event()
    results = []

    print(
        f"Run prefix={prefix}: sending {TOTAL_REQUESTS} unique uploads ({CONCURRENCY} threads), "
        f"killing {leader_container} after {KILL_AT_COMPLETED} completed..."
    )
    with concurrent.futures.ThreadPoolExecutor(max_workers=CONCURRENCY) as pool:
        futures = [
            pool.submit(
                upload_one,
                i,
                prefix,
                start,
                str(uuid.uuid4()),
                f"unique-midkill-payload-{prefix}-{i}-{time.time_ns()}\n",
            )
            for i in range(TOTAL_REQUESTS)
        ]
        for f in concurrent.futures.as_completed(futures):
            res = f.result()
            results.append(res)
            print(f"t={res['t']:5.2f}s [{res['filename']}] status={res['status']} ({res['ms']} ms) id={res['id']}")

            if not kill_triggered.is_set() and len(results) >= KILL_AT_COMPLETED:
                kill_triggered.set()
                threading.Thread(target=kill_now, args=(leader_container, start), daemon=True).start()

    acked = [r for r in results if r["status"] in (200, 202) and r["id"]]
    failed = [r for r in results if r not in acked]
    print(f"\n--- Initial Summary: ACKED={len(acked)}, FAILED={len(failed)} ---")

    print("Waiting 20s for failover, outbox and pipeline completion...")
    time.sleep(20)

    missing = []
    for r in acked:
        try:
            with urllib.request.urlopen(f"{API_URL}/{r['id']}", timeout=5) as resp:
                if resp.status != 200:
                    missing.append(r)
        except Exception:
            missing.append(r)

    replayed_ok = 0
    for r in failed:
        retry = upload_one(r["idx"], prefix, start, r["key"], r["payload"])
        if retry["status"] in (200, 202) and retry["id"]:
            replayed_ok += 1

    print(f"RPO CHECK -> ACKED={len(acked)}, MISSING_IN_DB={len(missing)}")
    print(f"IDEMPOTENT RETRY CHECK -> REPLAYED={replayed_ok}/{len(failed)} (expected total in DB: {TOTAL_REQUESTS})")
    print(
        'DB CHECK CMD -> & "C:\\Program Files\\PostgreSQL\\16\\bin\\psql.exe" -h localhost -p 5000 -U postgres -d doc_sandbox -c '
        f'"SELECT status, count(*) FROM documents WHERE original_filename LIKE \'{prefix}_%\' GROUP BY status;"'
    )
    if missing:
        print("LOST ACKED DOCUMENTS:", missing)
    else:
        print("SUCCESS: RPO = 0 (every 202/200 document survived mid-flight leader kill)")


if __name__ == "__main__":
    main()