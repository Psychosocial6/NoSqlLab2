package com.example.nosqllab2.graph.query;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/admin/graph")
@ConditionalOnProperty(name = "graph.projection.enabled", havingValue = "true")
public class GraphQueryController {
    private final GraphQueryService queries;

    public GraphQueryController(GraphQueryService queries) {
        this.queries = queries;
    }

    @GetMapping("/neighbors")
    public Neighbors neighbors(@RequestParam @NotBlank String externalId,
                               @RequestParam(defaultValue = "2") @Min(1) @Max(2) int depth,
                               @RequestParam(defaultValue = "OUT") Direction direction,
                               @RequestParam(defaultValue = "false") boolean profile) {
        return queries.neighbors(externalId, depth, direction, profile);
    }

    @GetMapping("/permissions")
    public Permissions permissions(@RequestParam @NotBlank String userId) {
        return queries.permissions(userId);
    }

    @GetMapping("/components")
    public Components components() {
        return queries.components();
    }

    public enum Direction { OUT, IN, BOTH }
    public record Neighbor(String externalId, String label, int depth) {}
    public record Neighbors(String externalId, int depth, Direction direction, List<Neighbor> neighbors,
                            double elapsedMs, String profile) {}
    public record Permission(String externalId, String action, String resourceId, String path) {}
    public record Permissions(String userId, List<Permission> permissions, double elapsedMs) {}
    public record Component(String componentId, List<String> members) {}
    public record Components(String algorithm, String engine, String mode, long vertexCount, long edgeCount,
                             List<Component> components, double snapshotMs, double computeMs, double elapsedMs) {}
}
