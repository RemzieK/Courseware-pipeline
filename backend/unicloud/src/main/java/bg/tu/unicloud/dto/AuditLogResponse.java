package bg.tu.unicloud.dto;

import java.time.Instant;
import java.util.UUID;

public record AuditLogResponse(
        UUID id,
        long sequenceNumber,
        Instant occurredAt,
        String actorSub,
        String actorRole,
        String action,
        String entityType,
        String entityId,
        String details,
        String fileHash,
        String previousHash,
        String entryHash
) {
}
