package bg.tu.unicloud.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
        name = "audit_log",
        indexes = {
                @Index(name = "idx_audit_log_occurred_at", columnList = "occurred_at DESC"),
                @Index(name = "idx_audit_log_actor", columnList = "actor_sub,occurred_at DESC"),
                @Index(name = "idx_audit_log_entity", columnList = "entity_type,entity_id,occurred_at DESC")
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "sequence_number", nullable = false, updatable = false)
    private long sequenceNumber;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "actor_sub", length = 255, nullable = false, updatable = false)
    private String actorSub;

    @Column(name = "actor_role", length = 30, nullable = false, updatable = false)
    private String actorRole;

    @Column(length = 50, nullable = false, updatable = false)
    private String action;

    @Column(name = "entity_type", length = 50, nullable = false, updatable = false)
    private String entityType;

    @Column(name = "entity_id", length = 255, nullable = false, updatable = false)
    private String entityId;

    @Column(columnDefinition = "TEXT", updatable = false)
    private String details;

    @Column(name = "file_hash", length = 64, updatable = false)
    private String fileHash;

    @Column(name = "previous_hash", length = 64, nullable = false, updatable = false)
    private String previousHash;

    @Column(name = "entry_hash", length = 64, nullable = false, updatable = false)
    private String entryHash;
}
