package bg.tu.unicloud.integration;

import bg.tu.unicloud.model.Team3NotificationEvent;
import bg.tu.unicloud.model.Team3NotificationStatus;
import bg.tu.unicloud.observability.PartnerMetrics;
import bg.tu.unicloud.observability.TraceHeaderPropagator;
import bg.tu.unicloud.repository.Team3NotificationEventRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * UC-105 (docs/ADR-002-resilience.md section 3): "При спрян Екип 3 преподавателят публикува
 * задача без грешка; тя се доставя след възстановяване." The write side is covered by
 * {@link Team3NotificationPublisherTest} (a plain DB insert, no network call at all). This
 * covers the delivery side: a down/failing Team 3 never throws out of the dispatcher - the
 * notification just stays PENDING - and it delivers once Team 3 recovers. Also verifies the
 * circuit breaker actually trips so a dead Team 3 isn't hammered forever.
 */
class Team3NotificationDispatcherTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private HttpServer server;
    private Team3ResilienceService resilienceService;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
        if (resilienceService != null) {
            resilienceService.shutdown();
        }
    }

    @Test
    void stalledTeam3LeavesNotificationPendingThenDeliversAfterRecovery() throws Exception {
        AtomicBoolean down = new AtomicBoolean(true);
        server = startServer(exchange -> {
            if (down.get()) {
                exchange.sendResponseHeaders(503, -1);
            } else {
                exchange.sendResponseHeaders(200, -1);
            }
            exchange.close();
        });
        resilienceService = newResilienceService(10);

        Team3NotificationEventRepository repository = mock(Team3NotificationEventRepository.class);
        Team3NotificationEvent event = fixtureEvent();
        when(repository.findDispatchableEvents(any())).thenReturn(new PageImpl<>(List.of(event)));

        Team3NotificationDispatcher dispatcher = new Team3NotificationDispatcher(
                repository, resilienceService, OBJECT_MAPPER, serverUrl(), noopTracePropagator(), new PartnerMetrics(new SimpleMeterRegistry()));

        int deliveredWhileDown = dispatcher.dispatchPendingEvents();
        assertThat(deliveredWhileDown).isZero();
        assertThat(event.getStatus()).isEqualTo(Team3NotificationStatus.PENDING);
        assertThat(event.getLastError()).isNotBlank();

        down.set(false);
        int deliveredAfterRecovery = dispatcher.dispatchPendingEvents();
        assertThat(deliveredAfterRecovery).isEqualTo(1);
        assertThat(event.getStatus()).isEqualTo(Team3NotificationStatus.DELIVERED);
        assertThat(event.getDeliveredAt()).isNotNull();
        assertThat(event.getLastError()).isNull();
    }

    @Test
    void circuitBreakerOpensAfterRepeatedFailuresInsteadOfHammeringTeam3() throws Exception {
        AtomicInteger requestCount = new AtomicInteger(0);
        server = startServer(exchange -> {
            requestCount.incrementAndGet();
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        resilienceService = newResilienceService(4);

        Team3NotificationEventRepository repository = mock(Team3NotificationEventRepository.class);
        Team3NotificationDispatcher dispatcher = new Team3NotificationDispatcher(
                repository, resilienceService, OBJECT_MAPPER, serverUrl(), noopTracePropagator(), new PartnerMetrics(new SimpleMeterRegistry()));

        for (int i = 0; i < 8; i++) {
            Team3NotificationEvent event = fixtureEvent();
            when(repository.findDispatchableEvents(any())).thenReturn(new PageImpl<>(List.of(event)));
            dispatcher.dispatchPendingEvents();
        }

        // 4 real attempts (sliding window), then the breaker trips and the rest are rejected
        // without ever reaching Team3.
        assertThat(requestCount.get()).isEqualTo(4);
        assertThat(resilienceService.getCircuitBreaker().getState().name()).isIn("OPEN", "HALF_OPEN");
    }

    private static TraceHeaderPropagator noopTracePropagator() {
        TraceHeaderPropagator propagator = mock(TraceHeaderPropagator.class);
        when(propagator.currentTraceHeaders()).thenReturn(Map.of());
        return propagator;
    }

    private Team3ResilienceService newResilienceService(int slidingWindowSize) {
        return new Team3ResilienceService(
                new SimpleMeterRegistry(),
                Duration.ofSeconds(3),
                slidingWindowSize,
                50,
                Duration.ofMinutes(1),
                3,
                4);
    }

    private static Team3NotificationEvent fixtureEvent() {
        return Team3NotificationEvent.builder()
                .id(UUID.randomUUID())
                .materialId(UUID.randomUUID())
                .courseOfferingId(101L)
                .materialVersion(1)
                .occurredAt(Instant.now())
                .status(Team3NotificationStatus.PENDING)
                .build();
    }

    private interface Handler {
        void handle(com.sun.net.httpserver.HttpExchange exchange) throws IOException;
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
