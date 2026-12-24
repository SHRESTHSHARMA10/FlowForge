package com.flowforge.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
class ReportHandlers {
    private record Sale(String region, int cents) {}
    private static final List<Sale> SALES = List.of(
            new Sale("north",1200), new Sale("south",800), new Sale("north",500));
    private final ObjectMapper json;

    ReportHandlers(ObjectMapper json) {
        this.json = json;
    }

    String execute(String handler, String parents) throws Exception {
        return switch (handler) {
            case "VALIDATE" -> {
                if (SALES.stream().anyMatch(s -> s.region().isBlank() || s.cents()<0))
                    throw new IllegalStateException("Invalid sale");
                yield json.writeValueAsString(Map.of("rows",SALES.size()));
            }
            case "SUM_SALES" -> json.writeValueAsString(Map.of("totalCents",
                    SALES.stream().mapToLong(Sale::cents).sum()));
            case "COUNT_REGIONS" -> json.writeValueAsString(SALES.stream()
                    .collect(Collectors.groupingBy(Sale::region,Collectors.counting())));
            case "PUBLISH" -> parents;
            default -> throw new IllegalArgumentException("Unknown handler");
        };
    }
}
