package com.example.nosqllab2.graph.query;

import com.example.nosqllab2.exceptions.ApplicationException;
import com.example.nosqllab2.graph.query.GraphQueryController.Component;
import com.example.nosqllab2.graph.query.GraphQueryController.Components;
import com.example.nosqllab2.graph.query.GraphQueryController.Direction;
import com.example.nosqllab2.graph.query.GraphQueryController.Neighbor;
import com.example.nosqllab2.graph.query.GraphQueryController.Neighbors;
import com.example.nosqllab2.graph.query.GraphQueryController.Permission;
import com.example.nosqllab2.graph.query.GraphQueryController.Permissions;
import com.example.nosqllab2.graph.sync.GraphProjection;
import org.apache.tinkerpop.gremlin.process.computer.traversal.step.map.ConnectedComponent;
import org.apache.tinkerpop.gremlin.process.traversal.Scope;
import org.apache.tinkerpop.gremlin.process.traversal.dsl.graph.GraphTraversal;
import org.apache.tinkerpop.gremlin.process.traversal.dsl.graph.GraphTraversalSource;
import org.apache.tinkerpop.gremlin.process.traversal.dsl.graph.__;
import org.apache.tinkerpop.gremlin.structure.Edge;
import org.apache.tinkerpop.gremlin.structure.T;
import org.apache.tinkerpop.gremlin.structure.Vertex;
import org.apache.tinkerpop.gremlin.tinkergraph.process.computer.TinkerGraphComputer;
import org.apache.tinkerpop.gremlin.tinkergraph.structure.TinkerGraph;
import org.janusgraph.core.JanusGraph;
import org.janusgraph.core.JanusGraphTransaction;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

@Service
@ConditionalOnProperty(name = "graph.projection.enabled", havingValue = "true")
public class GraphQueryService {
    private static final String OWNER = GraphProjection.OWNER;
    private final JanusGraph graph;

    public GraphQueryService(JanusGraph graph) {
        this.graph = graph;
    }

    Neighbors neighbors(String externalId, int depth, Direction direction, boolean profile) {
        requireText(externalId, "externalId");
        if (depth < 1 || depth > 2 || direction == null) {
            throw new ApplicationException(HttpStatus.BAD_REQUEST, "Depth must be 1 or 2 and direction must be OUT, IN or BOTH");
        }
        return read(traversal -> {
            long started = System.nanoTime();
            requireVertex(traversal, externalId, null);
            List<Map<String, Object>> rows = walk(traversal, externalId, depth, direction).project("externalId", "label", "pathSize")
                    .by("externalId").by(T.label).by(__.path().count(Scope.local)).toList();
            Map<String, Neighbor> shortest = new HashMap<>();
            for (Map<String, Object> row : rows) {
                String id = text(row, "externalId");
                int distance = (((Number) row.get("pathSize")).intValue() - 1) / 2;
                Neighbor neighbor = new Neighbor(id, text(row, "label"), distance);
                shortest.merge(id, neighbor, (a, b) -> a.depth() <= b.depth() ? a : b);
            }
            List<Neighbor> neighbors = shortest.values().stream()
                    .sorted(Comparator.comparingInt(Neighbor::depth).thenComparing(Neighbor::externalId)).toList();
            String metrics = profile ? walk(traversal, externalId, depth, direction).profile().next().toString() : null;
            return new Neighbors(externalId, depth, direction, neighbors, elapsed(started), metrics);
        });
    }

    Permissions permissions(String userId) {
        requireText(userId, "userId");
        return read(traversal -> {
            long started = System.nanoTime();
            String externalId = "User:" + userId;
            requireVertex(traversal, externalId, "User");
            List<Map<String, Object>> rows = traversal.V().has("externalId", externalId).hasLabel("User").has("projection", OWNER)
                    .outE("HAS_ROLE").has("projection", OWNER).inV().hasLabel("Role").has("projection", OWNER)
                    .emit().repeat(__.outE("INHERITS").has("projection", OWNER).inV()
                            .hasLabel("Role").has("projection", OWNER).simplePath())
                    .outE("GRANTS").has("projection", OWNER).inV().hasLabel("Permission").has("projection", OWNER).dedup().as("p")
                    .outE("APPLIES_TO").has("projection", OWNER).inV().hasLabel("Resource").has("projection", OWNER).as("r")
                    .project("externalId", "action", "resourceId", "path")
                    .by(__.select("p").values("externalId")).by(__.select("p").values("action"))
                    .by(__.select("r").values("externalId")).by(__.select("r").values("path")).toList();
            List<Permission> permissions = rows.stream().map(row -> new Permission(text(row, "externalId"), text(row, "action"),
                            text(row, "resourceId"), text(row, "path")))
                    .sorted(Comparator.comparing(Permission::externalId)).toList();
            return new Permissions(userId, permissions, elapsed(started));
        });
    }

