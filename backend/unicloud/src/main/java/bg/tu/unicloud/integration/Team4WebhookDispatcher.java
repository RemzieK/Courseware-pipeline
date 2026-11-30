package bg.tu.unicloud.integration;

import bg.tu.unicloud.model.IntegrationEvent;
import bg.tu.unicloud.model.IntegrationEventStatus;
import bg.tu.unicloud.repository.IntegrationEventRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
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

    private final IntegrationEventRepository integrationEventRepository;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;
    private final String webhookUrl;
    private final SecretKeySpec signingKey;

    public Team4WebhookDispatcher(
            IntegrationEventRepository integrationEventRepository,
            ObjectMapper objectMapper,
            @Value("${integrations.team4.webhook-url}") String webhookUrl,
            @Value("${integrations.team4.signing-secret}") String signingSecret) {
        this.integrationEventRepository = integrationEventRepository;
        this.objectMapper = objectMapper;
        this.webhookUrl = webhookUrl;
        this.signingKey = new SecretKeySpec(signingSecret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM);

        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(3_000);
        requestFactory.setReadTimeout(5_000);
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
    }

    /**
     * Attempts delivery of up to {@value #MAX_BATCH_SIZE} dispatchable events.
     *
     * @return how many were delivered successfully in this pass
     */
    @Transactional
    public int dispatchPendingEvents() {
        Page<IntegrationEvent> page = integrationEventRepository.findDispatchableEvents(
                Instant.now(), PageRequest.of(0, MAX_BATCH_SIZE));

        int delivered = 0;
        for (IntegrationEvent event : page.getContent()) {
            if (dispatchOne(event)) {
                delivered++;
            }
        }
        return delivered;
    }

    private boolean dispatchOne(IntegrationEvent event) {
        String body;
        try {
            body = objectMapper.writeValueAsString(event.getPayload());
        } catch (JsonProcessingException e) {
            markFailed(event, "Невалиден JSON товар: " + e.getMessage());
            return false;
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
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();

            if (response.getStatusCode().is2xxSuccessful()) {
                event.setStatus(IntegrationEventStatus.DELIVERED);
                event.setDeliveredAt(Instant.now());
                event.setLastError(null);
                integrationEventRepository.save(event);
                log.info("Delivered Team4 event eventId={} type={}", event.getEventId(), event.getEventType().getValue());
                return true;
            }
            markFailed(event, "Неуспешен HTTP статус: " + response.getStatusCode());
            return false;
        } catch (RestClientException e) {
            markFailed(event, e.getMessage());
            return false;
        }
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
    @Transactional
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
}
