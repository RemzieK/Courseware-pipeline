package bg.tu.unicloud.integration;

import bg.tu.unicloud.model.IntegrationEvent;
import bg.tu.unicloud.model.IntegrationEventStatus;
import bg.tu.unicloud.model.IntegrationEventType;
import bg.tu.unicloud.model.Material;
import bg.tu.unicloud.model.User;
import bg.tu.unicloud.repository.IntegrationEventRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * Writes outbox rows for Team 4 (docs/API_CONTRACTS.md section 5, docs/ADR-001-availability.md
 * section 4). Each call must run inside the SAME transaction as the triggering action (e.g. a
 * read mark write) so the action and its event either both land or both roll back - that is
 * the entire point of the transactional outbox pattern. Delivery itself is handled separately
 * and asynchronously by {@link Team4WebhookDispatcher}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class Team4EventPublisher {

    private static final int VIEWED_THROTTLE_MINUTES = 30;

    private final IntegrationEventRepository integrationEventRepository;
    private final UserAliasService userAliasService;
    private final ObjectMapper objectMapper;

    @Transactional
    public void recordMaterialRead(User user, Material material, int versionAtRead) {
        record(IntegrationEventType.MATERIAL_READ, user, material, versionAtRead);
    }

    @Transactional
    public void recordMaterialUnread(User user, Material material) {
        record(IntegrationEventType.MATERIAL_UNREAD, user, material, material.getCurrentVersion());
    }

    /**
     * Records a "viewed" event, throttled to at most one per student+material every
     * {@value #VIEWED_THROTTLE_MINUTES} minutes (docs/API_CONTRACTS.md section 5.1) so a page
     * refresh loop doesn't flood Team 4.
     */
    @Transactional
    public void recordMaterialViewed(User user, Material material) {
        String alias = userAliasService.aliasFor(user);
        Instant since = Instant.now().minus(VIEWED_THROTTLE_MINUTES, ChronoUnit.MINUTES);
        boolean recentlyViewed = integrationEventRepository.existsByUserAliasAndMaterialIdAndEventTypeAndOccurredAtAfter(
                alias, material.getId(), IntegrationEventType.MATERIAL_VIEWED, since);
        if (recentlyViewed) {
            return;
        }
        record(IntegrationEventType.MATERIAL_VIEWED, alias, material, material.getCurrentVersion());
    }

    /**
     * Records a "published" event when a material becomes visible to students - a content
     * event with no student involved, so unlike the others it carries no pseudonym, just
     * {@code materialType}/{@code title} (docs/API_CONTRACTS.md §5.4).
     */
    @Transactional
    public void recordMaterialPublished(Material material) {
        record(IntegrationEventType.MATERIAL_PUBLISHED, (String) null, material, material.getCurrentVersion());
    }

    private void record(IntegrationEventType type, User user, Material material, int version) {
        record(type, userAliasService.aliasFor(user), material, version);
    }

    private void record(IntegrationEventType type, String userAlias, Material material, int version) {
        Long courseOfferingId = resolveCourseOfferingId(material);
        Instant now = Instant.now();
        UUID eventId = UUID.randomUUID();
        boolean contentEvent = userAlias == null;

        Team4EventPayload payload = Team4EventPayload.builder()
                .eventId(eventId)
                .type(type.getValue())
                .occurredAt(now)
                .userId(userAlias)
                .courseOfferingId(courseOfferingId)
                .materialId(material.getId())
                .version(version)
                .materialType(contentEvent ? material.getType().name() : null)
                .title(contentEvent ? material.getTitle() : null)
                .build();

        IntegrationEvent event = IntegrationEvent.builder()
                .eventId(eventId)
                .eventType(type)
                .occurredAt(now)
                .userAlias(userAlias)
                .courseOfferingId(courseOfferingId)
                .materialId(material.getId())
                .materialVersion(version)
                .payload(objectMapper.valueToTree(payload))
                .status(IntegrationEventStatus.PENDING)
                .build();

        integrationEventRepository.save(event);
        log.info("Recorded Team4 integration event: type={}, eventId={}, materialId={}",
                type.getValue(), eventId, material.getId());
    }

    private Long resolveCourseOfferingId(Material material) {
        if (material.getLesson() == null
                || material.getLesson().getModule() == null
                || material.getLesson().getModule().getCourse() == null) {
            return null;
        }
        return material.getLesson().getModule().getCourse().getExternalCourseOfferingId();
    }
}
