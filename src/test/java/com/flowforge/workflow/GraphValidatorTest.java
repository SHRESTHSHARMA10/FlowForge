package com.flowforge.workflow;

import com.flowforge.workflow.GraphValidator.Step;
import java.util.List;
import org.junit.jupiter.api.Test;
import static com.flowforge.workflow.GraphValidator.executionOrder;
import static org.junit.jupiter.api.Assertions.*;

class GraphValidatorTest {
    private Step step(String key, String... parents) {
        return new Step(key, "VALIDATE", List.of(parents));
    }

    private void rejects(Step... steps) {
        assertThrows(IllegalArgumentException.class, () -> executionOrder(List.of(steps)));
    }

    @Test void diamond() {
        var graph = List.of(new Step("publish", "PUBLISH", List.of("sales", "regions")),
                new Step("sales", "SUM_SALES", List.of("validate")),
                new Step("regions", "COUNT_REGIONS", List.of("validate")), step("validate"));
        assertEquals(List.of("validate", "sales", "regions", "publish"), executionOrder(graph));
    }

    @Test void emptyGraph() { rejects(); }
    @Test void duplicateKeys() { rejects(step("a"), step("a")); }
    @Test void missingParent() { rejects(step("b", "a")); }
    @Test void duplicateEdge() { rejects(step("a"), step("b", "a", "a")); }
    @Test void selfLoop() { rejects(step("a", "a")); }
    @Test void disconnectedCycle() { rejects(step("root"), step("a", "b"), step("b", "a")); }
    @Test void unknownHandler() { rejects(new Step("a", "OTHER", List.of())); }
    @Test void blankKey() { rejects(step(" ")); }
}
