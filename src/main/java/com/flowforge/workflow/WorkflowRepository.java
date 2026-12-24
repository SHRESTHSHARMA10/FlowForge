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

    Optional<Map<String,Object>> run(UUID id) {
        return db.queryForList("SELECT * FROM workflow_run WHERE id=?",id).stream().findFirst();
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
                SELECT * FROM workflow_run WHERE (?::text IS NULL OR state=?)
                ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?
                """,state,state,size,offset);
    }
}
