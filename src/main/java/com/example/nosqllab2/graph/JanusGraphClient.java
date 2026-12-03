package com.example.nosqllab2.graph;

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
public class JanusGraphClient {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json;
    private final URI endpoint;

    public JanusGraphClient(ObjectMapper json,
                            @Value("${graph.projection.endpoint:http://127.0.0.1:8182/}") URI endpoint) {
        this.json = json;
        this.endpoint = endpoint;
    }

    public <T> T execute(String script, Map<String, ?> bindings, Class<T> resultType) {
        try {
            var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(130))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/vnd.gremlin-v3.0+json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(
                            Map.of("gremlin", script, "bindings", bindings))))
                    .build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode body = json.readTree(response.body());
            JsonNode status = body.path("status");
            if (response.statusCode() != 200 || status.path("code").asInt() != 200) {
                throw new DataAccessResourceFailureException("JanusGraph request failed: "
                        + status.path("message").asString(body.path("message").asString("HTTP " + response.statusCode())));
            }
            JsonNode data = body.path("result").path("data");
            if (data.isObject()) data = data.path("@value");
            JsonNode result = data.path(0);
            if (!result.isString()) throw new DataAccessResourceFailureException("Missing JanusGraph result");
            return json.readValue(result.stringValue(), resultType);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new DataAccessResourceFailureException("Interrupted while querying JanusGraph", exception);
        } catch (IOException | JacksonException exception) {
            throw new DataAccessResourceFailureException("Cannot query JanusGraph", exception);
        }
    }
}
