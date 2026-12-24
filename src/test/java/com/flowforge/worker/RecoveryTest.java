package com.flowforge.worker;

import com.flowforge.FlowForgeApplication;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import static org.junit.jupiter.api.Assertions.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RecoveryTest {
    private final PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");
    private ConfigurableApplicationContext context;
    private WorkerRepository repo;
    private JdbcTemplate db;
    private final UUID first = UUID.randomUUID(), second = UUID.randomUUID();

    @BeforeAll void start() {
        pg.start();
        context = new SpringApplicationBuilder(FlowForgeApplication.class).run(
                "--spring.profiles.active=api","--server.port=0",
                "--spring.datasource.url="+pg.getJdbcUrl(),
                "--spring.datasource.username="+pg.getUsername(),
                "--spring.datasource.password="+pg.getPassword());
        repo = context.getBean(WorkerRepository.class);
        db = context.getBean(JdbcTemplate.class);
        repo.register(first,1);
        repo.register(second,1);
    }

    @AfterAll void stop() {
        if (context != null) context.close();
        pg.stop();
    }

    @BeforeEach void setup() {
        db.execute("TRUNCATE workflow_definition CASCADE");
        db.update("""
                INSERT INTO workflow_definition VALUES (gen_random_uuid(),'test',
                '{"steps":[{"key":"root","handler":"VALIDATE","dependsOn":[]},
                {"key":"child","handler":"SUM_SALES","dependsOn":["root"]},
                {"key":"join","handler":"PUBLISH","dependsOn":["child"]},
                {"key":"other","handler":"COUNT_REGIONS","dependsOn":[]}]}')
                """);
        db.update("INSERT INTO workflow_run(id,definition_id,state) SELECT gen_random_uuid(),id,'RUNNING' FROM workflow_definition");
        db.update("""
                INSERT INTO step_run(id,run_id,step_key,state,available_at)
                SELECT gen_random_uuid(),id,k,CASE WHEN k IN ('child','join') THEN 'BLOCKED' ELSE 'READY' END,
                    CASE WHEN k='root' THEN now()-interval '1 second' ELSE now() END
                FROM workflow_run CROSS JOIN unnest(ARRAY['root','child','join','other']) AS keys(k)
                """);
        db.update("""
                INSERT INTO step_dependency SELECT a.run_id,a.id,b.id FROM step_run a,step_run b
                WHERE (a.step_key,b.step_key) IN (('child','root'),('join','child'))
                """);
    }

    private void makeDue() {
        db.update("UPDATE step_run SET available_at=now()-interval '1 hour' WHERE step_key='root'");
    }

    @Test void onlyOneRecoveryWinsAndOldTokenCannotWrite() throws Exception {
        var old = repo.claim(first).orElseThrow();
        assertTrue(repo.renew(old));
        assertFalse(repo.expire(old));
        db.update("UPDATE step_run SET lease_expires_at=now()-interval '1 second' WHERE id=?",old.id());
        assertFalse(repo.renew(old));
        var stale = repo.expired().getFirst();
        var gate = new CyclicBarrier(2);
        Callable<Boolean> recover = () -> {
            gate.await(5,TimeUnit.SECONDS);
            return repo.expire(stale);
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(recover);
            var b = pool.submit(recover);
            assertNotEquals(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS));
        }
        assertEquals("EXPIRED",db.queryForObject("SELECT outcome FROM step_attempt",String.class));
        makeDue();
        var retry = repo.claim(second).orElseThrow();
        assertEquals(old.id(),retry.id());
        assertEquals(2,retry.attempt());
        assertNotEquals(old.token(),retry.token());
        assertFalse(repo.fail(old,"late"));
        assertFalse(repo.complete(old,"{}"));
        assertTrue(repo.complete(retry,"{}"));
    }

    @Test void deadStepSkipsDescendantsButIndependentWorkFinishes() {
        var root = repo.claim(first).orElseThrow();
        var other = repo.claim(second).orElseThrow();
        for (int i=1; i<=3; i++) {
            assertEquals(i,root.attempt());
            assertTrue(repo.fail(root,"test failure"));
            if (i<3) {
                double delay = db.queryForObject("""
                        SELECT extract(epoch FROM s.available_at-a.ended_at)
                        FROM step_run s JOIN step_attempt a ON a.step_id=s.id
                        WHERE s.id=? AND a.attempt_number=?
                        """,Double.class,root.id(),i);
                assertEquals((double)i,delay,0.5);
                makeDue();
                root = repo.claim(first).orElseThrow();
            }
        }
        assertEquals(2,db.queryForObject("SELECT count(*) FROM step_run WHERE state='SKIPPED'",Integer.class));
        assertEquals("DEAD",db.queryForObject("SELECT state FROM step_run WHERE id=?",String.class,root.id()));
        assertEquals("RUNNING",db.queryForObject("SELECT state FROM workflow_run",String.class));
        assertTrue(repo.complete(other,"{}"));
        assertEquals("FAILED",db.queryForObject("SELECT state FROM workflow_run",String.class));
        assertTrue(repo.claim(first).isEmpty());
    }
}
