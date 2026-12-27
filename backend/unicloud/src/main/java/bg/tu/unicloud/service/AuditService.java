package bg.tu.unicloud.service;

import bg.tu.unicloud.model.AuditAction;
import bg.tu.unicloud.model.AuditEntityType;
import bg.tu.unicloud.model.AuditLog;
import bg.tu.unicloud.repository.AuditLogRepository;
import bg.tu.unicloud.security.AuthenticatedUser;
import bg.tu.unicloud.security.CurrentUserService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AuditService {

    public static final String GENESIS_HASH = "0".repeat(64);

    private final AuditLogRepository auditLogRepository;
    private final CurrentUserService currentUserService;
    private final JdbcTemplate jdbcTemplate;
    private final EntityManager entityManager;
    private final ObjectMapper objectMapper;
    private final DataSource dataSource;

    @Transactional
    public AuditLog append(AuditAction action, AuditEntityType entityType, String entityId,
                           Map<String, Object> details, String fileHash) {
        AuthenticatedUser actor = currentUserService.getAuthenticatedUser().orElse(null);
        String sub = actor != null && actor.getExternalSubject() != null
                ? actor.getExternalSubject()
                : "SYSTEM";
        String role = actor != null && actor.getRole() != null
                ? actor.getRole().name()
                : "SYSTEM";
        return append(sub, role, action, entityType, entityId, details, fileHash);
    }

    @Transactional
    public AuditLog append(String sub, String role, AuditAction action, AuditEntityType entityType,
                           String entityId, Map<String, Object> details, String fileHash) {
        lockHashChain();

        Optional<AuditLog> latest = auditLogRepository.findTopByOrderBySequenceNumberDesc();
        long sequenceNumber = latest.map(AuditLog::getSequenceNumber).orElse(0L) + 1;
        String previousHash = latest.map(AuditLog::getEntryHash).orElse(GENESIS_HASH);
        Instant occurredAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        String normalizedFileHash = normalizeFileHash(fileHash);
        String detailsJson = canonicalDetails(details);

        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("sequenceNumber", sequenceNumber);
        payload.put("occurredAtMs", occurredAt.toEpochMilli());
        payload.put("actorSub", sub);
        payload.put("actorRole", role);
        payload.put("action", action.name());
        payload.put("entityType", entityType.name());
        payload.put("entityId", entityId);
        payload.put("details", detailsJson);
        payload.put("fileHash", normalizedFileHash);
        payload.put("previousHash", previousHash);
        String entryHash = sha256(canonicalPayload(payload));

        UUID id = UUID.randomUUID();
        if (isPostgres()) {
            jdbcTemplate.update("""
                    INSERT INTO audit_log (
                        id, sequence_number, occurred_at, actor_sub, actor_role, action,
                        entity_type, entity_id, details, file_hash, previous_hash, entry_hash
                    ) VALUES (?, nextval('audit_log_sequence_seq'), ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    id, Timestamp.from(occurredAt), sub, role, action.name(), entityType.name(),
                    entityId, detailsJson, normalizedFileHash, previousHash, entryHash);
        } else {
            jdbcTemplate.update("""
                    INSERT INTO audit_log (
                        id, sequence_number, occurred_at, actor_sub, actor_role, action,
                        entity_type, entity_id, details, file_hash, previous_hash, entry_hash
                    ) VALUES (?, COALESCE((SELECT MAX(sequence_number) FROM audit_log), 0) + 1,
                        ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    id, Timestamp.from(occurredAt), sub, role, action.name(), entityType.name(),
                    entityId, detailsJson, normalizedFileHash, previousHash, entryHash);
        }

        entityManager.flush();
        return auditLogRepository.findById(id).orElseGet(() ->
                AuditLog.builder()
                        .id(id)
                        .sequenceNumber(sequenceNumber)
                        .occurredAt(occurredAt)
                        .actorSub(sub)
                        .actorRole(role)
                        .action(action.name())
                        .entityType(entityType.name())
                        .entityId(entityId)
                        .details(detailsJson)
                        .fileHash(normalizedFileHash)
                        .previousHash(previousHash)
                        .entryHash(entryHash)
                        .build());
    }

    public String computeEntryHash(AuditLog log) {
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("sequenceNumber", log.getSequenceNumber());
        payload.put("occurredAtMs", log.getOccurredAt().toEpochMilli());
        payload.put("actorSub", log.getActorSub());
        payload.put("actorRole", log.getActorRole());
        payload.put("action", log.getAction());
        payload.put("entityType", log.getEntityType());
        payload.put("entityId", log.getEntityId());
        payload.put("details", canonicalDetailsText(log.getDetails()));
        payload.put("fileHash", log.getFileHash());
        payload.put("previousHash", log.getPreviousHash());
        return sha256(canonicalPayload(payload));
    }

    public boolean verifyHashChain(List<AuditLog> logs) {
        String previous = GENESIS_HASH;
        long expectedSequence = 1;
        for (AuditLog log : logs) {
            if (log.getSequenceNumber() != expectedSequence
                    || !previous.equals(log.getPreviousHash())
                    || !computeEntryHash(log).equals(log.getEntryHash())) {
                return false;
            }
            previous = log.getEntryHash();
            expectedSequence++;
        }
        return true;
    }

    private void lockHashChain() {
        if (isPostgres()) {
            entityManager.createNativeQuery(
                    "SELECT pg_advisory_xact_lock(122, 1)").getSingleResult();
        }
    }

    private boolean isPostgres() {
        try (Connection connection = dataSource.getConnection()) {
            String product = connection.getMetaData().getDatabaseProductName();
            return product != null && product.toLowerCase().contains("postgres");
        } catch (Exception ignored) {
            return false;
        }
    }

    private String normalizeFileHash(String fileHash) {
        if (fileHash == null || fileHash.isBlank()) {
            return null;
        }
        String normalized = fileHash.trim().toLowerCase();
        if (!normalized.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Файлът трябва да има валиден SHA-256 хеш.");
        }
        return normalized;
    }

    private String canonicalDetails(Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return "{}";
        }
        try {
            return canonicalJson(objectMapper.valueToTree(details));
        } catch (Exception e) {
            throw new IllegalArgumentException("Невалиден audit details payload.", e);
        }
    }

    private String canonicalDetailsText(String details) {
        if (details == null || details.isBlank()) {
            return "{}";
        }
        try {
            return canonicalJson(objectMapper.readTree(details));
        } catch (JsonProcessingException e) {
            return details;
        }
    }

    private String canonicalPayload(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            throw new IllegalStateException("Неуспешно създаване на audit payload.", e);
        }
    }

    private String canonicalJson(JsonNode node) {
        if (node.isObject()) {
            LinkedHashMap<String, String> result = new LinkedHashMap<>();
            node.fieldNames().forEachRemaining(name -> result.put(name, canonicalJson(node.get(name))));
            LinkedHashMap<String, String> sorted = new LinkedHashMap<>();
            result.keySet().stream().sorted().forEach(name -> sorted.put(name, result.get(name)));
            try {
                return objectMapper.writeValueAsString(sorted);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
        }
        if (node.isArray()) {
            List<String> values = new ArrayList<>();
            node.forEach(element -> values.add(canonicalJson(element)));
            return "[" + String.join(",", values) + "]";
        }
        return node.toString();
    }

    private String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 алгоритъмът не е наличен.", e);
        }
    }
}
