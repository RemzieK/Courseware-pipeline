package bg.tu.unicloud.service;

import bg.tu.unicloud.model.AuditLog;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AuditServiceTest {

    private final AuditService auditService = new AuditService(
            null, null, null, null, new ObjectMapper(), null);

    @Test
    void verifiesValidHashChainAndRejectsTampering() {
        Instant now = Instant.parse("2026-12-27T21:37:11.998Z");

        AuditLog first = AuditLog.builder()
                .sequenceNumber(1)
                .occurredAt(now)
                .actorSub("usr-1")
                .actorRole("TEACHER")
                .action("VERSION_UPLOADED")
                .entityType("MATERIAL_VERSION")
                .entityId("material-1/v1")
                .details("{\"fileName\":\"lecture.pdf\",\"version\":1}")
                .fileHash("a".repeat(64))
                .previousHash(AuditService.GENESIS_HASH)
                .build();
        first.setEntryHash(auditService.computeEntryHash(first));

        AuditLog second = AuditLog.builder()
                .sequenceNumber(2)
                .occurredAt(now.plusMillis(1))
                .actorSub("usr-1")
                .actorRole("TEACHER")
                .action("PUBLISHED")
                .entityType("MATERIAL")
                .entityId("material-1")
                .details("{\"newVisibility\":\"PUBLISHED\"}")
                .fileHash(null)
                .previousHash(first.getEntryHash())
                .build();
        second.setEntryHash(auditService.computeEntryHash(second));

        assertThat(auditService.verifyHashChain(List.of(first, second))).isTrue();

        second.setAction("DELETED");
        assertThat(auditService.verifyHashChain(List.of(first, second))).isFalse();
    }
}
