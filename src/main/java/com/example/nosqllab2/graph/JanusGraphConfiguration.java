package com.example.nosqllab2.graph;

import org.janusgraph.core.JanusGraph;
import org.janusgraph.core.JanusGraphFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "graph.projection.enabled", havingValue = "true")
class JanusGraphConfiguration {
    @Bean(destroyMethod = "close")
    JanusGraph janusGraph(
            @Value("${graph.storage.hostnames:127.0.0.1}") String[] hosts,
            @Value("${graph.storage.port:9042}") int port,
            @Value("${graph.storage.local-datacenter:datacenter1}") String datacenter,
            @Value("${graph.storage.keyspace:access_graph}") String keyspace) {
        JanusGraph graph = JanusGraphFactory.build()
                .set("storage.backend", "cql")
                .set("storage.hostname", hosts)
                .set("storage.port", port)
                .set("storage.cql.local-datacenter", datacenter)
                .set("storage.cql.keyspace", keyspace)
                .set("storage.cql.replication-strategy-class", "NetworkTopologyStrategy")
                .set("storage.cql.replication-strategy-options", new String[]{datacenter, "3"})
                .set("storage.cql.read-consistency-level", "QUORUM")
                .set("storage.cql.write-consistency-level", "QUORUM")
                .set("schema.default", "none")
                .open();
        try {
            AccessGraphSchema.initialize(graph);
            return graph;
        } catch (RuntimeException exception) {
            try {
                graph.close();
            } catch (RuntimeException closeFailure) {
                exception.addSuppressed(closeFailure);
            }
            throw exception;
        }
    }
}
