package com.flowforge.worker;

import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("api")
class WorkerController {
    private final WorkerRepository repository;

    WorkerController(WorkerRepository repository) {
        this.repository = repository;
    }

    @GetMapping("/api/workers")
    List<Map<String,Object>> workers() {
        return repository.workers();
    }
}
