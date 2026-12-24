# FlowForge progress

## 25 December 2026 · Day 1 partially verified

- Added pom.xml, Maven wrapper scripts for macOS, compose.yaml, application.yml, FlowForgeApplication and V1__workflow.sql.
- Implemented GraphValidator using Kahn's algorithm. Each completed parent decreases the child's dependency count. A child becomes ready at zero. Any remaining nodes are blocked by a cycle.
- Added GraphValidatorTest and MigrationTest. Updated README.md with local setup.

## Checks

- JDK 17 is the shell default. Used Homebrew JDK 26 with javac --release 21 and cached JUnit 5 libraries. An offline reflection runner invoked all nine graph tests successfully.
- DB_PASSWORD=placeholder docker compose config -q passed. The Docker daemon was unreachable and Docker Desktop did not launch here.
- Direct ./mvnw execution was blocked. sh mvnw verify could not write to the default Maven cache. Retrying with -Dmaven.repo.local="$PWD/target/m2" failed to resolve repo.maven.apache.org. Spring startup and MigrationTest remain unverified.

## Next task

Run sh mvnw verify with Maven Central access, JDK 21 and a working Docker engine. Confirm the initial Flyway migration applies once and both profiles boot. Then start Day 2 definition and run APIs per ROADMAP.md.

## Day 1 environment recheck

Selected Homebrew openjdk@21 via JAVA_HOME. Maven Wrapper reports Java 21.0.13.1. Extended MigrationTest.java to start both profiles against temporary PostgreSQL and check only the API starts a web server. sh mvnw -o test-compile succeeded. All nine GraphValidatorTest methods passed via target/Offline.java on Java 21. Compose configuration validated.
Docker socket exists but sandbox access is denied. Offline verify lacks surefire-junit-platform 3.5.4 and Maven Central DNS is unavailable here. Next run sh mvnw verify from the Mac terminal with JAVA_HOME set to Homebrew JDK 21. Migration and profile startup still pending.

## Maven test recheck

Surefire confirmed all nine graph tests passed. MigrationTest stopped at Docker discovery (HTTP 400 on both socket strategies) before PostgreSQL started. Added src/test/resources/docker-java.properties to test Docker API 1.44 compatibility. Re-run sh mvnw verify outside the restricted shell to confirm.

## Day 1 acceptance checks passed

Latest Surefire reports show nine graph tests and one integration test passing. PostgreSQL 16 started through Testcontainers and Flyway applied V1. Both Spring profiles passed startup checks. Next milestone is Day 2 workflow definitions and run APIs.

## Day 2 implementation

Added WorkflowController, WorkflowService, WorkflowRepository and WorkflowApiTest. Four endpoints support definitions, atomic run creation and history. Updated README. sh mvnw -o -Dtest=GraphValidatorTest test compiled all tests and passed 9/9. sh mvnw -o -Dtest=WorkflowApiTest test stopped at Docker discovery in this sandbox. Run sh mvnw verify locally to check restart persistence before Day 3 worker claims.

## Day 2 verified · 25 December 2026

User ran sh mvnw verify locally. BUILD SUCCESS, 11 passed, zero failures, errors or skips. WorkflowApiTest confirmed persistence across API restarts. Spring Boot repackaged the JAR. Updated README.md, AGENTS.md and this log. First local Git checkpoint combines Days 1 and 2. Next implement worker claims and bounded execution. Runs currently queue without executing.

## Day 3 implementation · pending Docker verification

Added worker package (WorkerRepository, WorkerRuntime, WorkerController, ReportHandlers), ReportHandlersTest and WorkerConcurrencyTest. Updated README. Fixed-capacity polling, heartbeat, SKIP LOCKED claims, token-checked completion, parent result aggregation and serialised joins are implemented.
sh mvnw -o -Dtest=GraphValidatorTest,ReportHandlersTest test passed 12/12. sh mvnw -o -Dtest=WorkerConcurrencyTest test stopped at Docker discovery before the PostgreSQL assertions. Run sh mvnw verify locally. Day 4 must renew leases and handle failed or expired attempts.

## Day 3 verified

Local sh mvnw verify passed 15/15 with no skips, including WorkerConcurrencyTest. JAR packaged. Next implement recovery.

## Day 4 recovery · awaiting PostgreSQL verification

WorkerRuntime renews active leases and scans for expiry. WorkerRepository rechecks ownership under lock, retries failures, records DEAD steps and skips descendants. RecoveryTest covers competing recoverers, stale tokens, backoff and independent branches. Updated README.
Offline Maven graph and handler tests passed 12/12. RecoveryTest compiled but Docker discovery failed in this sandbox. Run sh mvnw verify locally. Forced expiry tests do not replace a process-kill demo. No manual dead-step replay yet.

## Day 4 verified and Day 5 dashboard

User terminal confirmed 17/17 Day 4 tests. Added frontend React source, tests and packaged static assets. Updated WorkflowController, WorkflowService, WorkflowRepository and WorkerRepository with monitoring reads. Added DashboardWebTest and extended WorkflowApiTest. Ignored the editor-specific .vscode/settings.json and frontend node_modules. No schema or task execution changes.

npm test passed 5/5 and clean offline install reproduced the bundle byte for byte. Direct ./mvnw was denied. sh mvnw verify on Java 21 passed 14 tests including 2 dashboard web tests, with four Docker discovery errors in integration test classes. Pending local terminal verification of PostgreSQL queries and live browser smoke test. Commit after full verification.

## Day 5 build verification

Confirmed the local Maven reports show 19/19 passing and reran frontend tests (5/5). Added scripts/preview.sh for an isolated synthetic recovery preview. Shell syntax validated. Browser and live API checks pending Docker access. No commit or push requested.

## Day 5 live preview verified

Observed the live browser update automatically from one running workflow to four successes and one retry. The oldest run showed four completed steps, an expired validation lease and a successful retry by another worker. The worker pool showed one stale and one online worker. Failed filter showed an empty list and All states restored all runs. No browser console errors or warnings observed. Preview used a seeded lease, not a killed process. The synthetic first attempt predates run creation, so its duration is not benchmark data. Day 6 should use a real process termination.
