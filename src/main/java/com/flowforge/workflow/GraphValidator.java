package com.flowforge.workflow;

import java.util.*;

public final class GraphValidator {
    private static final Set<String> HANDLERS = Set.of("VALIDATE", "SUM_SALES", "COUNT_REGIONS", "PUBLISH");

    public record Step(String key, String handler, List<String> dependsOn) {}

    private GraphValidator() {}

    public static List<String> executionOrder(List<Step> steps) {
        if (steps == null || steps.isEmpty()) throw new IllegalArgumentException("Empty workflow");
        Map<String, Integer> remaining = new LinkedHashMap<>();
        Map<String, List<String>> children = new HashMap<>();
        for (Step step : steps) {
            if (step == null || step.key() == null || step.key().isBlank())
                throw new IllegalArgumentException("Missing step key");
            if (step.handler() == null || !HANDLERS.contains(step.handler()))
                throw new IllegalArgumentException("Unknown handler for " + step.key());
            if (step.dependsOn() == null)
                throw new IllegalArgumentException("Missing dependencies for " + step.key());
            if (remaining.put(step.key(), step.dependsOn().size()) != null)
                throw new IllegalArgumentException("Duplicate key " + step.key());
            children.put(step.key(), new ArrayList<>());
        }

        Queue<String> ready = new ArrayDeque<>();
        for (Step step : steps) {
            Set<String> seen = new HashSet<>();
            for (String parent : step.dependsOn()) {
                if (!remaining.containsKey(parent))
                    throw new IllegalArgumentException("Unknown parent " + parent + " for " + step.key());
                if (!seen.add(parent))
                    throw new IllegalArgumentException("Duplicate parent " + parent + " for " + step.key());
                children.get(parent).add(step.key());
            }
            if (step.dependsOn().isEmpty()) ready.add(step.key());
        }

        List<String> order = new ArrayList<>();
        while (!ready.isEmpty()) {
            String key = ready.remove();
            order.add(key);
            for (String child : children.get(key)) {
                if (remaining.merge(child, -1, Integer::sum) == 0) ready.add(child);
            }
        }
        if (order.size() != steps.size()) {
            order.forEach(remaining::remove);
            throw new IllegalArgumentException("Cycle blocks " + remaining.keySet());
        }
        return List.copyOf(order);
    }
}
