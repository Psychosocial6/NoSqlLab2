package com.example.nosqllab2.graph.server;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.apache.tinkerpop.gremlin.structure.Direction;
import org.apache.tinkerpop.gremlin.structure.Edge;
import org.apache.tinkerpop.gremlin.structure.Element;
import org.apache.tinkerpop.gremlin.structure.T;
import org.apache.tinkerpop.gremlin.structure.Vertex;
import org.apache.tinkerpop.gremlin.process.traversal.dsl.graph.GraphTraversalSource;
import org.janusgraph.core.JanusGraph;
import org.janusgraph.core.JanusGraphTransaction;

final class ProjectionReconciler {
    private static final String EXTERNAL_ID = "externalId";
    private static final String PROJECTION = "projection";
    private static final String OWNER = "access-control-v1";
    private static final Set<String> RESERVED_PROPERTIES = Set.of(EXTERNAL_ID, PROJECTION);
    private final JanusGraph graph;

    ProjectionReconciler(JanusGraph graph) {
        this.graph = graph;
    }

    synchronized Map<String, Object> reconcile(Request request) {
        if (request.dryRun == null) {
            throw new IllegalArgumentException("dryRun is required");
        }
        Map<String, Entry> desiredVertices = index(request.vertices, "vertices");
        Map<String, EdgeEntry> desiredEdges = index(request.edges, "edges");
        for (EdgeEntry edge : desiredEdges.values()) {
            if (edge.from == null || edge.to == null
                    || !desiredVertices.containsKey(edge.from) || !desiredVertices.containsKey(edge.to)) {
                throw new IllegalArgumentException("Unknown endpoint for edge " + edge.externalId);
            }
        }

        JanusGraphTransaction tx = graph.newTransaction();
        try {
            GraphTraversalSource traversal = tx.traversal();
            Map<String, Vertex> currentVertices = new LinkedHashMap<>();
            Map<String, Vertex> vertexRemovals = new LinkedHashMap<>();
            for (Vertex vertex : traversal.V().has(PROJECTION, OWNER).toList()) {
                String id = externalId(vertex);
                Entry desired = desiredVertices.get(id);
                if (desired != null && vertex.label().equals(desired.label)) {
                    currentVertices.put(id, vertex);
                } else {
                    checkUnmanagedEdges(vertex);
                    vertexRemovals.put(id, vertex);
                }
            }

            Map<String, Edge> currentEdges = new LinkedHashMap<>();
            List<Edge> edgeRemovals = new ArrayList<>();
            for (Edge edge : traversal.E().has(PROJECTION, OWNER).toList()) {
                String id = externalId(edge);
                EdgeEntry desired = desiredEdges.get(id);
                String from = externalId(edge.outVertex());
                String to = externalId(edge.inVertex());
                if (desired != null && !currentEdges.containsKey(id) && edge.label().equals(desired.label)
                        && desired.from.equals(from) && desired.to.equals(to)
                        && !vertexRemovals.containsKey(from) && !vertexRemovals.containsKey(to)) {
                    currentEdges.put(id, edge);
                } else {
                    edgeRemovals.add(edge);
                }
            }

            Changes<Entry> vertexChanges = new Changes<>(desiredVertices, currentVertices);
            Changes<EdgeEntry> edgeChanges = new Changes<>(desiredEdges, currentEdges);
            if (!request.dryRun) {
                edgeRemovals.forEach(Edge::remove);
                vertexRemovals.values().forEach(Vertex::remove);
                vertexChanges.additions.forEach((id, entry) -> {
                    Vertex vertex = tx.addVertex(T.label, entry.label, EXTERNAL_ID, id, PROJECTION, OWNER);
                    replaceProperties(vertex, entry.properties);
                    currentVertices.put(id, vertex);
                });
                vertexChanges.updateProperties(currentVertices);
                edgeChanges.additions.forEach((id, entry) -> {
                    Edge edge = currentVertices.get(entry.from).addEdge(entry.label, currentVertices.get(entry.to),
                            EXTERNAL_ID, id, PROJECTION, OWNER);
                    replaceProperties(edge, entry.properties);
                });
                edgeChanges.updateProperties(currentEdges);
                tx.commit();
            }
            return Map.of("dryRun", request.dryRun, "vertices", vertexChanges.report(vertexRemovals.size()),
                    "edges", edgeChanges.report(edgeRemovals.size()));
        } finally {
            if (tx.isOpen()) {
                tx.rollback();
            }
        }
    }

    private static String externalId(Element element) {
        return element.<String>property(EXTERNAL_ID).orElse(null);
    }

    private static void checkUnmanagedEdges(Vertex vertex) {
        Iterator<Edge> edges = vertex.edges(Direction.BOTH);
        while (edges.hasNext()) {
            if (!OWNER.equals(edges.next().property(PROJECTION).orElse(null))) {
                throw new IllegalStateException("A stale projection vertex has an unmanaged edge");
            }
        }
    }

    private static <E extends Entry> Map<String, E> index(List<E> entries, String name) {
        if (entries == null) {
            throw new IllegalArgumentException(name + " is required");
        }
        Map<String, E> indexed = new LinkedHashMap<>();
        for (E entry : entries) {
            if (entry == null || entry.externalId == null || entry.externalId.isBlank()
                    || entry.label == null || entry.label.isBlank() || entry.properties == null
                    || entry.properties.keySet().stream().anyMatch(RESERVED_PROPERTIES::contains)
                    || entry.properties.values().stream().anyMatch(Objects::isNull)) {
                throw new IllegalArgumentException("Invalid entry in " + name);
            }
            if (indexed.putIfAbsent(entry.externalId, entry) != null) {
                throw new IllegalArgumentException("Duplicate externalId in " + name + ": " + entry.externalId);
            }
        }
        return indexed;
    }

    private static Map<String, Object> propertiesOf(Element element) {
        Map<String, Object> properties = new LinkedHashMap<>();
        element.properties().forEachRemaining(property -> {
            if (!RESERVED_PROPERTIES.contains(property.key())) {
                properties.put(property.key(), property.value());
            }
        });
        return properties;
    }

    private static void replaceProperties(Element element, Map<String, String> properties) {
        propertiesOf(element).keySet().forEach(key -> {
            if (!properties.containsKey(key)) {
                element.property(key).remove();
            }
        });
        properties.forEach(element::property);
    }

    private static final class Changes<E extends Entry> {
        private final Map<String, E> additions = new LinkedHashMap<>();
        private final Map<String, E> updates = new LinkedHashMap<>();
        private final int desiredCount;

        private Changes(Map<String, E> desired, Map<String, ? extends Element> current) {
            desiredCount = desired.size();
            desired.forEach((id, entry) -> {
                Element element = current.get(id);
                if (element == null) {
                    additions.put(id, entry);
                } else if (!propertiesOf(element).equals(entry.properties)) {
                    updates.put(id, entry);
                }
            });
        }

        private void updateProperties(Map<String, ? extends Element> current) {
            updates.forEach((id, entry) -> replaceProperties(current.get(id), entry.properties));
        }

        private Map<String, Integer> report(int removed) {
            return Map.of("added", additions.size(), "updated", updates.size(), "removed", removed,
                    "unchanged", desiredCount - additions.size() - updates.size());
        }
    }

    static final class Request {
        public Boolean dryRun;
        public List<Entry> vertices;
        public List<EdgeEntry> edges;
    }

    static class Entry {
        public String externalId;
        public String label;
        public Map<String, String> properties;
    }

    static final class EdgeEntry extends Entry {
        public String from;
        public String to;
    }
}
