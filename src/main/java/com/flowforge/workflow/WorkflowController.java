package com.flowforge.workflow;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

@RestController
@Profile("api")
@RequestMapping("/api")
class WorkflowController {
    private final WorkflowService service;

    WorkflowController(WorkflowService service) {
        this.service = service;
    }

    record Definition(String name, List<GraphValidator.Step> steps) {}
    record Created(UUID id) {}

    @PostMapping("/workflows")
    @ResponseStatus(HttpStatus.CREATED)
    Created define(@RequestBody Definition definition) {
        return new Created(service.define(definition));
    }

    @PostMapping("/workflows/{id}/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Created start(@PathVariable UUID id) {
        return new Created(service.start(id));
    }

    @GetMapping("/runs/{id}")
    Map<String,Object> detail(@PathVariable UUID id) {
        return service.detail(id);
    }

    @GetMapping("/metrics")
    Map<String,Object> metrics() {
        return service.metrics();
    }

    @GetMapping("/runs")
    List<Map<String,Object>> list(@RequestParam(defaultValue="0") int page,
                                  @RequestParam(defaultValue="20") int size,
                                  @RequestParam(required=false) String state) {
        if (page < 0 || size < 1 || size > 100 ||
                (state != null && !Set.of("RUNNING","SUCCEEDED","FAILED").contains(state)))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return service.list(state, size, (long) page * size);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String,String> invalid(IllegalArgumentException e) {
        return Map.of("error", e.getMessage());
    }
}
