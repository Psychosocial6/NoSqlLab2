package com.example.nosqllab2.graph.server;

import org.apache.tinkerpop.gremlin.process.traversal.Scope;
import org.apache.tinkerpop.gremlin.process.traversal.dsl.graph.GraphTraversalSource;
import org.apache.tinkerpop.gremlin.process.traversal.dsl.graph.__;
import org.apache.tinkerpop.gremlin.process.traversal.strategy.optimization.RepeatUnrollStrategy;
import org.apache.tinkerpop.gremlin.structure.Direction;
import org.apache.tinkerpop.gremlin.structure.Edge;
import org.apache.tinkerpop.gremlin.structure.T;
import org.apache.tinkerpop.gremlin.structure.Vertex;
import org.janusgraph.core.JanusGraph;
import org.janusgraph.core.JanusGraphTransaction;

import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

final class BenchmarkGraph {
    private final JanusGraph graph;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(true);

    BenchmarkGraph(JanusGraph graph) {
        this.graph = graph;
    }

    Map<String, Object> prepare(Integer count) {
        int vertices = vertices(count);
        return locked(lock.writeLock(), () -> {
            long started = System.nanoTime();
            JanusGraphTransaction tx = graph.newTransaction();
            try {
                GraphTraversalSource traversal = tx.traversal();
                if (traversal.V().has("externalId", vertexId(vertices, 0)).hasNext()) {
                    return statusUnlocked(vertices, true, 0);
                }
                if (traversal.V().has("projection", owner(vertices)).hasNext()) {
                    throw new IllegalStateException("Incomplete dataset; delete this benchmark dataset before recreating it");
                }
                Vertex previous = null;
                for (int index = 0; index < vertices; index++) {
                    Vertex vertex = tx.addVertex(T.label, "Role", "externalId", vertexId(vertices, index),
                            "projection", owner(vertices), "origin", "benchmark:chain-v1",
                            "displayName", "Benchmark role " + index);
                    if (index == 0) vertex.property("benchmarkState", "building");
                    if (previous != null) {
                        previous.addEdge("INHERITS", vertex, "externalId", "INHERITS:benchmark:" + vertices + ":" + (index - 1),
                                "projection", owner(vertices), "origin", "benchmark:chain-v1");
                    }
                    previous = vertex;
                }
                tx.commit();
            } finally {
                if (tx.isOpen()) tx.rollback();
            }
            JanusGraphTransaction ready = graph.newTransaction();
            try {
                ready.traversal().V().has("externalId", vertexId(vertices, 0)).has("projection", owner(vertices))
                        .property("benchmarkState", "ready").iterate();
                ready.commit();
            } finally {
                if (ready.isOpen()) ready.rollback();
            }
            return statusUnlocked(vertices, false, elapsed(started));
        });
    }

    Map<String, Object> status(Integer count) {
        int vertices = vertices(count);
        return locked(lock.readLock(), () -> statusUnlocked(vertices, true, 0));
    }

    private Map<String, Object> statusUnlocked(int vertices, boolean reused, double generationMs) {
        JanusGraphTransaction tx = graph.newTransaction();
        try {
            GraphTraversalSource traversal = tx.traversal();
            if (!traversal.V().has("externalId", vertexId(vertices, 0)).has("projection", owner(vertices))
                    .has("benchmarkState", "ready").hasNext()) {
                throw new NoSuchElementException("Ready benchmark dataset not found; prepare the dataset first");
            }
            long actualVertices = traversal.V().has("projection", owner(vertices)).count().next();
            long actualEdges = traversal.E().has("projection", owner(vertices)).count().next();
            if (actualVertices != vertices || actualEdges != vertices - 1) {
                throw new IllegalStateException("Benchmark dataset counts do not match its chain; delete and recreate it");
            }
            return Map.of("datasetId", "chain-" + vertices, "startExternalId", vertexId(vertices, 0),
                    "vertices", actualVertices, "edges", actualEdges, "reused", reused,
                    "generationMs", generationMs, "storageBackend", graph.configuration().getString("storage.backend"));
        } finally {
            if (tx.isOpen()) tx.rollback();
        }
    }

