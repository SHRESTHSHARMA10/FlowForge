# FlowForge coding guide

Read PROGRESS.md first. Use ROADMAP.md to select the next unfinished milestone and ARCHITECTURE.md for state transitions. Work inside FlowForge only.

## Implementation

- Target Java 21 and Maven Wrapper. Use one Spring Boot codebase with api and worker profiles. Keep the worker independent of the HTTP server.
- Organise packages by feature under com.flowforge. Keep graph validation independent of Spring. Put SQL in repositories and transaction boundaries in services.
- Use Spring JDBC for queue operations and Flyway for schema changes. Add new migrations once a migration has been applied.
- Use UTC timestamps and database time for leases. Never hold a transaction open while a handler runs.
- Run only allowlisted handlers with validated inputs. Keep credentials in environment variables and use synthetic data.
- Use bounded executors. Claim work only when capacity is available. Preserve the lease token check on every worker write.
- Keep the MVP local. Avoid introducing Redis, Kafka, cloud services or paid APIs without a demonstrated requirement.

## Verification and handoff

- After bootstrapping, run ./mvnw verify from the project root. Use JUnit 5 for graph tests and Testcontainers PostgreSQL for concurrency and recovery. Avoid H2 for locking tests.
- Add a regression test for each correctness fix. Prefer controlled barriers and explicit lease expiry over timing-dependent sleeps.
- Update PROGRESS.md with files changed, commands run, outcomes, blockers and the next small task. Keep README commands reproducible.
- Distinguish measured results from targets. Never mark skipped tests as passed. Explain any change to delivery guarantees in ARCHITECTURE.md.

## Milestone checkpoints

After each milestone, report four short items covering implementation, changed files (group related paths), tests and outcomes, and assumptions or outstanding risks. Keep full logs out of chat unless needed for debugging. After verification, review the diff and commit only relevant files locally. Include the short commit hash. Do not push unless requested.
