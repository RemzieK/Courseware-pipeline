package bg.tu.unicloud.integration;

import bg.tu.unicloud.model.IntegrationEvent;
import bg.tu.unicloud.model.IntegrationEventStatus;
import bg.tu.unicloud.observability.PartnerMetrics;
import bg.tu.unicloud.observability.TraceHeaderPropagator;
import bg.tu.unicloud.repository.IntegrationEventRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.ThreadPoolBulkhead;
import io.github.resilience4j.bulkhead.ThreadPoolBulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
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
import org.springframework.web.client.RestClientException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * Sends pending {@link IntegrationEvent} rows to Team 4's webhook, signed per
 * docs/API_CONTRACTS.md section 5.2, with the exponential backoff and dead-letter schedule from
 * section 5.4 (UC-75): retries at 10s, 1min, 5min, 15min, then every 15min until 24h have
 * elapsed since the event occurred, at which point it becomes a dead letter (status FAILED) -
 * never deleted, and {@link #resubmitDeadLetters()} brings it back for another round.
 * <p>
 * {@code retry_count} is capped at 3 by a DB CHECK constraint, so once the first three stages
 * (10s/1min/5min) are exhausted the column simply stops incrementing while the 15-minute
 * repeat phase continues - {@code IntegrationEventRepository.findDispatchableEvents} doesn't
 * filter on retryCount, only on status/nextRetryAt, so capped rows keep being picked up.
 * <p>
 * UC-104 (docs/ADR-002-resilience.md section 3): the batch is fetched in its own short,
 * read-only call and every outbound HTTP attempt runs through a dedicated bulkhead - a thread
 * pool sized by {@code resilience4j.thread-pool-bulkhead.instances.team4.*}, separate from both
 * the shared {@code @Scheduled} pool and any request-handling thread - guarded by a circuit
 * breaker ({@code resilience4j.circuitbreaker.instances.team4.*}). No database transaction is
 * ever held open while waiting on Team 4 - that was the actual cause of the Week 3 incident
 * (docs/POSTMORTEM-week3.md, incident 2): a slow partner tied up a DB connection long enough to
 * starve unrelated requests like PDF downloads.
 * <p>
 * UC-106: each attempt carries whatever {@code traceparent} is current (see
 * {@link Team4DispatchScheduler}, which gives each dispatch cycle its own span) and its
 * duration/outcome is recorded under {@code partner.requests}.
 */
@Slf4j
@Service
public class Team4WebhookDispatcher {

    private static final int MAX_BATCH_SIZE = 20;
    // 10s, 1min, 5min, then 15min repeating (docs/API_CONTRACTS.md §5.4).
    private static final int[] RETRY_DELAYS_SECONDS = {10, 60, 300, 900};
    private static final int MAX_RETRY_COUNT = 3; // matches chk_integration_events_retry_count
    private static final Duration DEAD_LETTER_AFTER = Duration.ofHours(24);
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final String RESILIENCE_INSTANCE = "team4";

    private final IntegrationEventRepository integrationEventRepository;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;
    private final String webhookUrl;
    private final SecretKeySpec signingKey;
    private final ThreadPoolBulkhead bulkhead;
    private final CircuitBreaker circuitBreaker;
    private final TraceHeaderPropagator traceHeaderPropagator;
    private final PartnerMetrics partnerMetrics;

    public Team4WebhookDispatcher(
            IntegrationEventRepository integrationEventRepository,
            ObjectMapper objectMapper,
            @Value("${integrations.team4.webhook-url}") String webhookUrl,
            @Value("${integrations.team4.signing-secret}") String signingSecret,
            ThreadPoolBulkheadRegistry bulkheadRegistry,
            CircuitBreakerRegistry circuitBreakerRegistry,
            TraceHeaderPropagator traceHeaderPropagator,
            PartnerMetrics partnerMetrics) {
        this.integrationEventRepository = integrationEventRepository;
        this.objectMapper = objectMapper;
        this.webhookUrl = webhookUrl;
        this.signingKey = new SecretKeySpec(signingSecret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM);
        this.bulkhead = bulkheadRegistry.bulkhead(RESILIENCE_INSTANCE);
        this.circuitBreaker = circuitBreakerRegistry.circuitBreaker(RESILIENCE_INSTANCE);
        this.traceHeaderPropagator = traceHeaderPropagator;
        this.partnerMetrics = partnerMetrics;

        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(3_000);
        requestFactory.setReadTimeout(5_000);
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
    }

    /**
     * Attempts delivery of up to {@value #MAX_BATCH_SIZE} dispatchable events.
     * <p>
     * The batch is fetched up front (its own short transaction via the repository call) and
     * every delivery attempt then runs off-thread through the bulkhead + circuit breaker; this
     * method only blocks waiting for those results, it never holds a database transaction open
     * while a Team 4 call is in flight.
     *
     * @return how many were delivered successfully in this pass
     */
    public int dispatchPendingEvents() {
        Page<IntegrationEvent> page = integrationEventRepository.findDispatchableEvents(
                Instant.now(), PageRequest.of(0, MAX_BATCH_SIZE));
        List<IntegrationEvent> events = page.getContent();

        List<CompletableFuture<DeliveryResult>> attempts = events.stream()
                .map(this::attemptDeliveryAsync)
                .toList();

        int delivered = 0;
        for (int i = 0; i < events.size(); i++) {
            if (applyResult(events.get(i), attempts.get(i).join())) {
                delivered++;
            }
        }
        return delivered;
    }

    /**
     * Runs {@link #attemptDelivery(IntegrationEvent)} through the {@code team4} bulkhead (a
     * dedicated, bounded thread pool) and circuit breaker. Both can reject the call outright -
     * synchronously, before any thread is even borrowed - in which case the event is treated the
     * same as any other delivery failure: it stays in the outbox for the next retry, per
     * docs/ADR-002-resilience.md section 3's "резервен отговор" (fallback: the event just waits).
     */
    private CompletableFuture<DeliveryResult> attemptDeliveryAsync(IntegrationEvent event) {
        // Must THROW on failure, not just return a "failed" value - the circuit breaker only
        // ever counts an outcome as a failure when the decorated stage completes exceptionally.
        Supplier<Void> call = () -> {
            try {
                return partnerMetrics.timed("team4", () -> {
                    attemptDelivery(event);
                    return null;
                });
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new Team4DeliveryException(e.getMessage(), e);
            }
        };
        Supplier<CompletionStage<Void>> decorated =
                CircuitBreaker.decorateCompletionStage(circuitBreaker, ThreadPoolBulkhead.decorateSupplier(bulkhead, call));
        try {
            return decorated.get().toCompletableFuture()
                    .handle((ignored, ex) -> ex == null ? DeliveryResult.success() : DeliveryResult.failure(rootCauseMessage(ex)));
        } catch (CallNotPermittedException | BulkheadFullException e) {
            return CompletableFuture.completedFuture(DeliveryResult.failure(e.getMessage()));
        }
    }

    /**
     * Performs the actual signed HTTP call. Returns normally only on a 2xx response; every
     * other outcome (bad JSON, non-2xx status, network failure) throws, since that's the only
     * way the circuit breaker wrapping this call sees it as a failure to count.
     */
    private void attemptDelivery(IntegrationEvent event) {
        String body;
        try {
            body = objectMapper.writeValueAsString(event.getPayload());
        } catch (JsonProcessingException e) {
            throw new Team4DeliveryException("Невалиден JSON товар: " + e.getMessage(), e);
        }

        long timestampSeconds = Instant.now().getEpochSecond();
        String signature = hmacHex(timestampSeconds + "." + body);

        try {
            ResponseEntity<Void> response = restClient.post()
                    .uri(webhookUrl)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .header("X-UniCloud-Event-Id", event.getEventId().toString())
                    .header("X-UniCloud-Timestamp", String.valueOf(timestampSeconds))
                    .header("X-UniCloud-Signature", "sha256=" + signature)
                    .headers(h -> traceHeaderPropagator.currentTraceHeaders().forEach(h::add))
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();

            if (!response.getStatusCode().is2xxSuccessful()) {
                throw new Team4DeliveryException("Неуспешен HTTP статус: " + response.getStatusCode());
            }
        } catch (RestClientException e) {
            throw new Team4DeliveryException(e.getMessage(), e);
        }
    }

    /**
     * Applies a delivery outcome to its event with its own short write - independent of, and
     * after, the HTTP attempt, never inside a transaction spanning that attempt.
     */
    private boolean applyResult(IntegrationEvent event, DeliveryResult result) {
        if (result.delivered()) {
            event.setStatus(IntegrationEventStatus.DELIVERED);
            event.setDeliveredAt(Instant.now());
            event.setLastError(null);
            integrationEventRepository.save(event);
            log.info("Delivered Team4 event eventId={} type={}", event.getEventId(), event.getEventType().getValue());
            return true;
        }
        markFailed(event, result.error());
        return false;
    }

    private void markFailed(IntegrationEvent event, String error) {
        Instant now = Instant.now();
        event.setLastError(error);

        if (Duration.between(event.getOccurredAt(), now).compareTo(DEAD_LETTER_AFTER) >= 0) {
            event.setStatus(IntegrationEventStatus.FAILED);
            event.setNextRetryAt(null);
            integrationEventRepository.save(event);
            log.error("Team4 event moved to dead letter after {}h without delivery: eventId={}, error={}",
                    DEAD_LETTER_AFTER.toHours(), event.getEventId(), error);
            return;
        }

        int currentRetryCount = event.getRetryCount();
        int delaySeconds;
        if (currentRetryCount < MAX_RETRY_COUNT) {
            delaySeconds = RETRY_DELAYS_SECONDS[currentRetryCount];
            event.setRetryCount(currentRetryCount + 1);
        } else {
            delaySeconds = RETRY_DELAYS_SECONDS[RETRY_DELAYS_SECONDS.length - 1];
        }
        event.setNextRetryAt(now.plusSeconds(delaySeconds));
        integrationEventRepository.save(event);
        log.warn("Team4 event dispatch failed, next retry in {}s: eventId={}, retryCount={}, error={}",
                delaySeconds, event.getEventId(), event.getRetryCount(), error);
    }

    /**
     * Resubmits every dead-letter (FAILED) event: back to PENDING with the retry schedule reset,
     * so it gets another full 24h of attempts. "Повторно пускане" per docs/API_CONTRACTS.md §5.4 -
     * nothing is ever deleted, so a dead letter is never actually lost.
     * <p>
     * {@code occurredAt} (the dead-letter clock's starting point) is reset to now - without
     * this, the very next failed attempt would see the original occurrence is still &gt;24h in
     * the past and immediately dead-letter it again. The original action's payload JSON already
     * carries its real {@code occurredAt}, unaffected by this bookkeeping reset.
     *
     * @return how many events were resubmitted
     */
    public int resubmitDeadLetters() {
        List<IntegrationEvent> deadLetters = integrationEventRepository.findByStatus(IntegrationEventStatus.FAILED);
        Instant now = Instant.now();
        for (IntegrationEvent event : deadLetters) {
            event.setStatus(IntegrationEventStatus.PENDING);
            event.setRetryCount(0);
            event.setNextRetryAt(null);
            event.setOccurredAt(now);
            event.setLastError(null);
        }
        integrationEventRepository.saveAll(deadLetters);
        if (!deadLetters.isEmpty()) {
            log.info("Resubmitted {} Team4 dead-letter event(s)", deadLetters.size());
        }
        return deadLetters.size();
    }

    private String hmacHex(String value) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(signingKey);
            byte[] digest = mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Неуспешно подписване на заявка към Team4.", e);
        }
    }

    private static String rootCauseMessage(Throwable ex) {
        Throwable cause = ex instanceof CompletionException && ex.getCause() != null ? ex.getCause() : ex;
        return cause.getMessage();
    }

    private record DeliveryResult(boolean delivered, String error) {
        static DeliveryResult success() {
            return new DeliveryResult(true, null);
        }

        static DeliveryResult failure(String error) {
            return new DeliveryResult(false, error);
        }
    }

    /** Marks a delivery attempt as failed so the circuit breaker counts it as such. */
    private static final class Team4DeliveryException extends RuntimeException {
        Team4DeliveryException(String message) {
            super(message);
        }

        Team4DeliveryException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
