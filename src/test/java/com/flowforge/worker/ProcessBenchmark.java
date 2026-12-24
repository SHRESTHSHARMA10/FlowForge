package com.flowforge.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flowforge.FlowForgeApplication;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

// Explicit opt-in: sh mvnw -Dtest=ProcessBenchmark test
public class ProcessBenchmark {
    private static final String GRAPH = """
            {"name":"Regional sales report","steps":[
             {"key":"validate","handler":"VALIDATE","dependsOn":[]},
             {"key":"sales","handler":"SUM_SALES","dependsOn":["validate"]},
             {"key":"regions","handler":"COUNT_REGIONS","dependsOn":["validate"]},
             {"key":"publish","handler":"PUBLISH","dependsOn":["sales","regions"]}]}
            """;
    private final List<Process> workers = new ArrayList<>();
    private final HttpClient client = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();
    private final StringBuilder report = new StringBuilder();
    private JdbcTemplate db;
    private String base;
    private PostgreSQLContainer<?> pg;
    private int serial;

    public static class SlowPublish {
        @Bean @Primary ReportHandlers slow(ObjectMapper mapper) {
            return new ReportHandlers(mapper) {
                @Override String execute(String handler, String parents) throws Exception {
                    if ("PUBLISH".equals(handler)) {
                        System.out.println("INSIDE_PUBLISH");
                        Thread.sleep(90000);
                    }
                    return super.execute(handler,parents);
                }
            };
        }
    }

    public static void main(String[] args) {
        var app = new SpringApplicationBuilder(FlowForgeApplication.class);
        if (args.length>0) app.sources(SlowPublish.class);
        app.run("--spring.profiles.active=worker","--flowforge.capacity=2");
    }

