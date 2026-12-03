import org.apache.tinkerpop.gremlin.structure.Vertex
import org.janusgraph.core.Multiplicity
import org.janusgraph.core.schema.ConsistencyModifier
import org.janusgraph.core.schema.SchemaStatus

def management = graph.openManagement()
try {
    ['User', 'Role', 'Permission', 'Resource'].each { label ->
        if (management.getVertexLabel(label) == null) {
            management.makeVertexLabel(label).make()
        }
    }
    ['HAS_ROLE', 'INHERITS', 'GRANTS', 'APPLIES_TO'].each { label ->
        if (management.getEdgeLabel(label) == null) {
            management.makeEdgeLabel(label).multiplicity(Multiplicity.SIMPLE).make()
        }
    }
    ['externalId', 'projection', 'displayName', 'sourceId', 'action', 'path', 'origin'].each { key ->
        if (management.getPropertyKey(key) == null) {
            management.makePropertyKey(key).dataType(String.class)
                    .cardinality(org.janusgraph.core.Cardinality.SINGLE).make()
        }
    }

    def index = management.getGraphIndex('byExternalId')
    if (index == null) {
        def property = management.getPropertyKey('externalId')
        index = management.buildIndex('byExternalId', Vertex.class).addKey(property).unique().buildCompositeIndex()
        management.setConsistency(index, ConsistencyModifier.LOCK)
    }
    management.commit()
} finally {
    if (management.isOpen()) management.rollback()
}

def check = graph.openManagement()
try {
    def index = check.getGraphIndex('byExternalId')
    assert index.isCompositeIndex() && index.isUnique()
    assert index.getIndexStatus(check.getPropertyKey('externalId')) == SchemaStatus.ENABLED
} finally {
    check.rollback()
}
'schema-ready'
