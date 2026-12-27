package bg.tu.unicloud.scheduler;

import bg.tu.unicloud.integration.Team4EventPublisher;
import bg.tu.unicloud.model.Material;
import bg.tu.unicloud.model.MaterialVisibility;
import bg.tu.unicloud.model.ProcessingStatus;
import bg.tu.unicloud.repository.MaterialRepository;
import bg.tu.unicloud.model.AuditAction;
import bg.tu.unicloud.model.AuditEntityType;
import bg.tu.unicloud.service.AuditService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class MaterialPublicationScheduler {

    private final MaterialRepository materialRepository;
    private final Team4EventPublisher team4EventPublisher;
    private final AuditService auditService;

    @Scheduled(fixedDelayString = "${materials.visibility.fixed-delay-ms:30000}")
    @Transactional
    public void publishScheduledMaterials() {
        Instant now = Instant.now();
        List<Material> scheduled = materialRepository.findByVisibilityStatusAndPublishAtLessThanEqual(
                MaterialVisibility.SCHEDULED, now);

        for (Material material : scheduled) {
            material.setVisibilityStatus(MaterialVisibility.PUBLISHED);
            material.setHidden(false);
            materialRepository.save(material);
            auditService.append(AuditAction.PUBLISHED, AuditEntityType.MATERIAL,
                    material.getId().toString(),
                    java.util.Map.of("visibility", "PUBLISHED",
                            "publishAt", String.valueOf(material.getPublishAt())),
                    null);

            if (material.getProcessingStatus() == ProcessingStatus.PUBLISHED) {
                team4EventPublisher.recordMaterialPublished(material);
            }
            log.info("UC-96: scheduled material published: materialId={}, publishAt={}",
                    material.getId(), material.getPublishAt());
        }
    }
}
