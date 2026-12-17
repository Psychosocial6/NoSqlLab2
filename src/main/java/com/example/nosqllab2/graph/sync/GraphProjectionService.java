package com.example.nosqllab2.graph.sync;

import com.example.nosqllab2.graph.sync.GraphProjectionController.ReconciliationResult;
import com.example.nosqllab2.users.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.Resource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

@Service
@ConditionalOnProperty(name = "graph.projection.enabled", havingValue = "true")
class GraphProjectionService {
    private final UserRepository users;
    private final ProjectionReconciler graph;
    private final ObjectMapper json;
    private final Resource policyFile;

    GraphProjectionService(UserRepository users, ProjectionReconciler graph, ObjectMapper json,
                           @Value("${graph.projection.policy:classpath:graph/access-policy.json}") Resource policyFile) {
        this.users = users;
        this.graph = graph;
        this.json = json;
        this.policyFile = policyFile;
    }

    synchronized ReconciliationResult reconcile(boolean dryRun) {
        List<UserRepository.AccessUser> source = users.accessSnapshot();
        GraphProjection projection;
        try (InputStream input = policyFile.getInputStream()) {
            AccessPolicy policy = json.readValue(input, AccessPolicy.class);
            projection = GraphProjection.from(policy, source);
        } catch (IOException | JacksonException | IllegalArgumentException | NullPointerException exception) {
            throw new DataAccessResourceFailureException("Cannot build the graph access projection", exception);
        }
        try {
            return graph.reconcile(projection, dryRun);
        } catch (RuntimeException exception) {
            throw new DataAccessResourceFailureException("Cannot reconcile JanusGraph", exception);
        }
    }
}
