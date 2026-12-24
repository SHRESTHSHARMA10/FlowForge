package com.flowforge.workflow;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

@Service
class WorkflowService {
    private final WorkflowRepository repo;
    private final ObjectMapper json;

    WorkflowService(WorkflowRepository repo, ObjectMapper json) {
        this.repo = repo;
        this.json = json;
    }

    UUID define(WorkflowController.Definition definition) {
        if (definition.name() == null || definition.name().isBlank())
            throw new IllegalArgumentException("Missing workflow name");
        GraphValidator.executionOrder(definition.steps());
        UUID id = UUID.randomUUID();
        try {
            repo.define(id, definition.name(), json.writeValueAsString(definition));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        return id;
    }

    @Transactional
    public UUID start(UUID definitionId) {
        String graph = repo.graph(definitionId).orElseThrow(WorkflowService::missing);
        WorkflowController.Definition definition;
        try {
            definition = json.readValue(graph, WorkflowController.Definition.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Unreadable workflow", e);
        }
        UUID run = UUID.randomUUID();
        repo.createRun(run, definitionId);
        Map<String,UUID> ids = new HashMap<>();
        for (var step : definition.steps()) {
            UUID id = UUID.randomUUID();
            ids.put(step.key(), id);
            repo.step(run, id, step.key(), step.dependsOn().isEmpty() ? "READY" : "BLOCKED");
        }
        for (var step : definition.steps())
            for (String parent : step.dependsOn())
                repo.edge(run, ids.get(step.key()), ids.get(parent));
        return run;
    }

    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> detail(UUID id) {
        var run = repo.run(id).orElseThrow(WorkflowService::missing);
        run.put("steps", repo.steps(id));
        run.put("attempts", repo.attempts(id));
        return run;
    }

    Map<String,Object> metrics() {
        return repo.metrics();
    }

    List<Map<String,Object>> list(String state, int size, long offset) {
        return repo.list(state, size, offset);
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
}
