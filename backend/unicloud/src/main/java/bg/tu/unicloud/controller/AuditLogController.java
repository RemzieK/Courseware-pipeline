package bg.tu.unicloud.controller;

import bg.tu.unicloud.dto.AuditLogResponse;
import bg.tu.unicloud.model.AuditLog;
import bg.tu.unicloud.repository.AuditLogRepository;
import bg.tu.unicloud.service.AuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/audit-log")
@RequiredArgsConstructor
public class AuditLogController {

    private final AuditLogRepository auditLogRepository;
    private final AuditService auditService;

    @GetMapping
    public ResponseEntity<Page<AuditLogResponse>> getAuditLog(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        int safeSize = Math.max(1, Math.min(size, 500));
        Page<AuditLog> result = auditLogRepository.findAll(
                PageRequest.of(Math.max(page, 0), safeSize,
                        Sort.by(Sort.Direction.DESC, "occurredAt", "sequenceNumber")));
        return ResponseEntity.ok(result.map(this::map));
    }

    @GetMapping("/verify")
    public ResponseEntity<Map<String, Boolean>> verifyChain() {
        List<AuditLog> logs = auditLogRepository.findAll(
                Sort.by(Sort.Direction.ASC, "sequenceNumber"));
        return ResponseEntity.ok(Map.of("valid", auditService.verifyHashChain(logs)));
    }

    private AuditLogResponse map(AuditLog log) {
        return new AuditLogResponse(
                log.getId(), log.getSequenceNumber(), log.getOccurredAt(),
                log.getActorSub(), log.getActorRole(), log.getAction(),
                log.getEntityType(), log.getEntityId(), log.getDetails(),
                log.getFileHash(), log.getPreviousHash(), log.getEntryHash());
    }
}
