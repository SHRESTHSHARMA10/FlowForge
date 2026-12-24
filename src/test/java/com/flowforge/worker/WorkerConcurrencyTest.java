package com.flowforge.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WorkerConcurrencyTest {
    private static final String GRAPH = """
            {"name":"report","steps":[
                {"key":"validate","handler":"VALIDATE","dependsOn":[]},
                {"key":"sales","handler":"SUM_SALES","dependsOn":["validate"]},
                {"key":"regions","handler":"COUNT_REGIONS","dependsOn":["validate"]},
                {"key":"publish","handler":"PUBLISH","dependsOn":["sales","regions"]}]}
            """;

    private <T> List<T> race(Callable<T> left, Callable<T> right) throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> { barrier.await(5,TimeUnit.SECONDS); return left.call(); });
            var b = pool.submit(() -> { barrier.await(5,TimeUnit.SECONDS); return right.call(); });
            return List.of(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS));
        }
    }

    @Test void competingWorkersCompleteDiamondOnce() throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:16-alpine")) {
            pg.start();
            try (var context = new SpringApplicationBuilder(com.flowforge.FlowForgeApplication.class)
                    .run("--spring.profiles.active=api","--server.port=0",
                            "--spring.datasource.url="+pg.getJdbcUrl(),
                            "--spring.datasource.username="+pg.getUsername(),
                            "--spring.datasource.password="+pg.getPassword())) {
                var mvc = MockMvcBuilders.webAppContextSetup((WebApplicationContext)context).build();
                var json = context.getBean(ObjectMapper.class);
                var repo = context.getBean(WorkerRepository.class);
                var db = context.getBean(JdbcTemplate.class);
                var handlers = context.getBean(ReportHandlers.class);
                var body = mvc.perform(post("/api/workflows").contentType("application/json").content(GRAPH))
                        .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
                mvc.perform(post("/api/workflows/{id}/runs",json.readTree(body).get("id").asText()))
                        .andExpect(status().isAccepted());
                UUID a = UUID.randomUUID(), b = UUID.randomUUID();
                repo.register(a,1);
                repo.register(b,1);
                repo.heartbeat(a);
                mvc.perform(get("/api/workers")).andExpect(jsonPath("$.length()").value(2));
                var roots = race(() -> repo.claim(a),() -> repo.claim(b)).stream()
                        .flatMap(Optional::stream).toList();
                assertEquals(1,roots.size());
                var root = roots.getFirst();
                assertFalse(repo.complete(new WorkerRepository.Claim(root.id(),root.run(),
                        UUID.randomUUID(),1,root.handler()),"{}"));
                assertTrue(repo.complete(root,handlers.execute(root.handler(),"{}")));
                assertFalse(repo.complete(root,"{}"));
                var branches = race(() -> repo.claim(a).orElseThrow(),() -> repo.claim(b).orElseThrow());
                var l = branches.getFirst();
                var r = branches.getLast();
                assertNotEquals(l.id(),r.id());
                assertTrue(repo.claim(a).isEmpty());
                assertEquals(List.of(true,true),race(
                        () -> repo.complete(l,handlers.execute(l.handler(),"{}")),
                        () -> repo.complete(r,handlers.execute(r.handler(),"{}"))));
                var join = repo.claim(b).orElseThrow();
                assertEquals("PUBLISH",join.handler());
                var result = repo.parentResults(join.id());
                assertEquals(2500,json.readTree(result).at("/sales/totalCents").asInt());
                assertTrue(repo.complete(join,result));
                assertTrue(repo.claim(a).isEmpty());
                assertEquals(4,db.queryForObject("SELECT count(*) FROM step_attempt WHERE outcome='SUCCEEDED'",Integer.class));
                assertEquals(4,db.queryForObject("SELECT count(*) FROM step_result",Integer.class));
                mvc.perform(get("/api/runs/{id}",root.run())).andExpect(jsonPath("$.state").value("SUCCEEDED"));
            }
        }
    }
}
