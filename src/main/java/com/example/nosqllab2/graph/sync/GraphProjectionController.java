package com.example.nosqllab2.graph.sync;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "graph.projection.enabled", havingValue = "true")
public class GraphProjectionController {
    private final GraphProjectionService projection;

    @PostMapping("/api/admin/graph/reconcile")
    public ReconciliationResult reconcile(@RequestParam(defaultValue = "true") boolean dryRun) {
        return projection.reconcile(dryRun);
    }

    public record ReconciliationResult(boolean dryRun, Changes vertices, Changes edges) {
        public record Changes(int added, int updated, int removed, int unchanged) {}
    }
}
