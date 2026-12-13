package bg.tu.unicloud.observability;

import com.nimbusds.jose.util.Resource;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * UC-106: "заглавка traceparent към Екип 1" - the JWKS fetch must carry whatever trace headers
 * are currently active, since Nimbus's own retriever only supports a static header map.
 */
class TracingResourceRetrieverTest {

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void forwardsCurrentTraceHeadersToTheJwksEndpoint() throws Exception {
        AtomicReference<String> receivedTraceparent = new AtomicReference<>();
        server = startServer((exchange -> {
            receivedTraceparent.set(exchange.getRequestHeaders().getFirst("traceparent"));
            byte[] body = "{\"keys\":[]}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        }));

        TraceHeaderPropagator propagator = mock(TraceHeaderPropagator.class);
        when(propagator.currentTraceHeaders())
                .thenReturn(Map.of("traceparent", "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01"));

        TracingResourceRetriever retriever = new TracingResourceRetriever(propagator, 2_000, 2_000);
        Resource resource = retriever.retrieveResource(serverUrl());

        assertThat(receivedTraceparent.get()).isEqualTo("00-0123456789abcdef0123456789abcdef-0123456789abcdef-01");
        assertThat(resource.getContent()).isEqualTo("{\"keys\":[]}");
        assertThat(resource.getContentType()).isEqualTo("application/json");
    }

    @Test
    void throwsOnNonSuccessStatus() throws Exception {
        server = startServer(exchange -> {
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        TraceHeaderPropagator propagator = mock(TraceHeaderPropagator.class);
        when(propagator.currentTraceHeaders()).thenReturn(Map.of());

        TracingResourceRetriever retriever = new TracingResourceRetriever(propagator, 2_000, 2_000);

        assertThatThrownBy(() -> retriever.retrieveResource(serverUrl())).isInstanceOf(IOException.class);
    }

    private interface Handler {
        void handle(com.sun.net.httpserver.HttpExchange exchange) throws IOException;
    }

    private HttpServer startServer(Handler handler) throws IOException {
        HttpServer httpServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        httpServer.createContext("/jwks", exchange -> {
            try {
                handler.handle(exchange);
            } catch (IOException e) {
                exchange.sendResponseHeaders(500, -1);
                exchange.close();
            }
        });
        httpServer.start();
        return httpServer;
    }

    private URL serverUrl() throws IOException {
        return new URL("http://localhost:" + server.getAddress().getPort() + "/jwks");
    }
}
