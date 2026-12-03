package com.example.nosqllab2.graph.benchmark;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/graph/benchmark")
@ConditionalOnProperty(name = "graph.projection.enabled", havingValue = "true")
public class GraphBenchmarkController {
    private final GraphBenchmarkService benchmark;

    public GraphBenchmarkController(GraphBenchmarkService benchmark) { this.benchmark = benchmark; }

    @PostMapping("/dataset")
    public Dataset prepare(@RequestParam(defaultValue = "5000") @Min(2) @Max(20000) int vertices) {
        return benchmark.prepare(vertices);
    }

    @GetMapping("/dataset")
    public Dataset status(@RequestParam(defaultValue = "5000") @Min(2) @Max(20000) int vertices) {
        return benchmark.status(vertices);
    }

    @DeleteMapping("/dataset")
    public Removed clear(@RequestParam(defaultValue = "5000") @Min(2) @Max(20000) int vertices) {
        return benchmark.clear(vertices);
    }

    @GetMapping("/traverse")
    public Traversal traverse(@RequestParam(defaultValue = "5000") @Min(2) @Max(20000) int vertices,
                              @RequestParam @Min(1) @Max(10000) int depth) {
        return benchmark.traverse(vertices, depth);
    }

    public record Dataset(String datasetId, String startExternalId, long vertices, long edges,
                          boolean reused, double generationMs, String storageBackend) {}
    public record Removed(String datasetId, long removedVertices, long removedEdges) {}
    public record Traversal(String runId, String datasetId, long graphVertices, long graphEdges, int depth,
                            long visitedVertices, long visitedEdges, double elapsedMs,
                            String storageBackend, double appElapsedMs) {}
}
