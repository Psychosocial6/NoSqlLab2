package com.example.nosqllab2.graph.sync;

import com.example.nosqllab2.graph.sync.GraphProjectionController.ReconciliationResult;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

@Component
@ConditionalOnProperty(name = "graph.projection.enabled", havingValue = "true")
class JanusGraphProjectionClient {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json;
    private final URI endpoint;

    JanusGraphProjectionClient(ObjectMapper json,
                               @Value("${graph.projection.endpoint:http://127.0.0.1:8182/}") URI endpoint) {
        this.json = json;
        this.endpoint = endpoint.resolve("/reconcile");
    }

    ReconciliationResult reconcile(GraphProjection projection, boolean dryRun) {
        Map<String, Object> payload = Map.of("vertices", projection.vertices(), "edges", projection.edges(), "dryRun", dryRun);
        try {
            HttpRequest request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(130))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                JsonNode body = json.readTree(response.body());
                throw new DataAccessResourceFailureException("JanusGraph reconciliation failed: "
                        + body.path("message").asString("HTTP " + response.statusCode()));
            }
            return json.readValue(response.body(), ReconciliationResult.class);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new DataAccessResourceFailureException("Interrupted while reconciling JanusGraph", exception);
        } catch (IOException | JacksonException exception) {
            throw new DataAccessResourceFailureException("Cannot reconcile JanusGraph", exception);
        }
    }
}
