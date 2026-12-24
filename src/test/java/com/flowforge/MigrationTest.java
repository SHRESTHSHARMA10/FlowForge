package com.flowforge;

import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.context.WebServerApplicationContext;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import static org.junit.jupiter.api.Assertions.assertEquals;

class MigrationTest {
    @Test void migratesFreshDatabaseOnlyOnce() {
        try (var db = new PostgreSQLContainer<>("postgres:16-alpine")) {
            db.start();
            var flyway = Flyway.configure()
                    .dataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword()).load();
            assertEquals(1, flyway.migrate().migrationsExecuted);
            assertEquals(0, flyway.migrate().migrationsExecuted);
            for (String profile : new String[]{"api", "worker"}) {
                try (var context = new SpringApplicationBuilder(FlowForgeApplication.class)
                        .run("--spring.profiles.active=" + profile,
                                "--server.port=0",
                                "--spring.datasource.url=" + db.getJdbcUrl(),
                                "--spring.datasource.username=" + db.getUsername(),
                                "--spring.datasource.password=" + db.getPassword())) {
                    assertTrue(context.isActive());
                    assertEquals(profile.equals("api"), context instanceof WebServerApplicationContext);
                }
            }
        }
    }
}
