package com.example.nosqllab2.graph.server;

import java.util.List;
import org.apache.tinkerpop.gremlin.server.Settings;
import org.apache.tinkerpop.gremlin.server.util.DefaultGraphManager;
import org.apache.tinkerpop.gremlin.structure.Vertex;
import org.janusgraph.core.Cardinality;
import org.janusgraph.core.JanusGraph;
import org.janusgraph.core.Multiplicity;
import org.janusgraph.core.schema.ConsistencyModifier;
import org.janusgraph.core.schema.JanusGraphIndex;
import org.janusgraph.core.schema.JanusGraphManagement;
import org.janusgraph.core.schema.SchemaStatus;

public final class AccessGraphManager extends DefaultGraphManager {
    public AccessGraphManager(Settings settings) {
        super(settings);
        JanusGraph graph = (JanusGraph) getGraph("graph");
        if (graph == null) {
            throw new IllegalStateException("JanusGraph could not open the access graph");
        }
        try {
            initializeSchema(graph);
            putTraversalSource("g", graph.traversal());
        } catch (RuntimeException exception) {
            graph.close();
            throw exception;
        }
    }

    private static void initializeSchema(JanusGraph graph) {
        JanusGraphManagement management = graph.openManagement();
        try {
            for (String label : List.of("User", "Role", "Permission", "Resource")) {
                if (management.getVertexLabel(label) == null) {
                    management.makeVertexLabel(label).make();
                }
            }
            for (String label : List.of("HAS_ROLE", "INHERITS", "GRANTS", "APPLIES_TO")) {
                if (management.getEdgeLabel(label) == null) {
                    management.makeEdgeLabel(label).multiplicity(Multiplicity.SIMPLE).make();
                }
            }
            for (String key : List.of("externalId", "projection", "displayName", "sourceId", "action", "path", "origin", "benchmarkState")) {
                if (management.getPropertyKey(key) == null) {
                    management.makePropertyKey(key).dataType(String.class).cardinality(Cardinality.SINGLE).make();
                }
            }
            if (management.getGraphIndex("byExternalId") == null) {
                JanusGraphIndex index = management.buildIndex("byExternalId", Vertex.class)
                        .addKey(management.getPropertyKey("externalId")).unique().buildCompositeIndex();
                management.setConsistency(index, ConsistencyModifier.LOCK);
            }
            management.commit();
        } finally {
            if (management.isOpen()) {
                management.rollback();
            }
        }

        JanusGraphManagement check = graph.openManagement();
        try {
            JanusGraphIndex index = check.getGraphIndex("byExternalId");
            if (!index.isCompositeIndex() || !index.isUnique()
                    || index.getIndexStatus(check.getPropertyKey("externalId")) != SchemaStatus.ENABLED) {
                throw new IllegalStateException("Expected an enabled unique composite index byExternalId");
            }
        } finally {
            check.rollback();
        }
    }
}
