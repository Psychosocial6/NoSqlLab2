package com.example.nosqllab2.graph.benchmark;

import com.example.nosqllab2.exceptions.ApplicationException;
import com.example.nosqllab2.graph.benchmark.GraphBenchmarkController.Dataset;
import com.example.nosqllab2.graph.benchmark.GraphBenchmarkController.Removed;
import com.example.nosqllab2.graph.benchmark.GraphBenchmarkController.Traversal;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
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

@Service
@ConditionalOnProperty(name = "graph.projection.enabled", havingValue = "true")
public class GraphBenchmarkService {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json;
    private final URI endpoint;

    public GraphBenchmarkService(ObjectMapper json,
            @Value("${graph.projection.endpoint:http://127.0.0.1:8182/}") URI endpoint) {
        this.json = json;
        this.endpoint = endpoint;
    }

    Dataset prepare(int vertices) {
        validateVertices(vertices);
        return request("dataset", Map.of("vertices", vertices), Duration.ofMinutes(10), Dataset.class);
    }

    Dataset status(int vertices) {
        validateVertices(vertices);
        return request("status", Map.of("vertices", vertices), Duration.ofSeconds(130), Dataset.class);
    }

    Removed clear(int vertices) {
        validateVertices(vertices);
        return request("clear", Map.of("vertices", vertices), Duration.ofMinutes(10), Removed.class);
    }

    Traversal traverse(int vertices, int depth) {
        validateVertices(vertices);
        if (depth < 1 || depth >= vertices || depth > 10_000) {
            throw new ApplicationException(HttpStatus.BAD_REQUEST, "depth must be 1..min(vertices - 1, 10000)");
        }
        long started = System.nanoTime();
        ServerTraversal result = request("traverse", Map.of("vertices", vertices, "depth", depth),
                Duration.ofSeconds(130), ServerTraversal.class);
        return new Traversal(result.runId(), result.datasetId(), result.graphVertices(), result.graphEdges(), result.depth(),
                result.visitedVertices(), result.visitedEdges(), result.elapsedMs(), result.storageBackend(),
                (System.nanoTime() - started) / 1_000_000.0);
    }

    private <T> T request(String operation, Map<String, ?> payload, Duration timeout, Class<T> resultType) {
        try {
            HttpRequest request = HttpRequest.newBuilder(endpoint.resolve("/benchmark/" + operation)).timeout(timeout)
                    .header("Content-Type", "application/json").header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload))).build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                JsonNode body = json.readTree(response.body());
                String message = body.path("message").asString("HTTP " + response.statusCode());
                if (response.statusCode() == 400 || response.statusCode() == 404 || response.statusCode() == 409) {
                    throw new ApplicationException(HttpStatus.valueOf(response.statusCode()), message);
                }
                throw new DataAccessResourceFailureException("JanusGraph benchmark failed: " + message);
            }
            return json.readValue(response.body(), resultType);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new DataAccessResourceFailureException("Interrupted while running JanusGraph benchmark", exception);
        } catch (IOException | JacksonException exception) {
            throw new DataAccessResourceFailureException("Cannot run JanusGraph benchmark", exception);
        }
    }

    private static void validateVertices(int vertices) {
        if (vertices < 2 || vertices > 20_000) {
            throw new ApplicationException(HttpStatus.BAD_REQUEST, "vertices must be 2..20000");
        }
    }

    @PreDestroy
    void close() { http.close(); }

    public record ServerTraversal(String runId, String datasetId, long graphVertices, long graphEdges, int depth,
                                  long visitedVertices, long visitedEdges, double elapsedMs, String storageBackend) {}
}
