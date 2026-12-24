package com.flowforge.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReportHandlersTest {
    private final ObjectMapper json = new ObjectMapper();
    private final ReportHandlers handlers = new ReportHandlers(json);

    @Test void computesReport() throws Exception {
        assertEquals("{\"rows\":3}",handlers.execute("VALIDATE","{}"));
        var report = json.createObjectNode();
        report.set("sales",json.readTree(handlers.execute("SUM_SALES","{}")));
        report.set("regions",json.readTree(handlers.execute("COUNT_REGIONS","{}")));
        assertEquals(json.readTree("""
                {"sales":{"totalCents":2500},"regions":{"north":2,"south":1}}
                """),json.readTree(handlers.execute("PUBLISH",report.toString())));
    }

    @Test void rejectsUnknownHandler() {
        assertThrows(IllegalArgumentException.class,() -> handlers.execute("UNKNOWN","{}"));
    }

    @Test void rejectsInvalidCapacity() {
        assertThrows(IllegalArgumentException.class,() -> new WorkerRuntime(null,handlers,0));
        assertThrows(IllegalArgumentException.class,() -> new WorkerRuntime(null,handlers,33));
    }
}
