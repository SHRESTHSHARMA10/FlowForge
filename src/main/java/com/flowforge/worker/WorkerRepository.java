package com.flowforge.worker;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Repository
class WorkerRepository {
    record Claim(UUID id, UUID run, UUID token, int attempt, String handler) {}

    private final JdbcTemplate db;

    WorkerRepository(JdbcTemplate db) {
        this.db = db;
    }

    void register(UUID worker, int capacity) {
        db.update("INSERT INTO worker(id,capacity) VALUES (?,?)",worker,capacity);
    }

    void heartbeat(UUID worker) {
        db.update("UPDATE worker SET last_heartbeat=clock_timestamp() WHERE id=?",worker);
    }

    List<Map<String,Object>> workers() {
        return db.queryForList("""
                SELECT w.id,w.capacity,w.last_heartbeat,
                       w.last_heartbeat >= now()-interval '15 seconds' AS online,
                       count(s.id) AS active_leases
                FROM worker w LEFT JOIN step_run s ON s.worker_id=w.id AND s.lease_expires_at>now()
                GROUP BY w.id ORDER BY w.last_heartbeat DESC
                """);
    }

    @Transactional
    public Optional<Claim> claim(UUID worker) {
        var rows = db.query("""
                WITH next_step AS (
                    SELECT id FROM step_run WHERE state='READY' AND available_at<=now()
                    ORDER BY available_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE step_run s SET state='RUNNING',attempt_count=attempt_count+1,
                    worker_id=?,lease_token=?,lease_expires_at=clock_timestamp()+interval '15 seconds'
                FROM next_step n, workflow_run r, workflow_definition d,
                    LATERAL jsonb_array_elements(d.graph->'steps') AS item(value)
                WHERE s.id=n.id AND s.run_id=r.id AND r.definition_id=d.id
                    AND item.value->>'key'=s.step_key
                RETURNING s.id,s.run_id,s.lease_token,s.attempt_count,item.value->>'handler'
                """,(rs,i) -> new Claim(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),
                rs.getObject(3,UUID.class),rs.getInt(4),rs.getString(5)),worker,UUID.randomUUID());
        if (rows.isEmpty()) return Optional.empty();
        var c = rows.getFirst();
        db.update("INSERT INTO step_attempt(step_id,attempt_number,worker_id) VALUES (?,?,?)",
                c.id(),c.attempt(),worker);
        return Optional.of(c);
    }

    String parentResults(UUID child) {
        return db.queryForObject("""
                SELECT coalesce(jsonb_object_agg(p.step_key,r.result),'{}'::jsonb)::text
                FROM step_dependency d JOIN step_run p ON p.id=d.parent_id
                JOIN step_result r ON r.step_id=p.id WHERE d.child_id=?
                """,String.class,child);
    }

    @Transactional
    public boolean complete(Claim c, String result) {
        db.queryForObject("SELECT id FROM workflow_run WHERE id=? FOR UPDATE",UUID.class,c.run());
        int accepted = db.update("""
                UPDATE step_run SET state='SUCCEEDED',worker_id=NULL,lease_token=NULL,lease_expires_at=NULL
                WHERE id=? AND run_id=? AND state='RUNNING' AND lease_token=?
                    AND attempt_count=? AND lease_expires_at>clock_timestamp()
                """,c.id(),c.run(),c.token(),c.attempt());
        if (accepted == 0) return false;
        db.update("INSERT INTO step_result(step_id,result) VALUES (?,?::jsonb)",c.id(),result);
        int closed = db.update("""
                UPDATE step_attempt SET outcome='SUCCEEDED',ended_at=clock_timestamp()
                WHERE step_id=? AND attempt_number=? AND outcome IS NULL
                """,c.id(),c.attempt());
        if (closed != 1) throw new IllegalStateException("Missing active attempt");
        db.update("""
                UPDATE step_run child SET state='READY',available_at=clock_timestamp()
                WHERE child.run_id=? AND child.state='BLOCKED'
                  AND EXISTS (SELECT 1 FROM step_dependency WHERE child_id=child.id AND parent_id=?)
                  AND NOT EXISTS (SELECT 1 FROM step_dependency d JOIN step_run p ON p.id=d.parent_id
                                  WHERE d.child_id=child.id AND p.state<>'SUCCEEDED')
                """,c.run(),c.id());
        finishRun(c.run());
        return true;
    }

    boolean renew(Claim c) {
        return db.update("""
                UPDATE step_run SET lease_expires_at=clock_timestamp()+interval '15 seconds'
                WHERE id=? AND state='RUNNING' AND lease_token=? AND lease_expires_at>clock_timestamp()
                """,c.id(),c.token()) == 1;
    }

    List<Claim> expired() {
        return db.query("""
                SELECT id,run_id,lease_token,attempt_count FROM step_run
                WHERE state='RUNNING' AND lease_expires_at<=now()
                ORDER BY lease_expires_at LIMIT 50
                """,(rs,i) -> new Claim(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),
                rs.getObject(3,UUID.class),rs.getInt(4),null));
    }

    @Transactional
    public boolean expire(Claim c) {
        return endAttempt(c,true,"Worker lease expired");
    }

    @Transactional
    public boolean fail(Claim c, String error) {
        return endAttempt(c,false,error);
    }

    private boolean endAttempt(Claim c, boolean expired, String error) {
        db.queryForObject("SELECT id FROM workflow_run WHERE id=? FOR UPDATE",UUID.class,c.run());
        var states = db.queryForList("""
                UPDATE step_run SET state=CASE WHEN attempt_count>=max_attempts THEN 'DEAD' ELSE 'READY' END,
                  available_at=clock_timestamp()+interval '1 second' * power(2.0,least(attempt_count-1,6))::float8,
                  worker_id=NULL,lease_token=NULL,lease_expires_at=NULL
                WHERE id=? AND run_id=? AND state='RUNNING' AND lease_token=? AND attempt_count=?
                  AND (lease_expires_at<=clock_timestamp())=?
                RETURNING state
                """,String.class,c.id(),c.run(),c.token(),c.attempt(),expired);
        if (states.isEmpty()) return false;
        int closed = db.update("""
                UPDATE step_attempt SET outcome=?,ended_at=clock_timestamp(),error=?
                WHERE step_id=? AND attempt_number=? AND outcome IS NULL
                """,expired ? "EXPIRED" : "FAILED",error,c.id(),c.attempt());
        if (closed != 1) throw new IllegalStateException("Missing active attempt");
        if (states.getFirst().equals("DEAD")) {
            db.update("""
                    WITH RECURSIVE descendants(id) AS (
                        SELECT child_id FROM step_dependency WHERE parent_id=?
                        UNION
                        SELECT d.child_id FROM step_dependency d JOIN descendants x ON d.parent_id=x.id
                    )
                    UPDATE step_run SET state='SKIPPED'
                    WHERE state='BLOCKED' AND id IN (SELECT id FROM descendants)
                    """,c.id());
            finishRun(c.run());
        }
        return true;
    }

    private void finishRun(UUID run) {
        db.update("""
                UPDATE workflow_run SET finished_at=clock_timestamp(),
                  state=CASE WHEN EXISTS (SELECT 1 FROM step_run WHERE run_id=? AND state='DEAD')
                             THEN 'FAILED' ELSE 'SUCCEEDED' END
                WHERE id=? AND NOT EXISTS (SELECT 1 FROM step_run
                    WHERE run_id=? AND state IN ('READY','BLOCKED','RUNNING'))
                """,run,run,run);
    }
}
