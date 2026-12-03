import groovy.json.JsonOutput
import org.apache.tinkerpop.gremlin.structure.Direction
import org.apache.tinkerpop.gremlin.structure.T

String projectionOwner = owner
boolean preview = dryRun
def desiredVertices = vertices.collectEntries { [(it.externalId): it] }
def desiredEdges = edges.collectEntries { [(it.externalId): it] }
def tx = graph.newTransaction()

try {
    def traversal = tx.traversal()
    def currentVertices = traversal.V().has('projection', projectionOwner).toList().collectEntries {
        [(it.property('externalId').orElse(null)): it]
    }

    def vertexRemovals = currentVertices.findAll { key, vertex ->
        def expected = desiredVertices[key]
        expected == null || vertex.label() != expected.label
    }
    vertexRemovals.values().each { vertex ->
        if (vertex.edges(Direction.BOTH).any { it.property('projection').orElse(null) != projectionOwner }) {
            throw new IllegalStateException('A stale projection vertex has an unmanaged edge')
        }
    }

    def currentEdges = [:]
    def edgeRemovals = []
    traversal.E().has('projection', projectionOwner).toList().each { edge ->
        def key = edge.property('externalId').orElse(null)
        def expected = desiredEdges[key]
        def from = edge.outVertex().property('externalId').orElse(null)
        def to = edge.inVertex().property('externalId').orElse(null)
        if (expected == null || currentEdges.containsKey(key) || edge.label() != expected.label ||
                from != expected.from || to != expected.to ||
                vertexRemovals.containsKey(from) || vertexRemovals.containsKey(to)) {
            edgeRemovals.add(edge)
        } else {
            currentEdges[key] = edge
        }
    }

    def propertiesOf = { element ->
        element.properties().findAll { !(it.key() in ['externalId', 'projection']) }
                .collectEntries { [(it.key()): it.value()] }
    }
    def vertexAdditions = desiredVertices.findAll { key, entry ->
        !currentVertices.containsKey(key) || vertexRemovals.containsKey(key)
    }
    def vertexUpdates = desiredVertices.findAll { key, entry ->
        !vertexAdditions.containsKey(key) && propertiesOf(currentVertices[key]) != entry.properties
    }
    def edgeAdditions = desiredEdges.findAll { key, entry -> !currentEdges.containsKey(key) }
    def edgeUpdates = desiredEdges.findAll { key, entry ->
        !edgeAdditions.containsKey(key) && propertiesOf(currentEdges[key]) != entry.properties
    }

    def report = [
        dryRun: preview,
        vertices: [
            added: vertexAdditions.size(), updated: vertexUpdates.size(), removed: vertexRemovals.size(),
            unchanged: desiredVertices.size() - vertexAdditions.size() - vertexUpdates.size()
        ],
        edges: [
            added: edgeAdditions.size(), updated: edgeUpdates.size(), removed: edgeRemovals.size(),
            unchanged: desiredEdges.size() - edgeAdditions.size() - edgeUpdates.size()
        ]
    ]

    if (!preview) {
        def replaceProperties = { element, properties ->
            element.properties().findAll { !(it.key() in ['externalId', 'projection']) && !properties.containsKey(it.key()) }
                    .each { it.remove() }
            properties.each { key, value -> element.property(key, value) }
        }

        edgeRemovals.each { it.remove() }
        vertexRemovals.values().each { it.remove() }
        vertexAdditions.each { key, entry ->
            def vertex = tx.addVertex(T.label, entry.label, 'externalId', key, 'projection', projectionOwner)
            replaceProperties(vertex, entry.properties)
            currentVertices[key] = vertex
        }
        vertexUpdates.each { key, entry -> replaceProperties(currentVertices[key], entry.properties) }
        edgeAdditions.each { key, entry ->
            def edge = currentVertices[entry.from].addEdge(entry.label, currentVertices[entry.to],
                    'externalId', key, 'projection', projectionOwner)
            replaceProperties(edge, entry.properties)
        }
        edgeUpdates.each { key, entry -> replaceProperties(currentEdges[key], entry.properties) }
        tx.commit()
    }
    JsonOutput.toJson(report)
} finally {
    if (tx.isOpen()) tx.rollback()
}
