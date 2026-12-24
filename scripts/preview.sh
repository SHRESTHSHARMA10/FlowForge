#!/bin/bash
# Isolated local preview. Only synthetic data in an ephemeral PostgreSQL container.
set -euo pipefail
cd "$(dirname "$0")/.."
java="${JAVA_HOME:+$JAVA_HOME/bin/}java"
java=$(command -v "$java")
jar=target/flowforge-0.1.0-SNAPSHOT.jar
[[ -x "$java" && -f "$jar" ]] || { echo "Need Java 21 and a verified JAR"; exit 1; }
base=http://127.0.0.1:8080
if curl -s -o /dev/null "$base"; then echo "Port 8080 already in use"; exit 1; fi
export DB_PASSWORD="$(openssl rand -hex 24)"
export POSTGRES_PASSWORD="$DB_PASSWORD"
db=$(docker run --rm -d -p 127.0.0.1::5432 -e POSTGRES_USER=flowforge -e POSTGRES_DB=flowforge -e POSTGRES_PASSWORD postgres:16-alpine)
cleanup() {
  if [[ -n "${worker:-}" ]]; then kill "$worker" 2>/dev/null || true; fi
  if [[ -n "${api:-}" ]]; then kill "$api" 2>/dev/null || true; fi
  docker stop "$db" >/dev/null || true
}
trap cleanup EXIT
trap 'exit 130' INT TERM
export DB_URL="jdbc:postgresql://$(docker port "$db" 5432/tcp | head -1)/flowforge"
for i in {1..40}; do
  if docker exec "$db" pg_isready -h 127.0.0.1 -U flowforge >/dev/null; then break; fi
  sleep 1
done
"$java" -jar "$jar" --spring.profiles.active=api --server.port=8080 >target/preview-api.log 2>&1 &
api=$!
for i in {1..45}; do
  if curl -fs "$base/api/metrics" >/dev/null; then break; fi
  kill -0 "$api" || { tail -20 target/preview-api.log; exit 1; }
  sleep 1
done
get(){ curl -fsS "$base/api/$1"; }
post(){ curl -fsS -X POST "$base/api/$1" -H 'Content-Type: application/json' -d "$2" | node -pe 'JSON.parse(require("fs").readFileSync(0)).id'; }
get metrics
definition=$(post workflows '{"name":"Regional sales report","steps":[{"key":"validate","handler":"VALIDATE","dependsOn":[]},{"key":"sales","handler":"SUM_SALES","dependsOn":["validate"]},{"key":"regions","handler":"COUNT_REGIONS","dependsOn":["validate"]},{"key":"publish","handler":"PUBLISH","dependsOn":["sales","regions"]}]}')
run=$(post "workflows/$definition/runs" '{}')
# Simulate an abandoned first lease in this disposable database only.
docker exec -i "$db" psql -v ON_ERROR_STOP=1 -U flowforge -v run="$run" <<'SQL'
BEGIN;
INSERT INTO worker VALUES (gen_random_uuid(),now()-interval '30 seconds',1);
UPDATE step_run SET state='RUNNING',attempt_count=1,worker_id=(SELECT id FROM worker),
 lease_token=gen_random_uuid(),lease_expires_at=now()-interval '1 second'
 WHERE run_id=:'run' AND step_key='validate';
INSERT INTO step_attempt(step_id,attempt_number,worker_id,started_at)
 SELECT id,1,worker_id,now()-interval '16 seconds' FROM step_run WHERE state='RUNNING';
COMMIT;
SQL
echo "Open $base — starting worker in 12 seconds"
open "$base" || true
sleep 12
"$java" -jar "$jar" --spring.profiles.active=worker >target/preview-worker.log 2>&1 &
worker=$!
for i in {1..30}; do
  get "runs/$run" >target/preview-run.json
  if node -e 'process.exit(require("./target/preview-run.json").state==="SUCCEEDED"?0:1)'; then break; fi
  sleep 1
done
for i in {1..3}; do post "workflows/$definition/runs" '{}'; done
sleep 6
for path in metrics workers runs; do get "$path" > "target/preview-$path.json"; done
node <<'JS'
const check=require('node:assert/strict')
const run=require('./target/preview-run.json'),m=require('./target/preview-metrics.json')
console.log(m)
check.equal(m.succeeded,4)
check.equal(m.retries,1)
check.equal(require('./target/preview-runs.json').length,4)
check.ok(require('./target/preview-workers.json').some(w=>w.online))
check.equal(run.steps.filter(s=>s.state==='SUCCEEDED').length,4)
check.ok(run.attempts.some(a=>a.outcome==='EXPIRED'))
check.ok(run.attempts.some(a=>a.attempt_number===2 && a.outcome==='SUCCEEDED'))
console.log('Preview API checks passed. Select the oldest run for retry history.')
JS
echo 'Keep this terminal open. Ctrl+C stops the preview and removes its temporary database.'
wait "$api"
