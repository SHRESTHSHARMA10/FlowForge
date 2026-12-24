package com.flowforge.workflow;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@org.springframework.test.context.TestExecutionListeners(org.springframework.test.context.support.DependencyInjectionTestExecutionListener.class)
@WebMvcTest(WorkflowController.class)
@ActiveProfiles("api")
class DashboardWebTest {
    @TestConfiguration
    static class Fixture {
        @Bean WorkflowService service() {
            return new WorkflowService(null,null) {
                @Override Map<String,Object> metrics() {
                    return Map.of("total",5,"running",1,"succeeded",3,"failed",1,"ready",2,"retries",4);
                }
            };
        }
    }

    @Autowired MockMvc mvc;

    @Test void servesDashboardAndAssets() throws Exception {
        mvc.perform(get("/")).andExpect(status().isOk()).andExpect(forwardedUrl("index.html"));
        mvc.perform(get("/index.html")).andExpect(status().isOk())
                .andExpect(content().string(containsString("/dashboard.js")));
        mvc.perform(get("/dashboard.js")).andExpect(status().isOk())
                .andExpect(content().string(containsString("Workflow monitor")));
        mvc.perform(get("/monitor.css")).andExpect(status().isOk());
    }

    @Test void exposesMetrics() throws Exception {
        mvc.perform(get("/api/metrics")).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(5))
                .andExpect(jsonPath("$.retries").value(4));
    }
}
