package bg.tu.unicloud.repository;

import bg.tu.unicloud.model.IntegrationEvent;
import bg.tu.unicloud.model.IntegrationEventStatus;
import bg.tu.unicloud.model.IntegrationEventType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
public interface IntegrationEventRepository extends JpaRepository<IntegrationEvent, UUID> {

    // UC-75: no retryCount filter here - once retryCount is capped at 3 (DB CHECK constraint)
    // the row must still be picked up for the 15-min repeat phase until it dead-letters by
    // elapsed time (Team4WebhookDispatcher.markFailed), not by retryCount.
    @Query("""
            SELECT event
            FROM IntegrationEvent event
            WHERE event.status = bg.tu.unicloud.model.IntegrationEventStatus.PENDING
              AND (event.nextRetryAt IS NULL OR event.nextRetryAt <= :now)
            ORDER BY event.occurredAt
            """)
    Page<IntegrationEvent> findDispatchableEvents(
            @Param("now") Instant now,
            Pageable pageable
    );

    List<IntegrationEvent> findByStatus(IntegrationEventStatus status);

    long countByStatus(IntegrationEventStatus status);

    boolean existsByUserAliasAndMaterialIdAndEventTypeAndOccurredAtAfter(
            String userAlias, UUID materialId, IntegrationEventType eventType, Instant after);
}
