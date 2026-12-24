package com.flowforge.worker;

import jakarta.annotation.PreDestroy;
import java.util.UUID;
import java.util.concurrent.*;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ApplicationArguments;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("worker")
class WorkerRuntime implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(WorkerRuntime.class);
    private final java.util.Set<WorkerRepository.Claim> active = ConcurrentHashMap.newKeySet();
    private final UUID id = UUID.randomUUID();
    private final WorkerRepository repo;
    private final ReportHandlers handlers;
    private final int capacity;
    private final ScheduledExecutorService pool;

    WorkerRuntime(WorkerRepository repo, ReportHandlers handlers,
                  @Value("${flowforge.capacity:2}") int capacity) {
        if (capacity < 1 || capacity > 32) throw new IllegalArgumentException("Capacity must be 1–32");
        this.repo = repo;
        this.handlers = handlers;
        this.capacity = capacity;
        pool = Executors.newScheduledThreadPool(capacity + 2);
    }

    public void run(ApplicationArguments args) {
        repo.register(id,capacity);
        log.info("Registered worker {} with {} slots",id,capacity);
        pool.scheduleWithFixedDelay(() -> safely(() -> repo.heartbeat(id)),5,5,TimeUnit.SECONDS);
        pool.scheduleWithFixedDelay(() -> safely(this::renew),5,5,TimeUnit.SECONDS);
        pool.scheduleWithFixedDelay(() -> safely(this::recover),0,1,TimeUnit.SECONDS);
        for (int i=0; i<capacity; i++)
            pool.scheduleWithFixedDelay(() -> safely(this::poll),0,250,TimeUnit.MILLISECONDS);
    }

    private void safely(Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            log.error("Worker {} polling error",id,e);
        }
    }

    private void renew() {
        for (var c : active) safely(() -> {
            if (!repo.renew(c)) active.remove(c);
        });
    }

    private void recover() {
        for (var c : repo.expired()) safely(() -> repo.expire(c));
    }

    private void poll() {
        repo.claim(id).ifPresent(c -> {
            active.add(c);
            try {
                String parents = c.handler().equals("PUBLISH") ? repo.parentResults(c.id()) : "{}";
                if (!repo.complete(c,handlers.execute(c.handler(),parents)))
                    log.warn("Rejected stale completion for {}",c.id());
            } catch (Exception e) {
                log.error("Step {} did not complete",c.id(),e);
                repo.fail(c,e.getClass().getSimpleName());
            } finally {
                active.remove(c);
            }
        });
    }

    @PreDestroy
    void stop() {
        pool.shutdown();
        try {
            if (!pool.awaitTermination(5,TimeUnit.SECONDS)) pool.shutdownNow();
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
