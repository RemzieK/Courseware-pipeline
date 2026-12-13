package bg.tu.unicloud.integration;

import bg.tu.unicloud.model.Material;
import bg.tu.unicloud.model.MaterialType;
import bg.tu.unicloud.model.Team3NotificationEvent;
import bg.tu.unicloud.repository.Team3NotificationEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Writes outbox rows for Team 3 (docs/ADR-002-resilience.md section 3/4, UC-105): a "new or
 * changed assignment" ping, written in the SAME transaction as the teacher's publish action, so
 * the action and the notification either both land or both roll back. Delivery itself is
 * handled separately and asynchronously by {@link Team3NotificationDispatcher} - the teacher's
 * request never waits on, or fails because of, Team 3.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class Team3NotificationPublisher {

    private final Team3NotificationEventRepository team3NotificationEventRepository;

    /**
     * Records a notification for a published or re-published {@code ASSIGNMENT} material.
     * No-op for every other material type - Team 3 only cares about assignment statements.
     */
    @Transactional
    public void recordAssignmentChanged(Material material) {
        if (material.getType() != MaterialType.ASSIGNMENT) {
            return;
        }

        Team3NotificationEvent event = Team3NotificationEvent.builder()
                .materialId(material.getId())
                .courseOfferingId(resolveCourseOfferingId(material))
                .materialVersion(material.getCurrentVersion())
                .occurredAt(Instant.now())
                .build();

        team3NotificationEventRepository.save(event);
        log.info("Recorded Team3 assignment notification: materialId={}, version={}",
                material.getId(), material.getCurrentVersion());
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