    private void await(String label, int seconds, BooleanSupplier done) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);
        while (!done.getAsBoolean()) {
            for (Process p:workers) assertTrue(p.isAlive(),"Worker exited, inspect target/worker-*.log");
            if (System.nanoTime()>deadline) fail("Timeout: "+label);
            Thread.sleep(100);
        }
    }

    private int count(String sql, Object... args) {
        return db.queryForObject(sql,Integer.class,args);
    }

    private Process launch(boolean slow) throws Exception {
        int registered=count("SELECT count(*) FROM worker");
        var command=new ArrayList<>(List.of(System.getProperty("java.home")+"/bin/java","-Xmx256m","-cp",
                System.getProperty("surefire.test.class.path",System.getProperty("java.class.path")),
                ProcessBenchmark.class.getName()));
        if (slow) command.add("slow");
        var builder=new ProcessBuilder(command);
        builder.environment().put("DB_URL",pg.getJdbcUrl());
        builder.environment().put("DB_PASSWORD",pg.getPassword());
        builder.environment().put("SPRING_DATASOURCE_USERNAME",pg.getUsername());
        var p=builder.redirectErrorStream(true).redirectOutput(Path.of("target/worker-"+(++serial)+".log").toFile()).start();
        workers.add(p);
        await("registration",40,()->count("SELECT count(*) FROM worker")>registered);
        return p;
    }

    private void stopAll() throws Exception {
        for (var p:workers) p.destroy();
        for (var p:workers) if (!p.waitFor(8,TimeUnit.SECONDS)) p.destroyForcibly().waitFor();
        workers.clear();
    }

    private UUID post(String path,String body) throws Exception {
        var req=HttpRequest.newBuilder(URI.create(base+"/api/"+path)).timeout(Duration.ofSeconds(10))
                .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
        var response=client.send(req,HttpResponse.BodyHandlers.ofString());
        assertTrue(response.statusCode()==201 || response.statusCode()==202,response.body());
        return UUID.fromString(json.readTree(response.body()).required("id").asText());
    }

    private void capture(String name) throws Exception {
        String chrome=System.getenv("FLOWFORGE_CHROME");
        if (chrome==null) return;
        Path out=Path.of("target",name+".png").toAbsolutePath();
        var p=new ProcessBuilder(chrome,"--headless","--no-first-run","--disable-background-networking",
                "--user-data-dir="+Files.createTempDirectory(Path.of("target").toAbsolutePath(),"chrome-"),
                "--window-size=1340,1580","--virtual-time-budget=3000","--screenshot="+out,base+"/")
                .redirectErrorStream(true).redirectOutput(Path.of("target",name+".log").toFile()).start();
        if(!p.waitFor(25,TimeUnit.SECONDS)) {p.destroyForcibly(); fail("Chrome timeout");}
        assertEquals(0,p.exitValue());
        assertTrue(Files.size(out)>10000);
    }

    private void crash(WorkerRepository repo) throws Exception {
        Process victim=launch(true);
        UUID definition=post("workflows",GRAPH);
        UUID run=post("workflows/"+definition+"/runs","");
        await("publish handler",25,()->{
            try { return Files.readString(Path.of("target/worker-1.log")).contains("INSIDE_PUBLISH"); }
            catch(Exception ex) { throw new IllegalStateException(ex); }
        });
        var claim=db.queryForObject("""
                SELECT id,lease_token FROM step_run WHERE run_id=? AND step_key='publish' AND state='RUNNING'
                """,(rs,i)->new WorkerRepository.Claim(rs.getObject(1,UUID.class),run,rs.getObject(2,UUID.class),1,"PUBLISH"),run);
        assertEquals(3,count("SELECT count(*) FROM step_result"));
        long start=System.nanoTime();
        victim.destroyForcibly();
        assertTrue(victim.waitFor(5,TimeUnit.SECONDS));
        assertNotEquals(0,victim.exitValue());
        workers.remove(victim);
        System.out.println("Killed JVM "+victim.pid()+" during PUBLISH. Waiting for the actual lease deadline.");
        await("database lease expiry",25,()->repo.expired().stream().anyMatch(c->c.id().equals(claim.id())));
        double expiry=seconds(start);
        assertFalse(repo.complete(claim,"{}"));
        Process replacement=launch(false);
        await("recovery",30,()->count("SELECT count(*) FROM workflow_run WHERE state='SUCCEEDED'")==1);
        double recovered=seconds(start);
        assertFalse(repo.complete(claim,"{}"));
        assertEquals(4,count("SELECT count(*) FROM step_result"));
        assertEquals(4,count("SELECT count(DISTINCT step_id) FROM step_attempt WHERE outcome='SUCCEEDED'"));
        assertEquals(5,count("SELECT count(*) FROM step_attempt"));
        assertEquals(1,count("SELECT count(*) FROM step_attempt WHERE step_id=? AND outcome='EXPIRED'",claim.id()));
        assertEquals(2,count("SELECT count(DISTINCT worker_id) FROM step_attempt WHERE step_id=?",claim.id()));
        assertEquals(3,count("SELECT count(*) FROM step_run WHERE step_key<>'publish' AND attempt_count=1"));
        report.append(String.format(Locale.ROOT,
                "Crash run %s: JVM %d exited %d during PUBLISH, replacement JVM %d. Expiry observed %.3f s after kill, success %.3f s after kill. 1 expired attempt, 1 retry, 4 unique successes, 4 results. Stale completion rejected before and after replacement.%n",
                run,victim.pid(),victim.exitValue(),replacement.pid(),expiry,recovered));
        capture("recovery");
    }

    private double seconds(long start) { return (System.nanoTime()-start)/1e9; }

    private void batch(int n) throws Exception {
        UUID def=post("workflows",GRAPH);
        for(int i=0;i<n;i++) post("workflows/"+def+"/runs","");
        await("batch "+n,180,()->count("SELECT count(*) FROM workflow_run WHERE definition_id=? AND state='RUNNING'",def)==0);
        var row=db.queryForMap("""
                SELECT count(*) AS jobs,count(*) FILTER(WHERE state='FAILED') AS failures,
                  extract(epoch FROM max(finished_at)-min(created_at)) AS seconds,
                  percentile_disc(0.50) WITHIN GROUP (ORDER BY extract(epoch FROM finished_at-created_at)*1000) AS p50,
                  percentile_disc(0.95) WITHIN GROUP (ORDER BY extract(epoch FROM finished_at-created_at)*1000) AS p95,
                  percentile_disc(0.99) WITHIN GROUP (ORDER BY extract(epoch FROM finished_at-created_at)*1000) AS p99
                FROM workflow_run WHERE definition_id=?
                """,def);
        int retries=count("""
                SELECT count(*) FROM workflow_run r JOIN step_run s ON s.run_id=r.id
                JOIN step_attempt a ON a.step_id=s.id WHERE definition_id=? AND attempt_number>1
                """,def);
        int failures=((Number)row.get("failures")).intValue();
        double duration=((Number)row.get("seconds")).doubleValue();
        assertEquals(n,((Number)row.get("jobs")).intValue());
        assertEquals(4*(n-failures),count("""
                SELECT count(*) FROM workflow_run r JOIN step_run s ON s.run_id=r.id
                JOIN step_result t ON t.step_id=s.id WHERE definition_id=? AND r.state='SUCCEEDED'
                """,def));
        String result=String.format(Locale.ROOT,"%d | %d | %.3f | %.2f | %.1f | %.1f | %.1f | %d | %d | %.2f%%%n",
                workers.size(),n,duration,(n-failures)/duration,row.get("p50"),row.get("p95"),row.get("p99"),retries,failures,100.0*failures/n);
        report.append(result);
        System.out.print(result);
    }

    @Test void measure() throws Exception {
        try(var postgres=new PostgreSQLContainer<>("postgres:16-alpine")) {
            pg=postgres;
            pg.start();
            try(var ctx=new SpringApplicationBuilder(FlowForgeApplication.class).run("--spring.profiles.active=api",
                    "--server.port=0","--spring.datasource.url="+pg.getJdbcUrl(),
                    "--spring.datasource.username="+pg.getUsername(),"--spring.datasource.password="+pg.getPassword())) {
                base="http://127.0.0.1:"+((WebServerApplicationContext)ctx).getWebServer().getPort();
                db=ctx.getBean(JdbcTemplate.class);
                report.append(Instant.now()+" | "+System.getProperty("os.name")+" "+System.getProperty("os.version")+" "+
                        System.getProperty("os.arch")+" | "+Runtime.getRuntime().availableProcessors()+" logical CPUs | Java "+
                        System.getProperty("java.version")+" | PostgreSQL "+db.queryForObject("SHOW server_version",String.class)+"\n");
                try {
                    crash(ctx.getBean(WorkerRepository.class));
                    report.append("workers | jobs | elapsed s | jobs/s | p50 ms | p95 ms | p99 ms | retries | failed | failure rate\n");
                    for(int w:new int[]{1,3}) {
                        while(workers.size()<w) launch(false);
                        for(int n:new int[]{10,100}) batch(n);
                    }
                    capture("dashboard");
                    Files.writeString(Path.of("target/benchmark.txt"),report);
                    System.out.println(report);
                } finally { stopAll(); }
            }
        }
    }
}
