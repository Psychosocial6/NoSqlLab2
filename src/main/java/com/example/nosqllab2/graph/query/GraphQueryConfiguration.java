package com.example.nosqllab2.graph.query;

import org.apache.tinkerpop.gremlin.driver.Cluster;
import org.apache.tinkerpop.gremlin.driver.remote.DriverRemoteConnection;
import org.apache.tinkerpop.gremlin.process.traversal.AnonymousTraversalSource;
import org.apache.tinkerpop.gremlin.process.traversal.dsl.graph.GraphTraversalSource;
import org.apache.tinkerpop.gremlin.util.ser.GraphBinaryMessageSerializerV1;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.URI;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "graph.projection.enabled", havingValue = "true")
public class GraphQueryConfiguration {
    @Bean(destroyMethod = "close")
    Cluster janusGraphCluster(
            @Value("${graph.projection.traversal-endpoint:ws://127.0.0.1:8182/gremlin}") URI endpoint) {
        if (!("ws".equals(endpoint.getScheme()) || "wss".equals(endpoint.getScheme())) || endpoint.getHost() == null) {
            throw new IllegalArgumentException("graph.projection.traversal-endpoint must be a ws:// or wss:// URI");
        }
        boolean ssl = "wss".equals(endpoint.getScheme());
        int port = endpoint.getPort() < 0 ? (ssl ? 443 : 80) : endpoint.getPort();
        String path = endpoint.getPath().isEmpty() ? "/gremlin" : endpoint.getPath();
        return Cluster.build(endpoint.getHost()).port(port).path(path).enableSsl(ssl)
                .serializer(new GraphBinaryMessageSerializerV1())
                .connectionSetupTimeoutMillis(5_000).maxWaitForConnection(5_000)
                .maxContentLength(4 * 1024 * 1024).create();
    }

    @Bean(destroyMethod = "close")
    GraphTraversalSource janusGraphTraversal(@Qualifier("janusGraphCluster") Cluster cluster,
            @Value("${graph.projection.traversal-source:g}") String traversalSource) {
        return AnonymousTraversalSource.traversal()
                .withRemote(DriverRemoteConnection.using(cluster, traversalSource))
                .with("evaluationTimeout", 120_000L);
    }
}
