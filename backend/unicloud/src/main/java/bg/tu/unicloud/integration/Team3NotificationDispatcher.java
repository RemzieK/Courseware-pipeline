package bg.tu.unicloud.integration;

import bg.tu.unicloud.model.Team3NotificationEvent;
import bg.tu.unicloud.model.Team3NotificationStatus;
import bg.tu.unicloud.observability.PartnerMetrics;
import bg.tu.unicloud.observability.TraceHeaderPropagator;
import bg.tu.unicloud.repository.Team3NotificationEventRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.List;

/**
 * Sends pending {@link Team3NotificationEvent} rows to Team 3's webhook (docs/ADR-002-resilience.md
 * section 3/4, UC-105). Every outbound call runs through {@link Team3ResilienceService}'s
 * timeout + circuit breaker + bulkhead - this method itself only runs on the background
 * {@code @Scheduled} thread (see {@link Team3DispatchScheduler}), never on a request thread.
 * <p>
 * There is no backoff schedule here (unlike {@link Team4WebhookDispatcher}): a failed or
 * rejected attempt just leaves the row PENDING for the next cycle - the circuit breaker already
 * stops a known-bad Team 3 from being hammered every cycle, which is all ADR-002 asks for. Team
 * 3 still owns the full assignment data via its own pull endpoint, so a late notification costs
 * nothing beyond a delayed re-poll.
 */
@Slf4j
@Service
public class Team3NotificationDispatcher {

    private static final int MAX_BATCH_SIZE = 20;

    private final Team3NotificationEventRepository team3NotificationEventRepository;
    private final Team3ResilienceService team3ResilienceService;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;
    private final String webhookUrl;
    private final TraceHeaderPropagator traceHeaderPropagator;
    private final PartnerMetrics partnerMetrics;

    public Team3NotificationDispatcher(
            Team3NotificationEventRepository team3NotificationEventRepository,
            Team3ResilienceService team3ResilienceService,
            ObjectMapper objectMapper,
            @Value("${integrations.team3.webhook-url}") String webhookUrl,
            TraceHeaderPropagator traceHeaderPropagator,
            PartnerMetrics partnerMetrics) {
        this.team3NotificationEventRepository = team3NotificationEventRepository;
        this.team3ResilienceService = team3ResilienceService;
        this.objectMapper = objectMapper;
        this.webhookUrl = webhookUrl;
        this.traceHeaderPropagator = traceHeaderPropagator;
        this.partnerMetrics = partnerMetrics;

        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(3_000);
        requestFactory.setReadTimeout(5_000);
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
    }

    /**
     * Attempts delivery of up to {@value #MAX_BATCH_SIZE} pending notifications.
     *
     * @return how many were delivered successfully in this pass
     */
    public int dispatchPendingEvents() {
        Page<Team3NotificationEvent> page = team3NotificationEventRepository.findDispatchableEvents(
                PageRequest.of(0, MAX_BATCH_SIZE));
        List<Team3NotificationEvent> events = page.getContent();

        int delivered = 0;
        for (Team3NotificationEvent event : events) {
            if (dispatchOne(event)) {
                delivered++;
            }
        }
        return delivered;
    }

    private boolean dispatchOne(Team3NotificationEvent event) {
        try {
            partnerMetrics.timed("team3", () -> team3ResilienceService.execute(() -> sendNotification(event)));
            event.setStatus(Team3NotificationStatus.DELIVERED);
            event.setDeliveredAt(Instant.now());
            event.setLastError(null);
            team3NotificationEventRepository.save(event);
            log.info("Delivered Team3 assignment notification: materialId={}, version={}",
                    event.getMaterialId(), event.getMaterialVersion());
            return true;
        } catch (Exception e) {
            event.setLastError(e.getMessage());
            team3NotificationEventRepository.save(event);
            log.warn("Team3 notification dispatch failed, stays pending for next cycle: materialId={}, error={}",
                    event.getMaterialId(), e.getMessage());
            return false;
        }
    }

    private Void sendNotification(Team3NotificationEvent event) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("type", "assignment.changed");
        body.put("materialId", event.getMaterialId().toString());
        if (event.getCourseOfferingId() != null) {
            body.put("courseOfferingId", event.getCourseOfferingId());
        }
        body.put("version", event.getMaterialVersion());
        body.put("occurredAt", event.getOccurredAt().toString());

        String json;
        try {
            json = objectMapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new Team3NotificationException("Невалиден JSON товар: " + e.getMessage(), e);
        }

        ResponseEntity<Void> response = restClient.post()
                .uri(webhookUrl)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .headers(h -> traceHeaderPropagator.currentTraceHeaders().forEach(h::add))
                .body(json)
                .retrieve()
                .toBodilessEntity();

        if (!response.getStatusCode().is2xxSuccessful()) {
            throw new Team3NotificationException("Неуспешен HTTP статус: " + response.getStatusCode());
        }
        return null;
    }

    private static final class Team3NotificationException extends RuntimeException {
        Team3NotificationException(String message) {
            super(message);
        }

        Team3NotificationException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
