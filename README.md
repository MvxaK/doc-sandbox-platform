# Document Sandbox Platform 

Fault-tolerant microservice pipeline for document ingestion, malware/threat scanning, Content Disarm and Reconstruction (CDR) sanitization, and sanitized artifact delivery backed by a synchronous CP PostgreSQL cluster (Patroni + etcd + HAProxy), MinIO, and Apache Kafka.

---

## Repository Structure

```text
doc-sandbox-platform/
├── cdr-sanitizer-service/     # Consumes scanned events, sanitizes clean files, blocks threats, purges quarantine
├── doc-events-contract/       # Shared Protobuf schemas & generated Java classes (DocumentUploadedEvent, DocumentScannedEvent)
├── doc-gateway-service/       # REST API, SHA-256 fast-path cache, per-user Idempotency-Key, Transactional Outbox, soft delete, TTL cleanup
├── haproxy/
│   └── haproxy.cfg            # Write routing (:5000), read-replica load balancing (:5001), stats (:8404)
├── patroni/
│   ├── Dockerfile             # Custom Patroni + PostgreSQL image
│   ├── patroni.yml            # Cluster config (synchronous_mode: true, synchronous_node_count: 1, ttl: 20, loop_wait: 5)
│   └── post_init.sh           # Post-bootstrap initialization hook
├── postgres-init/
│   └── 02-schema.sql          # Tables, partitioned audit_logs, JSONB GIN index, unique idempotency constraint
├── sandbox-scanner-service/   # Consumes uploaded events, scans files, emits Protobuf scan results, routes failures to DLQ
├── scripts/
│   ├── kill_leader_test.py    # Mid-load leader kill chaos test with RPO check & idempotent retry verification
│   └── load_test.py           # Concurrent single & batch upload load and pipeline verdict test
├── .env.example               # Environment variable template (.env is gitignored)
├── docker-compose.yml         # Infrastructure stack (3x Patroni PG, etcd, HAProxy, MinIO, Kafka)
└── pom.xml                    # Root Maven multi-module build
```

## Architecture & Guarantees

- **Synchronous CP Database (RPO = 0):** 3 PostgreSQL nodes (`pg-1`, `pg-2`, `pg-3`) coordinated by `patroni.yml` (`synchronous_mode: true`, `synchronous_node_count: 1`) over `etcd`, fronted by `haproxy/haproxy.cfg` (`:5000` write leader, `:5001` read replicas with `on-marked-down shutdown-sessions`, `:8404` stats). Split-brain is prevented via `etcd` lease TTL (`20s`) and leader demotion.
- **Binary Protobuf + Transactional Outbox:** `doc-events-contract` defines binary Protobuf contracts serialized to `byte[]` and stored in `outbox_events` (`BYTEA`) within the same DB transaction as document state changes, relayed to Kafka (`doc.uploaded`, `doc.scanned`, `doc.dlq`).
- **Idempotency & Deduplication:** `POST /api/v1/documents` supports an optional `Idempotency-Key` (UUID) scoped per user via `UNIQUE (uploaded_by, idempotency_key)` (returning the existing record on replay, `409 Conflict` if payload SHA-256 differs, and `400 Bad Request` on invalid UUID). SHA-256 fast-path caching reuses prior `RELEASED`/`BLOCKED` verdicts unless `bypassCache=true` (`ADMIN` only).
- **Lifecycle & Storage Cleanup:** Soft-deletes (`DELETED`) via `DELETE /api/v1/documents/{id}` (`X-User-Id` owner or `ADMIN`) remove MinIO objects after commit only when no active document still references the key (`afterCommit`). `cdr-sanitizer-service` deletes quarantined objects immediately after committing a `BLOCKED` verdict, and a scheduled retention job purges expired quarantine items after 14 days.
- **Consumer Retries & DLQ:** `ExponentialBackOffWithMaxRetries` retries transient failures across leader failovers while routing non-retryable / exhausted failures to `doc.dlq` (`IllegalArgumentException` excluded from retries).

## Quick Start

### 1. Create environment config

```powershell
Copy-Item .env.example .env
```

### 2. Start infrastructure

```powershell
docker compose up -d --build
```

Wait several minutes until database containers will accept cluster leader, you can see it in logs

### 3. Build Maven modules

```powershell
mvn clean install -DskipTests -f doc-events-contract/pom.xml
mvn clean package -DskipTests -f doc-gateway-service/pom.xml
mvn clean package -DskipTests -f sandbox-scanner-service/pom.xml
mvn clean package -DskipTests -f cdr-sanitizer-service/pom.xml
```

### 4. Run microservices

Start the services on their respective ports:
- `doc-gateway-service` (`:8080`)
- `sandbox-scanner-service` (`:8081`)
- `cdr-sanitizer-service` (`:8082`)

## API Endpoints (`doc-gateway-service` on `:8080`)

* `POST /api/v1/documents` — Upload a single file (`multipart/form-data` with `file`, optional `X-User-Id`, `bypassCache`, and `Idempotency-Key`).
* `POST /api/v1/documents/batch` — Upload up to `max-batch-size` (default `25`) files in a batch.
* `GET /api/v1/documents/{id}` — Fetch document status and scan/CDR report.
* `GET /api/v1/documents` — List recent documents.
* `GET /api/v1/documents/{id}/download` — Download sanitized file when status is `RELEASED`.
* `DELETE /api/v1/documents/{id}` — Soft-delete a document (owner or `ADMIN`).
* `GET /api/v1/users` & `POST /api/v1/users` — List or register users (`USER` / `ADMIN`).
* `GET /api/v1/analytics/documents/{documentId}/audit` — Query audit trail (`ADMIN`).
* `GET /api/v1/analytics/threats?ruleCode=...` — Search documents by threat rule (`ADMIN`).


## Testing & Verification

```powershell
# Cluster topology & replication state
docker exec doc_sandbox_pg_1 patronictl -c /etc/patroni/patroni.yml list

# Load & pipeline test (single + batch uploads, cache hits, final verdicts)
python scripts/load_test.py

# Mid-load leader kill chaos test + RPO=0 & idempotent retry check
python scripts/kill_leader_test.py <leader_container_name>
```