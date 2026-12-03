package com.example.nosqllab2.graph.server;

import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import org.apache.tinkerpop.gremlin.server.AbstractChannelizer;
import org.apache.tinkerpop.gremlin.server.handler.HttpGremlinEndpointHandler;
import org.apache.tinkerpop.gremlin.server.handler.WsAndHttpChannelizerHandler;
import org.apache.tinkerpop.gremlin.server.util.ServerGremlinExecutor;
import org.apache.tinkerpop.shaded.jackson.core.JsonProcessingException;
import org.apache.tinkerpop.shaded.jackson.databind.ObjectMapper;
import org.janusgraph.core.JanusGraph;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

public final class AccessGraphChannelizer extends AbstractChannelizer {
    private final WsAndHttpChannelizerHandler protocolHandler = new WsAndHttpChannelizerHandler();

    @Override
    public void init(ServerGremlinExecutor server) {
        super.init(server);
        protocolHandler.init(server, new AccessGraphHttpHandler(server));
    }

    @Override
    public void configure(ChannelPipeline pipeline) {
        protocolHandler.configure(pipeline);
        pipeline.addAfter(PIPELINE_HTTP_REQUEST_DECODER, "graph-http-and-websocket", protocolHandler);
    }

    @Override
    public boolean supportsIdleMonitor() {
        return true;
    }

    @Override
    public Object createIdleDetectionMessage() {
        return protocolHandler.getWsChannelizer().createIdleDetectionMessage();
    }

    @ChannelHandler.Sharable
    private final class AccessGraphHttpHandler extends HttpGremlinEndpointHandler {
        private final Logger log = LoggerFactory.getLogger(AccessGraphHttpHandler.class);
        private final ObjectMapper json = new ObjectMapper();
        private final ExecutorService executor;
        private final ProjectionReconciler reconciliation;
        private final BenchmarkGraph benchmark;
        private final Set<String> benchmarkPaths = Set.of("/benchmark/dataset", "/benchmark/status", "/benchmark/traverse", "/benchmark/clear");

        private AccessGraphHttpHandler(ServerGremlinExecutor server) {
            super(serializers, gremlinExecutor, graphManager, settings);
            executor = server.getGremlinExecutorService();
            reconciliation = new ProjectionReconciler((JanusGraph) graphManager.getGraph("graph"));
            benchmark = new BenchmarkGraph((JanusGraph) graphManager.getGraph("graph"));
        }

        @Override
        public void channelRead(ChannelHandlerContext context, Object message) {
            if (!(message instanceof FullHttpRequest)) {
                super.channelRead(context, message);
                return;
            }
            FullHttpRequest request = (FullHttpRequest) message;
            String path = request.uri();
            if (!path.equals("/health") && !path.equals("/reconcile") && !benchmarkPaths.contains(path)) {
                super.channelRead(context, message);
                return;
            }

            try {
                if (path.equals("/health") && request.method().equals(HttpMethod.GET)) {
                    reply(context, HttpResponseStatus.OK, Map.of("status", "ready"));
                } else if (path.equals("/reconcile") && request.method().equals(HttpMethod.POST)) {
                    byte[] body = new byte[request.content().readableBytes()];
                    request.content().getBytes(request.content().readerIndex(), body);
                    executor.execute(() -> reconcile(context, body));
                } else if (benchmarkPaths.contains(path) && request.method().equals(HttpMethod.POST)) {
                    byte[] body = new byte[request.content().readableBytes()];
                    request.content().getBytes(request.content().readerIndex(), body);
                    executor.execute(() -> benchmark(context, path, body));
                } else {
                    reply(context, HttpResponseStatus.METHOD_NOT_ALLOWED, Map.of("message", "Method not allowed"));
                }
            } catch (RejectedExecutionException exception) {
                reply(context, HttpResponseStatus.SERVICE_UNAVAILABLE, Map.of("message", "Gremlin Server is busy"));
            } finally {
                request.release();
            }
        }

        private void benchmark(ChannelHandlerContext context, String path, byte[] body) {
            try {
                BenchmarkGraph.Request request = json.readValue(body, BenchmarkGraph.Request.class);
                if (request == null) throw new IllegalArgumentException("Expected a JSON request object");
                Map<String, Object> result;
                switch (path) {
                    case "/benchmark/dataset": result = benchmark.prepare(request.vertices); break;
                    case "/benchmark/status": result = benchmark.status(request.vertices); break;
                    case "/benchmark/traverse": result = benchmark.traverse(request.vertices, request.depth); break;
                    case "/benchmark/clear": result = benchmark.clear(request.vertices); break;
                    default: throw new IllegalArgumentException("Unknown benchmark operation");
                }
                reply(context, HttpResponseStatus.OK, result);
            } catch (IllegalArgumentException | IOException exception) {
                reply(context, HttpResponseStatus.BAD_REQUEST, Map.of("message", String.valueOf(exception.getMessage())));
            } catch (NoSuchElementException exception) {
                reply(context, HttpResponseStatus.NOT_FOUND, Map.of("message", exception.getMessage()));
            } catch (IllegalStateException exception) {
                reply(context, HttpResponseStatus.CONFLICT, Map.of("message", exception.getMessage()));
            } catch (RuntimeException | StackOverflowError exception) {
                log.error("Graph benchmark operation failed", exception);
                reply(context, HttpResponseStatus.INTERNAL_SERVER_ERROR, Map.of("message", "Graph benchmark operation failed"));
            }
        }

        private void reconcile(ChannelHandlerContext context, byte[] body) {
            try {
                ProjectionReconciler.Request request = json.readValue(body, ProjectionReconciler.Request.class);
                if (request == null) {
                    throw new IllegalArgumentException("Expected a JSON request object");
                }
                reply(context, HttpResponseStatus.OK, reconciliation.reconcile(request));
            } catch (IllegalArgumentException | IOException exception) {
                reply(context, HttpResponseStatus.BAD_REQUEST, Map.of("message", String.valueOf(exception.getMessage())));
            } catch (RuntimeException exception) {
                log.error("Access graph reconciliation failed", exception);
                reply(context, HttpResponseStatus.INTERNAL_SERVER_ERROR, Map.of("message", "Access graph reconciliation failed"));
            }
        }

        private void reply(ChannelHandlerContext context, HttpResponseStatus status, Map<String, ?> body) {
            byte[] content;
            try {
                content = json.writeValueAsBytes(body);
            } catch (JsonProcessingException exception) {
                log.error("Cannot serialize graph endpoint response", exception);
                context.close();
                return;
            }
            DefaultFullHttpResponse response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status, Unpooled.wrappedBuffer(content));
            response.headers().set(HttpHeaderNames.CONTENT_TYPE, "application/json");
            HttpUtil.setContentLength(response, content.length);
            HttpUtil.setKeepAlive(response, false);
            context.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
        }
    }
}