    Components components() {
        long started = System.nanoTime();
        Map<String, Object> input = read(traversal -> traversal.V().has("projection", OWNER).fold().project("vertices", "edges")
                .by(__.unfold().project("externalId", "label").by("externalId").by(T.label).fold())
                .by(__.unfold().outE().has("projection", OWNER)
                        .where(__.inV().has("projection", OWNER))
                        .project("externalId", "label", "from", "to").by("externalId").by(T.label)
                        .by(__.outV().values("externalId")).by(__.inV().values("externalId")).fold()).next());
        return computeComponents(input, started);
    }

    private Components computeComponents(Map<String, Object> input, long started) {
        try (TinkerGraph snapshot = TinkerGraph.open()) {
            Map<String, Vertex> vertices = new HashMap<>();
            for (Object value : (List<?>) input.get("vertices")) {
                Map<?, ?> row = (Map<?, ?>) value;
                String id = text(row, "externalId");
                vertices.put(id, snapshot.addVertex(T.id, id, T.label, text(row, "label"), "externalId", id));
            }
            long edgeCount = 0;
            for (Object value : (List<?>) input.get("edges")) {
                Map<?, ?> row = (Map<?, ?>) value;
                vertices.get(text(row, "from")).addEdge(text(row, "label"), vertices.get(text(row, "to")),
                        T.id, text(row, "externalId"));
                edgeCount++;
            }
            long loaded = System.nanoTime();
            List<Map<String, Object>> rows;
            try (GraphTraversalSource computer = snapshot.traversal().withComputer(TinkerGraphComputer.class)) {
                rows = computer.V().connectedComponent().with(ConnectedComponent.propertyName, "component")
                        .project("externalId", "component").by("externalId").by("component").toList();
            }
            long computed = System.nanoTime();
            Map<Object, List<String>> groups = new HashMap<>();
            for (Map<String, Object> row : rows) {
                groups.computeIfAbsent(row.get("component"), ignored -> new ArrayList<>()).add(text(row, "externalId"));
            }
            List<Component> components = groups.values().stream().map(members -> {
                List<String> sorted = members.stream().sorted().toList();
                return new Component(sorted.getFirst(), sorted);
            }).sorted(Comparator.comparing(Component::componentId)).toList();
            return new Components("connectedComponent", "TinkerGraphComputer", "weak", vertices.size(), edgeCount,
                    components, (loaded - started) / 1_000_000.0, (computed - loaded) / 1_000_000.0, elapsed(started));
        } catch (Exception exception) {
            throw new DataAccessResourceFailureException("Cannot compute graph components", exception);
        }
    }

    private static GraphTraversal<Vertex, Vertex> walk(GraphTraversalSource traversal, String externalId,
                                                       int depth, Direction direction) {
        GraphTraversal<Vertex, Edge> next = switch (direction) {
            case OUT -> __.outE();
            case IN -> __.inE();
            case BOTH -> __.bothE();
        };
        return traversal.V().has("externalId", externalId).has("projection", OWNER)
                .repeat(next.has("projection", OWNER).otherV().has("projection", OWNER).simplePath()).emit().times(depth);
    }

    private static void requireVertex(GraphTraversalSource traversal, String externalId, String label) {
        GraphTraversal<Vertex, Vertex> start = traversal.V().has("externalId", externalId).has("projection", OWNER);
        if (label != null) start = start.hasLabel(label);
        if (start.limit(1).count().next() == 0) {
            throw new ApplicationException(HttpStatus.NOT_FOUND, "Projection vertex not found: " + externalId);
        }
    }

    private <T> T read(Function<GraphTraversalSource, T> operation) {
        try {
            JanusGraphTransaction tx = graph.buildTransaction().readOnly().start();
            try {
                return operation.apply(tx.traversal());
            } finally {
                if (tx.isOpen()) {
                    tx.rollback();
                }
            }
        } catch (ApplicationException | DataAccessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new DataAccessResourceFailureException("Cannot query JanusGraph", exception);
        }
    }

    private static String text(Map<?, ?> row, String key) { return (String) row.get(key); }
    private static double elapsed(long started) { return (System.nanoTime() - started) / 1_000_000.0; }
    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new ApplicationException(HttpStatus.BAD_REQUEST, name + " must not be blank");
    }
}
