# FlowForge

FlowForge runs dependent background jobs across Java worker processes. A regional reporting workflow validates sales, computes totals and regional counts in parallel, then publishes one report. If the publisher crashes, repeating the completed calculations wastes work. FlowForge records each step in PostgreSQL, so a replacement can retry just the interrupted step.

## Dashboard

Open [the local monitor](http://127.0.0.1:8080/) after starting the API. Choose a run to see task states, processing times, retries, errors and the worker for each attempt. The worker table distinguishes current leases from historical registrations. The dashboard polls every five seconds and can be paused.

![Workflow dashboard after the four benchmark batches](docs/dashboard.png)

## Architecture

```mermaid
flowchart TD
  UI[React monitor] -->|Poll| API[Spring Boot API]
  Client[Job submitter] -->|HTTP| API
  API --> Validator[DAG validation]
  API -->|Create and inspect runs| DB[(PostgreSQL)]
  W1[Worker JVM 1] <-->|Claim and complete| DB
  W2[Worker JVM 2] <-->|Claim and complete| DB
  W3[Worker JVM 3] <-->|Claim and complete| DB
```

Java 21 and Spring Boot 3.5.7 provide two profiles in one Maven application. Spring JDBC handles transactions and Flyway migrates PostgreSQL 16. The React 18 dashboard is bundled with esbuild and served by the API. JUnit 5, Testcontainers, Node's test runner and Docker provide verification.

| Component | Responsibility |
|---|---|
| FlowForgeApplication | Start the API or headless worker profile |
| WorkflowController / WorkflowService | Map REST requests, validate definitions and create whole runs atomically |
| GraphValidator | Reject unknown handlers, duplicate keys or edges, missing dependencies and cycles with Kahn's algorithm |
| WorkflowRepository | Persist definitions, runs, steps and dependency edges. Read history and metrics |
| WorkerController | Report heartbeats, capacity and active leases |
| WorkerRuntime | Schedule polling, execution, heartbeats, lease renewal and recovery |
| WorkerRepository | Claim work, enforce ownership, release children, record results and finalise runs |
| ReportHandlers | Execute the four built-in operations against three synthetic sales |

### Execution contract

1. Submission creates READY roots and BLOCKED descendants. Each worker has two slots by default. Each slot waits 250 ms between polls.
2. A short transaction locks one due row with `FOR UPDATE SKIP LOCKED`, records an attempt and assigns a fresh token. Execution happens outside that transaction.
3. Workers renew 15-second leases every five seconds. A heartbeat older than 15 seconds marks the worker stale for display. Only the lease controls task ownership.
4. Completion locks the run, checks the token, attempt and deadline, and commits the result with the task state. A join becomes READY only after all parents succeed.
5. Workers scan for expired attempts every second. Failed and expired attempts retry after one then two seconds. After three attempts the step becomes DEAD. Its descendants are SKIPPED. Independent branches finish before the run becomes FAILED.

Delivery is **at least once**. A stale worker cannot commit a second database result. External effects still need idempotency keyed by the stable step ID.

### Database

| Table | Relationship |
|---|---|
| workflow_definition | Immutable JSON graph shared by many runs |
| workflow_run | One execution of a definition |
| step_run | One row per run and step key, with a nullable worker reference |
| step_dependency | Parent and child reference two steps of the same run |
| worker | Process registration, capacity and heartbeat |
| step_attempt | Each numbered attempt links a step to its worker and outcome |
| step_result | At most one result per step, enforced by its primary key |

See [schema and indexes](src/main/resources/db/migration/V1__workflow.sql) and [transaction design](ARCHITECTURE.md).

## Run locally

Use JDK 21, Node 22+, npm, Docker with Compose, Bash, curl and OpenSSL. Start Docker. Set JAVA_HOME to the JDK. On Apple Silicon with Homebrew use `export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home` and `export PATH="$JAVA_HOME/bin:$PATH"`.

From the repository root build the frontend **before** Maven. The bundle is generated locally.

```bash
(cd frontend && npm ci && npm test && npm run build)
sh mvnw verify
```

For a temporary visual preview run `bash scripts/preview.sh`. It opens port 8080, starts a disposable database and seeds a stale lease for the UI. Ctrl+C stops it. For the actual process crash experiment use the verification command below.

For a persistent local database, use a free port 8080 and keep the same DB_PASSWORD for the lifetime of the volume. Save the value securely before closing the shell. Run the following in a single shell on first setup.

```bash
export DB_PASSWORD="$(openssl rand -hex 24)"
docker compose up -d --wait
jar=target/flowforge-0.1.0-SNAPSHOT.jar
java -jar "$jar" --spring.profiles.active=api >target/api.log 2>&1 &
api=$!
java -jar "$jar" --spring.profiles.active=worker --flowforge.capacity=2 >target/worker.log 2>&1 &
worker=$!
```

Wait for startup in the logs. PostgreSQL defaults to 127.0.0.1:5433 with database and user flowforge. Set DB_URL to change the JDBC URL. Use `kill "$worker" "$api"` and `docker compose down` to stop the processes and retain the volume.

## HTTP reference

| Method | Route | Response |
|---|---|---|
| POST | /api/workflows | 201 with definition id. Invalid graph returns 400 |
| POST | /api/workflows/{id}/runs | 202 with run id. Unknown definition returns 404 |
| GET | /api/runs | Newest first. Optional page (zero-based), size (1–100, default 20) and state (RUNNING, SUCCEEDED or FAILED) |
| GET | /api/runs/{id} | Run, steps and attempts. Unknown run returns 404 |
| GET | /api/metrics | Total, running, succeeded, failed, ready and retries |
| GET | /api/workers | Worker IDs, capacity, heartbeat, online status and active lease counts |

```bash
base=http://127.0.0.1:8080/api
id_from_json() { node -pe 'JSON.parse(require("fs").readFileSync(0)).id'; }
definition=$(curl -fsS "$base/workflows" -H 'Content-Type: application/json' -d '{
  "name":"Regional sales report",
  "steps":[
    {"key":"validate","handler":"VALIDATE","dependsOn":[]},
    {"key":"sales","handler":"SUM_SALES","dependsOn":["validate"]},
    {"key":"regions","handler":"COUNT_REGIONS","dependsOn":["validate"]},
    {"key":"publish","handler":"PUBLISH","dependsOn":["sales","regions"]}
  ]}' | id_from_json)
run=$(curl -fsS -X POST "$base/workflows/$definition/runs" | id_from_json)
curl -fsS "$base/runs/$run"
curl -fsS "$base/runs?page=0&size=10&state=SUCCEEDED"
curl -fsS "$base/metrics"
curl -fsS "$base/workers"
```

## Reproduce the tests and benchmark

Run `bash scripts/verify.sh` with Docker active. It runs frontend tests, builds the bundle, runs Maven verification and invokes [ProcessBenchmark](src/test/java/com/flowforge/worker/ProcessBenchmark.java) separately. To repeat just the experiment after building, use `sh mvnw -Dtest=ProcessBenchmark test`. Optional screenshots use FLOWFORGE_CHROME pointing to a local Chrome executable. Check target/benchmark.txt, target/process.log and target/worker-*.log after a successful run.

The harness starts an isolated PostgreSQL container, the API on a random loopback port and independent worker JVMs. A test-only slow publisher logs entry after three steps have completed. The harness forcibly kills that JVM, observes real database lease expiry, tries the old completion, then starts a replacement. It checks that the old token is rejected again, exactly four results exist, and only publishing ran twice. No lease timestamps are edited.

### Measurement method

Each job is one four-step workflow. The harness submits HTTP requests sequentially while workers execute concurrently. Each worker has two slots and a 256 MiB maximum Java heap. The replacement handles the one-worker batches, then two more workers join. The crash run is separate from throughput measurements. The dashboard totals include every batch.

The database measures elapsed time from first creation to last finish per batch. Throughput counts successful workflows per elapsed second. Latency includes queueing, execution and retries, measured from each run's creation to finish. Percentiles use PostgreSQL percentile_disc. Failure rate counts terminal failed workflows divided by submitted workflows. Retry counts include every attempt after the first.

### Measured results · 25 December 2026 (IST)

macOS 27.0.1 on ARM64, 10 logical CPUs, Java 21.0.13.1 and PostgreSQL 16.16 in Docker. Maven passed 19/19 tests, the frontend passed 5/5 and the separate process benchmark passed 1/1.

| Workers | Jobs | Elapsed (s) | Jobs/s | p50 (ms) | p95 (ms) | p99 (ms) | Retries | Failed | Failure rate |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 10 | 5.119 | 1.95 | 4540.2 | 5053.0 | 5053.0 | 0 | 0 | 0.00% |
| 1 | 100 | 52.155 | 1.92 | 45434.0 | 51312.8 | 51821.1 | 0 | 0 | 0.00% |
| 3 | 10 | 1.740 | 5.75 | 1551.0 | 1702.1 | 1702.1 | 0 | 0 | 0.00% |
| 3 | 100 | 17.510 | 5.71 | 15110.5 | 17049.4 | 17225.6 | 0 | 0 | 0.00% |

For 100 workflows, throughput rose from 1.92 to 5.71 jobs/s with three workers. All 220 benchmark workflows succeeded. The dashboard counts 221 because it also includes the separate crash experiment.

**Crash experiment.** The harness killed worker JVM 8889 during PUBLISH (exit 137). PostgreSQL lease expiry was observed 15.049 seconds after termination. Replacement JVM 9062 finished the workflow 16.944 seconds after termination. One attempt expired and one retry succeeded. The three previously completed steps each ran once. Four unique successful steps produced four stored results. The original claim was rejected both before and after replacement.

![Expired publish attempt followed by a successful retry on another worker](docs/recovery.png)

## Limitations

- Local, unauthenticated demo. Keep the API on loopback. Only built-in handlers execute.
- Queues share PostgreSQL with analytics. Global history counts can become expensive. Dashboard requests are separate snapshots.
- No external side-effect guarantees, automated dead-step replay, arbitrary user code, cron or cancellation.
- A single pass over short synthetic jobs on one host measures this configuration only. JVM warmup, polling, Docker resource limits and concurrent load affect timings. Small-batch tail percentiles often equal the maximum.
