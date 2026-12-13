package bg.tu.unicloud.model;

import jakarta.persistence.*;
import jakarta.validation.constraints.NotNull;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

/**
 * Outbox row for a "new or changed assignment" notification to Team 3 (AutoJudge), per
 * docs/ADR-002-resilience.md section 3 (UC-105): written in the same transaction as the
 * teacher's publish action, delivered later by a background dispatcher. Team 3 still owns the
 * full assignment data via its own pull ({@code GET /api/v1/integrations/assignments}); this is
 * only a "something changed" ping so they don't have to poll blindly.
 */
@Entity
@Table(
        name = "team3_notification_events",
        indexes = {
                @Index(name = "idx_team3_notification_events_status", columnList = "status, occurred_at")
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Team3NotificationEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @NotNull
    @Column(name = "material_id", nullable = false)
    private UUID materialId;

    @Column(name = "course_offering_id")
    private Long courseOfferingId;

    @NotNull
    @Column(name = "material_version", nullable = false)
    private Integer materialVersion;

    @NotNull
    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Column(name = "delivered_at")
    private Instant deliveredAt;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 20, nullable = false)
    @Builder.Default
    private Team3NotificationStatus status = Team3NotificationStatus.PENDING;

    @Column(name = "last_error", columnDefinition = "TEXT")
    private String lastError;
}
