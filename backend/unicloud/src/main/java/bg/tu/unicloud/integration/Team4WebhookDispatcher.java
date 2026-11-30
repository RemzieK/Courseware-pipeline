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
import java.time.Instant;
import java.util.HexFormat;

/**
 * Sends pending {@link IntegrationEvent} rows to Team 4's webhook, signed per
 * docs/API_CONTRACTS.md section 5.2. This is the week-1 (UC-44) delivery mechanism: a single
 * attempt per dispatch pass with a simple fixed retry delay. The full exponential backoff /
 * dead-letter schedule described in section 5.4 is UC-75 (week 2) and builds on the same
 * {@code integration_events} outbox rows.
 */
@Slf4j
@Service
public class Team4WebhookDispatcher {

    private static final int MAX_BATCH_SIZE = 20;
    private static final int RETRY_BACKOFF_SECONDS = 10;
    private static final int MAX_RETRY_COUNT = 3;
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
        event.setRetryCount(event.getRetryCount() + 1);
        event.setLastError(error);
        event.setNextRetryAt(Instant.now().plusSeconds(RETRY_BACKOFF_SECONDS));
        if (event.getRetryCount() >= MAX_RETRY_COUNT) {
            event.setStatus(IntegrationEventStatus.FAILED);
        }
        integrationEventRepository.save(event);
        log.warn("Team4 event dispatch failed: eventId={}, retryCount={}, error={}",
                event.getEventId(), event.getRetryCount(), error);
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
