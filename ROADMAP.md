# Six-day MVP plan

Each day is an estimate. Advance when the acceptance checks pass. Cut dashboard work first if recovery needs more time.

| Day | Build | Acceptance check |
|---|---|---|
| 1 | Maven Wrapper, Java 21, Spring Boot profiles, PostgreSQL Compose, Flyway and graph validator | Empty database migrates. A valid diamond graph passes. Cycles, duplicates and missing parents fail |
| 2 | Definition and run APIs, persisted dependencies and history | Creating a run queues only roots. Restarting the API preserves its state |
| 3 | Worker claim transaction, bounded pool and built-in handlers | Two workers race for one step and only one claims it. Parallel branches release their join exactly once |
| 4 | Lease renewal, expiry recovery, retry delays and dead steps | Kill a worker, recover its step and reject a late result. Permanent failure skips descendants after three attempts |
| 5 | Run history, worker list and small React dashboard | Inspect a recovered attempt and its replacement. A CLI history report is the fallback |
| 6 | Repeatable crash demo, verification script and README | Run 100 workflows with three workers, kill one mid-task and verify the counts in README.md |

## Evidence to collect

Save the run IDs, worker IDs, machine configuration, worker concurrency, elapsed time, retry count, recovery delay and verification output. Compare with a no-crash baseline on the same inputs. Report actual values and any failed checks.

## After the MVP

Prioritise cron scheduling with duplicate-trigger protection, cancellation, handler timeouts and a dead-step replay interface. Add monitoring only after the core tests are repeatable.
