package com.flowforge.workflow;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.util.*;

@Repository
class WorkflowRepository {
    private final JdbcTemplate db;

    WorkflowRepository(JdbcTemplate db) {
        this.db = db;
    }

    void define(UUID id, String name, String graph) {
        db.update("INSERT INTO workflow_definition(id,name,graph) VALUES (?,?,?::jsonb)", id,name,graph);
    }

    Optional<String> graph(UUID id) {
        return db.queryForList("SELECT graph::text FROM workflow_definition WHERE id=?", String.class,id)
                .stream().findFirst();
    }

    void createRun(UUID id, UUID definition) {
        db.update("INSERT INTO workflow_run(id,definition_id,state) VALUES (?,?,'RUNNING')", id,definition);
    }

    void step(UUID run, UUID id, String key, String state) {
        db.update("INSERT INTO step_run(run_id,id,step_key,state) VALUES (?,?,?,?)", run,id,key,state);
    }

    void edge(UUID run, UUID child, UUID parent) {
        db.update("INSERT INTO step_dependency(run_id,child_id,parent_id) VALUES (?,?,?)", run,child,parent);
    }

    Map<String,Object> metrics() {
        return db.queryForMap("""
                SELECT count(*) AS total,
                       count(*) FILTER (WHERE state='RUNNING') AS running,
                       count(*) FILTER (WHERE state='SUCCEEDED') AS succeeded,
                       count(*) FILTER (WHERE state='FAILED') AS failed,
                       (SELECT count(*) FROM step_attempt WHERE attempt_number>1) AS retries,
                       (SELECT count(*) FROM step_run WHERE state='READY' AND available_at<=now()) AS ready
                FROM workflow_run
                """);
    }

    Optional<Map<String,Object>> run(UUID id) {
        return db.queryForList("SELECT r.*,d.name FROM workflow_run r JOIN workflow_definition d ON r.definition_id=d.id WHERE r.id=?",id).stream().findFirst();
    }

    List<Map<String,Object>> steps(UUID id) {
        return db.queryForList("""
                SELECT id,step_key,state,attempt_count,max_attempts,worker_id,available_at
                FROM step_run WHERE run_id=? ORDER BY step_key
                """,id);
    }

    List<Map<String,Object>> attempts(UUID id) {
        return db.queryForList("""
                SELECT a.* FROM step_attempt a JOIN step_run s ON s.id=a.step_id
                WHERE s.run_id=? ORDER BY a.started_at,a.step_id,a.attempt_number
                """,id);
    }

    List<Map<String,Object>> list(String state, int size, long offset) {
        return db.queryForList("""
                SELECT r.*,d.name FROM workflow_run r JOIN workflow_definition d ON r.definition_id=d.id
                WHERE (?::text IS NULL OR r.state=?)
                ORDER BY r.created_at DESC,r.id DESC LIMIT ? OFFSET ?
                """,state,state,size,offset);
    }
}
