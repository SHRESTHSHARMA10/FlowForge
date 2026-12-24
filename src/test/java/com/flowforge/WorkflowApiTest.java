package com.flowforge;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WorkflowApiTest {
    private static final String GRAPH = """
            {"name":"report","steps":[
              {"key":"publish","handler":"PUBLISH","dependsOn":["sales","regions"]},
              {"key":"sales","handler":"SUM_SALES","dependsOn":["validate"]},
              {"key":"regions","handler":"COUNT_REGIONS","dependsOn":["validate"]},
              {"key":"validate","handler":"VALIDATE","dependsOn":[]}]}
            """;

    private ConfigurableApplicationContext start(PostgreSQLContainer<?> db) {
        return new SpringApplicationBuilder(FlowForgeApplication.class).run(
                "--spring.profiles.active=api","--server.port=0",
                "--spring.datasource.url=" + db.getJdbcUrl(),
                "--spring.datasource.username=" + db.getUsername(),
                "--spring.datasource.password=" + db.getPassword());
    }

    private MockMvc api(ConfigurableApplicationContext context) {
        return MockMvcBuilders.webAppContextSetup((WebApplicationContext) context).build();
    }

    private String id(String body) throws Exception {
        return new ObjectMapper().readTree(body).required("id").asText();
    }

    @Test void persistsDiamondAcrossRestarts() throws Exception {
        try (var db = new PostgreSQLContainer<>("postgres:16-alpine")) {
            db.start();
            String run;
            try (var context = start(db)) {
                var mvc = api(context);
                mvc.perform(post("/api/workflows").contentType("application/json")
                        .content(GRAPH.replace("[]","[\"publish\"]"))).andExpect(status().isBadRequest());
                mvc.perform(post("/api/workflows/{id}/runs", UUID.randomUUID())).andExpect(status().isNotFound());
                var definition = id(mvc.perform(post("/api/workflows").contentType("application/json")
                        .content(GRAPH)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
                run = id(mvc.perform(post("/api/workflows/{id}/runs", definition))
                        .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString());
                assertEquals(4, context.getBean(JdbcTemplate.class)
                        .queryForObject("SELECT count(*) FROM step_dependency", Integer.class));
            }
            try (var context = start(db)) {
                var mvc = api(context);
                mvc.perform(get("/api/runs/{id}",run)).andExpect(status().isOk())
                        .andExpect(jsonPath("$.steps.length()").value(4))
                        .andExpect(jsonPath("$.steps[3].step_key").value("validate"))
                        .andExpect(jsonPath("$.steps[3].state").value("READY"))
                        .andExpect(jsonPath("$.steps[0].state").value("BLOCKED"))
                        .andExpect(jsonPath("$.steps[1].state").value("BLOCKED"))
                        .andExpect(jsonPath("$.steps[2].state").value("BLOCKED"))
                        .andExpect(jsonPath("$.attempts").isEmpty());
                mvc.perform(get("/api/runs?state=RUNNING&size=1")).andExpect(jsonPath("$[0].id").value(run));
                mvc.perform(get("/api/metrics")).andExpect(status().isOk())
                        .andExpect(jsonPath("$.total").value(1))
                        .andExpect(jsonPath("$.running").value(1))
                        .andExpect(jsonPath("$.ready").value(1))
                        .andExpect(jsonPath("$.retries").value(0));
                mvc.perform(get("/api/runs")).andExpect(jsonPath("$[0].name").value("report"));
                mvc.perform(get("/dashboard.js")).andExpect(status().isOk());
                mvc.perform(get("/api/runs?size=0")).andExpect(status().isBadRequest());
                mvc.perform(get("/api/runs/{id}",UUID.randomUUID())).andExpect(status().isNotFound());
            }
        }
    }
}
