package com.example.nosqllab2.graph.sync;

import com.example.nosqllab2.graph.sync.GraphProjectionController.ReconciliationResult;
import com.example.nosqllab2.graph.JanusGraphClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

@Component
@ConditionalOnProperty(name = "graph.projection.enabled", havingValue = "true")
class JanusGraphProjectionClient {
    private final JanusGraphClient graph;
    private final String script;

    JanusGraphProjectionClient(JanusGraphClient graph) throws IOException {
        this.graph = graph;
        this.script = new ClassPathResource("graph/reconcile.groovy").getContentAsString(StandardCharsets.UTF_8);
    }

    ReconciliationResult reconcile(GraphProjection projection, boolean dryRun) {
        var bindings = Map.of("owner", GraphProjection.OWNER, "vertices", projection.vertices(),
                "edges", projection.edges(), "dryRun", dryRun);
        return graph.execute(script, bindings, ReconciliationResult.class);
    }
}
