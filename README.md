# FlowForge

FlowForge is a Java workflow engine for running dependent background tasks across multiple worker processes. Its central question is simple. What happens to a half-finished workflow when a worker disappears?

**Status** — Day 4 verified with 17 passing tests. Day 5 monitoring is awaiting the Docker-backed verification run.

## Monitoring dashboard

Start the API as described below and open [the local dashboard](http://localhost:8080/). Launch a worker and submit a workflow to populate the history. The temporary test databases do not populate this local database.

Filter runs by state and select a row to see task progress, errors, worker IDs and attempts in reverse chronological order. Totals cover all runs regardless of filter. Ready tasks exclude delayed retries. Retries count attempts after the first, including those still running. The worker panel marks a heartbeat stale after 15 seconds and excludes that worker from online capacity.

Spring Boot serves the bundled React application. No Node server is required. For frontend changes, use Node 22+ in frontend and run `npm ci`, `npm test` and `npm run build` before packaging with Maven. The generated dashboard.js stays local.

## Local verification

Use JDK 21, Docker Desktop and access to Maven Central. From the FlowForge directory run the following in one shell.

```sh
(cd frontend && npm ci && npm run build)
export DB_PASSWORD="$(openssl rand -hex 24)"
docker compose up -d --wait
sh mvnw verify
sh mvnw spring-boot:run -Dspring-boot.run.profiles=api
```

Keep the same password for the lifetime of the database volume. The API profile binds to localhost. Use the worker profile for a non-web process. The migration test starts an independent temporary PostgreSQL container.

## Example workflow

A reporting job validates a dataset, computes two independent summaries in parallel, then combines their results.

```mermaid
flowchart TD
    V[Validate dataset] --> S[Compute sales totals]
    V --> R[Count rows by region]
    S --> P[Publish report]
    R --> P
```

If a worker dies while counting rows, another worker can pick up that step after its lease expires. The completed sales totals stay recorded. Publishing waits for both results.

## Planned demo

1. Start PostgreSQL, one API process and three workers.
2. Submit 100 runs of the four-step workflow using synthetic data.
3. Kill a worker while it owns a running task. Keep the other two running.
4. Inspect the attempt history for the expired lease and replacement worker.
5. Verify 100 successful runs, 400 distinct successful steps and no second accepted success for any step. Report retries separately.

Execution is at least once. Handlers may run again after a crash. The demo will use database-backed results keyed by step execution ID so a retry cannot publish two reports.

## Design and development

The proposed stack is Java 21, Spring Boot, Maven, PostgreSQL, Flyway, JUnit 5 and Testcontainers. A small React dashboard comes after the recovery tests.

Read [the architecture](ARCHITECTURE.md), [the six-day plan](ROADMAP.md) and [current progress](PROGRESS.md). Contributors should follow [the coding guide](AGENTS.md).

## Local API

POST the JSON example in ARCHITECTURE.md to `/api/workflows`. Use the returned id in `POST /api/workflows/{id}/runs`. Inspect the new run with `GET /api/runs/{id}` or list recent runs with `GET /api/runs?page=0&size=20&state=RUNNING`. Page numbering starts at zero. State is optional. Runs remain queued until a worker starts.

## Worker processes

After verification, launch one or more processes from separate terminals with the same database environment as the API.

```sh
java -jar target/flowforge-0.1.0-SNAPSHOT.jar --spring.profiles.active=worker --flowforge.capacity=2
```

Each process registers a UUID, updates its heartbeat every five seconds and polls once per free slot with a 250 ms delay. GET /api/workers shows registrations including historical ones. Inspect last_heartbeat and active_leases. The report uses three synthetic sales. Successful completion stores the output in step_result. Leases last 15 seconds. Workers renew active leases every five seconds and scan for expired attempts every second. Failed or expired steps retry after one then two seconds. After three attempts the step becomes DEAD and downstream steps become SKIPPED. Independent branches finish before the run becomes FAILED. Recovery requires a running worker. Execution is at least once.

## Local dashboard preview on macOS

With Docker Desktop running, Node 22+, Homebrew Java 21 and a verified JAR, run `bash scripts/preview.sh` from the project root. Port 8080 must be free. This preview starts a temporary PostgreSQL 16 container and the API, then launches a worker after 12 seconds. It inserts an expired lease for the first synthetic run so recovery and retry history can be inspected without killing a real process. The other three runs use normal submission. Select the oldest run to inspect the retry. Ctrl+C stops the preview and removes its disposable database. Logs and API snapshots are under target/preview-*.