    Map<String, Object> traverse(Integer count, Integer requestedDepth) {
        int vertices = vertices(count);
        if (requestedDepth == null || requestedDepth < 1 || requestedDepth >= vertices || requestedDepth > 10_000) {
            throw new IllegalArgumentException("depth must be 1..min(vertices - 1, 10000)");
        }
        int depth = requestedDepth;
        return locked(lock.readLock(), () -> {
            String runId = UUID.randomUUID().toString();
            long started = System.nanoTime();
            long visitedVertices;
            long visitedEdges;
            JanusGraphTransaction tx = graph.newTransaction();
            try {
                GraphTraversalSource traversal = tx.traversal();
                Map<String, Object> counts = traversal
                        .withoutStrategies(RepeatUnrollStrategy.class)
                        .withSideEffect("visitedVertices", new HashSet<String>())
                        .withSideEffect("visitedEdges", new HashSet<String>())
                        .V().has("externalId", vertexId(vertices, 0)).has("projection", owner(vertices))
                        .has("benchmarkState", "ready")
                        .sideEffect(__.aggregate(Scope.local, "visitedVertices").by("externalId"))
                        .repeat(__.outE("INHERITS").has("projection", owner(vertices))
                                .where(__.inV().has("projection", owner(vertices)))
                                .sideEffect(__.aggregate(Scope.local, "visitedEdges").by("externalId"))
                                .inV().simplePath()
                                .sideEffect(__.aggregate(Scope.local, "visitedVertices").by("externalId")))
                        .times(depth).<Map<String, Object>>cap("visitedVertices", "visitedEdges").next();
                visitedVertices = ((Collection<?>) counts.get("visitedVertices")).size();
                visitedEdges = ((Collection<?>) counts.get("visitedEdges")).size();
            } finally {
                if (tx.isOpen()) tx.rollback();
            }
            double elapsedMs = elapsed(started);
            if (visitedVertices == 0) {
                throw new NoSuchElementException("Ready benchmark dataset not found; prepare the dataset first");
            }
            if (visitedVertices != depth + 1L || visitedEdges != depth) {
                throw new IllegalStateException("Traversal did not reach the requested chain depth; recreate the dataset");
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("runId", runId);
            result.put("datasetId", "chain-" + vertices);
            result.put("graphVertices", vertices);
            result.put("graphEdges", vertices - 1);
            result.put("depth", depth);
            result.put("visitedVertices", visitedVertices);
            result.put("visitedEdges", visitedEdges);
            result.put("elapsedMs", elapsedMs);
            result.put("storageBackend", graph.configuration().getString("storage.backend"));
            return result;
        });
    }

    Map<String, Object> clear(Integer count) {
        int vertices = vertices(count);
        return locked(lock.writeLock(), () -> {
            JanusGraphTransaction tx = graph.newTransaction();
            try {
                GraphTraversalSource traversal = tx.traversal();
                List<Vertex> owned = traversal.V().has("projection", owner(vertices)).toList();
                for (Vertex vertex : owned) {
                    Iterator<Edge> edges = vertex.edges(Direction.BOTH);
                    while (edges.hasNext()) {
                        Edge edge = edges.next();
                        if (!owner(vertices).equals(edge.property("projection").orElse(null))
                                || !owner(vertices).equals(edge.outVertex().property("projection").orElse(null))
                                || !owner(vertices).equals(edge.inVertex().property("projection").orElse(null))) {
                            throw new IllegalStateException("Dataset has a connection to unmanaged data");
                        }
                    }
                }
                long edges = traversal.E().has("projection", owner(vertices)).count().next();
                owned.forEach(Vertex::remove);
                tx.commit();
                return Map.of("datasetId", "chain-" + vertices, "removedVertices", owned.size(), "removedEdges", edges);
            } finally {
                if (tx.isOpen()) tx.rollback();
            }
        });
    }

    private static int vertices(Integer count) {
        if (count == null || count < 2 || count > 20_000) throw new IllegalArgumentException("vertices must be 2..20000");
        return count;
    }

    private static String owner(int vertices) { return "access-benchmark-v1:chain-" + vertices; }
    private static String vertexId(int vertices, int index) { return "Role:benchmark:chain-" + vertices + ":" + index; }
    private static double elapsed(long started) { return (System.nanoTime() - started) / 1_000_000.0; }

    private static <T> T locked(Lock lock, Supplier<T> operation) {
        if (!lock.tryLock()) throw new IllegalStateException("Benchmark dataset is busy; wait for its current operation");
        try { return operation.get(); } finally { lock.unlock(); }
    }

    static final class Request {
        public Integer vertices;
        public Integer depth;
    }
}
