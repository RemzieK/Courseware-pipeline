package bg.tu.unicloud.integration;

import bg.tu.unicloud.model.IntegrationEvent;
import bg.tu.unicloud.model.IntegrationEventStatus;
import bg.tu.unicloud.model.IntegrationEventType;
import bg.tu.unicloud.observability.PartnerMetrics;
import bg.tu.unicloud.observability.TraceHeaderPropagator;
import bg.tu.unicloud.repository.IntegrationEventRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.bulkhead.ThreadPoolBulkheadConfig;
import io.github.resilience4j.bulkhead.ThreadPoolBulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * UC-104 (docs/ADR-002-resilience.md section 3): the Team4 dispatcher's outbound calls run
 * through a dedicated bulkhead (bounded thread pool) and a circuit breaker, so a slow or down
 * Team 4 never holds up more than its own small pool and gets failed fast once it's clearly
 * unhealthy. Exercised here in isolation - with low thresholds and a real local HTTP server -
 * so the assertions are deterministic; CoursewareApiIntegrationTest covers the outbox/retry
 * correctness (UC-75) against the production-sized thresholds, kept inert there on purpose
 * (see src/test/resources/application.properties).
 */
class Team4WebhookDispatcherResilienceTest {

    private static final String SIGNING_SECRET = "test-signing-secret-not-for-production";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void bulkheadLimitsConcurrentOutboundCalls() throws Exception {
        AtomicInteger inFlight = new AtomicInteger(0);
        AtomicInteger maxObserved = new AtomicInteger(0);
        server = startServer(exchange -> {
            int current = inFlight.incrementAndGet();
            maxObserved.updateAndGet(max -> Math.max(max, current));
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            inFlight.decrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });

        IntegrationEventRepository repository = mock(IntegrationEventRepository.class);
        List<IntegrationEvent> events = List.of(
                fixtureEvent(), fixtureEvent(), fixtureEvent(), fixtureEvent(), fixtureEvent(), fixtureEvent());
        when(repository.findDispatchableEvents(any(), any())).thenReturn(new PageImpl<>(events));

        ThreadPoolBulkheadRegistry bulkheadRegistry = ThreadPoolBulkheadRegistry.of(
                ThreadPoolBulkheadConfig.custom()
                        .maxThreadPoolSize(2)
                        .coreThreadPoolSize(2)
                        .queueCapacity(10)
                        .build());
        CircuitBreakerRegistry circuitBreakerRegistry = CircuitBreakerRegistry.of(
                CircuitBreakerConfig.custom()
                        .slidingWindowSize(1000)
                        .minimumNumberOfCalls(1000)
                        .build());

        Team4WebhookDispatcher dispatcher = new Team4WebhookDispatcher(
                repository, OBJECT_MAPPER, serverUrl(), SIGNING_SECRET, bulkheadRegistry, circuitBreakerRegistry,
                noopTracePropagator(), new PartnerMetrics(new SimpleMeterRegistry()));

        int delivered = dispatcher.dispatchPendingEvents();

        assertThat(delivered).isEqualTo(6);
        assertThat(maxObserved.get())
                .as("at most the bulkhead's own thread-pool size should ever be in flight to Team4")
                .isLessThanOrEqualTo(2);
    }

    @Test
    void circuitBreakerOpensAfterRepeatedFailuresAndDefersWithoutCallingTeam4() throws Exception {
        AtomicInteger requestCount = new AtomicInteger(0);
        server = startServer(exchange -> {
            requestCount.incrementAndGet();
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });

        IntegrationEventRepository repository = mock(IntegrationEventRepository.class);
        List<IntegrationEvent> events = List.of(
                fixtureEvent(), fixtureEvent(), fixtureEvent(), fixtureEvent(),
                fixtureEvent(), fixtureEvent(), fixtureEvent(), fixtureEvent());
        // One event per dispatch cycle, so each cycle's outcome is fully recorded by the
        // circuit breaker (dispatchPendingEvents blocks until its events complete) before the
        // next cycle starts - deterministic, no races with the bulkhead's own concurrency.
        when(repository.findDispatchableEvents(any(), any())).thenAnswer(invocation -> {
            int index = requestCountIndex.getAndIncrement();
            return index < events.size() ? new PageImpl<>(List.of(events.get(index))) : new PageImpl<>(List.of());
        });

        ThreadPoolBulkheadRegistry bulkheadRegistry = ThreadPoolBulkheadRegistry.ofDefaults();
        CircuitBreakerRegistry circuitBreakerRegistry = CircuitBreakerRegistry.of(
                CircuitBreakerConfig.custom()
                        .slidingWindowSize(4)
                        .minimumNumberOfCalls(4)
                        .failureRateThreshold(50)
                        .waitDurationInOpenState(Duration.ofMinutes(1))
                        .build());

        Team4WebhookDispatcher dispatcher = new Team4WebhookDispatcher(
                repository, OBJECT_MAPPER, serverUrl(), SIGNING_SECRET, bulkheadRegistry, circuitBreakerRegistry,
                noopTracePropagator(), new PartnerMetrics(new SimpleMeterRegistry()));

        for (int i = 0; i < events.size(); i++) {
            assertThat(dispatcher.dispatchPendingEvents()).isZero();
        }

        // After the first 4 calls (all 503s) the breaker trips open; the remaining 4 events are
        // deferred without a single extra request ever reaching Team4.
        assertThat(requestCount.get()).isEqualTo(4);

        for (IntegrationEvent event : events) {
            assertThat(event.getStatus()).isEqualTo(IntegrationEventStatus.PENDING);
            assertThat(event.getRetryCount()).isEqualTo(1);
            assertThat(event.getNextRetryAt()).isAfter(Instant.now());
            assertThat(event.getLastError()).isNotBlank();
        }
        // The last 4 events were failed by the open breaker itself, not by a real HTTP 503.
        assertThat(events.get(7).getLastError()).containsIgnoringCase("circuitbreaker");

        verify(repository, atLeast(8)).save(any());
    }

    private final AtomicInteger requestCountIndex = new AtomicInteger(0);

    private static TraceHeaderPropagator noopTracePropagator() {
        TraceHeaderPropagator propagator = mock(TraceHeaderPropagator.class);
        when(propagator.currentTraceHeaders()).thenReturn(Map.of());
        return propagator;
    }

    private static IntegrationEvent fixtureEvent() {
        return IntegrationEvent.builder()
                .id(UUID.randomUUID())
                .eventId(UUID.randomUUID())
                .eventType(IntegrationEventType.MATERIAL_READ)
                .occurredAt(Instant.now())
                .materialId(UUID.randomUUID())
                .materialVersion(1)
                .payload(OBJECT_MAPPER.createObjectNode().put("eventId", UUID.randomUUID().toString()))
                .status(IntegrationEventStatus.PENDING)
                .retryCount(0)
                .build();
    }

    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private HttpServer startServer(Handler handler) throws IOException {
        HttpServer httpServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        httpServer.createContext("/webhook", exchange -> {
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

    private String serverUrl() {
        return "http://localhost:" + server.getAddress().getPort() + "/webhook";
    }
}
