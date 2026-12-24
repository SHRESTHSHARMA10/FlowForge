# FlowForge architecture

## Process model

One Spring Boot application runs in two profiles. The API validates workflow definitions, creates runs and serves history. Worker processes poll PostgreSQL and execute registered Java handlers through a bounded ExecutorService. Each worker also periodically scans for expired leases. A failed API process does not erase runnable work.

PostgreSQL owns dependencies, queue state and history. This avoids coordinating two stores during recovery. Start with local Docker Compose. Add a broker only if benchmarks justify it.

## Data model

| Table | Key and purpose |
|---|---|
| workflow_definition | UUID, name, immutable JSONB graph. Each edit creates a new ID |
| workflow_run | UUID, definition ID, state, created and finished times |
| step_run | UUID, run ID, step key, state, attempt count, max attempts, available time, worker ID, lease token and expiry. Unique per run and step key |
| step_dependency | Composite key of child and parent step IDs within the same run |
| step_attempt | Step ID and attempt number, worker ID, start, end, outcome and error. Unique per attempt |
| step_result | Step ID primary key, JSONB result. One accepted result per step |
| worker | Process UUID, last heartbeat and capacity |

Index runnable steps by available time and ID, running steps by lease expiry and dependency edges by parent. Add a unique partial index allowing at most one successful attempt per step.

## API contract

| Method and path | Behaviour |
|---|---|
| POST /api/workflows | Validate and persist a definition. Return 201 or 400 with invalid step keys |
| POST /api/workflows/{id}/runs | Create run, steps and edges atomically. Return 202 with run ID |
| GET /api/runs/{id} | Return run state, steps and attempt history |
| GET /api/runs | Paginate recent runs with an optional state filter |
| GET /api/workers | Show last heartbeat and active lease count |

Example definition for the first integration test

```json
{
  "name": "regional-report",
  "steps": [
    {"key":"validate","handler":"VALIDATE","dependsOn":[]},
    {"key":"sales","handler":"SUM_SALES","dependsOn":["validate"]},
    {"key":"regions","handler":"COUNT_REGIONS","dependsOn":["validate"]},
    {"key":"publish","handler":"PUBLISH","dependsOn":["sales","regions"]}
  ]
}
```

Reject empty graphs, duplicate keys or edges, unknown handlers, missing dependencies and cycles. Use Kahn's algorithm in O(V + E). Roots start READY and other steps start BLOCKED.

## Claim and recovery protocol

1. In a short transaction select one due READY step ordered by available time and ID using FOR UPDATE SKIP LOCKED and LIMIT 1. Mark RUNNING, increment the attempt count, issue a fresh UUID lease token, record an attempt and commit.
2. Execute outside the transaction. Start with a 15-second lease renewed every 5 seconds using database time. Require a matching token, RUNNING state and unexpired lease. Stop work on loss of ownership where possible.
3. For completion, lock the run row first, then conditionally update the step using the same ownership checks. If zero rows change, discard the stale result. Otherwise write the result, close the attempt and mark SUCCEEDED in one transaction.
4. While holding the run lock, release every BLOCKED child whose parents all succeeded. Serialising these short updates prevents two parallel parents from missing the final join. Mark the run SUCCEEDED when all steps succeed.
5. On failure or expiry, lock the run then recheck the step and token before closing the attempt. Record FAILED or EXPIRED. Clear ownership and return the step to READY with a delay of 1 then 2 seconds. After three total attempts mark it DEAD and skip blocked descendants. Let independent branches finish. Mark the run FAILED when all steps are terminal and any step is DEAD.
6. Recovery scans must recheck expiry under lock. A worker heartbeat is diagnostic only. Never reclaim a successful step.

Use PostgreSQL READ COMMITTED and consistent run-before-step ordering for transitions involving both rows. Claims and renewals touch no run locks. External effects require downstream idempotency using the stable step ID. A lease alone cannot guarantee exactly-once execution.

## Boundaries

Manual submission and built-in demo handlers only for the first release. Cron scheduling, cancellation, arbitrary user code, multi-tenancy and remote deployment are outside the six-day target.

## Monitoring

The API profile serves the React bundle from static resources. It polls GET /api/metrics, /api/workers, /api/runs and the selected run every five seconds. The dashboard is read-only. The separate requests can reflect slightly different instants. A failed refresh preserves the previous snapshot with a warning. Online status is computed with PostgreSQL time and does not affect lease ownership. Aggregate counts currently scan historical data, appropriate for the local demo.
