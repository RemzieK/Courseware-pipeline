package bg.tu.unicloud.service;

import bg.tu.unicloud.dto.CourseProgressResponse;
import bg.tu.unicloud.dto.CourseReadSummaryResponse;
import bg.tu.unicloud.dto.ReadMarkResponse;
import bg.tu.unicloud.exception.AccessForbiddenException;
import bg.tu.unicloud.exception.ResourceNotFoundException;
import bg.tu.unicloud.integration.Team4EventPublisher;
import bg.tu.unicloud.model.Course;
import bg.tu.unicloud.model.Material;
import bg.tu.unicloud.model.MaterialType;
import bg.tu.unicloud.model.ProcessingStatus;
import bg.tu.unicloud.model.ReadMark;
import bg.tu.unicloud.model.Role;
import bg.tu.unicloud.model.User;
import bg.tu.unicloud.model.AuditAction;
import bg.tu.unicloud.model.AuditEntityType;
import bg.tu.unicloud.repository.MaterialRepository;
import bg.tu.unicloud.repository.ReadMarkRepository;
import bg.tu.unicloud.security.AuthenticatedUser;
import bg.tu.unicloud.security.CurrentUserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.time.Instant;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class ReadMarkService {

    private final ReadMarkRepository readMarkRepository;
    private final MaterialRepository materialRepository;
    private final CourseService courseService;
    private final CurrentUserService currentUserService;
    private final Team4EventPublisher team4EventPublisher;
    private final AuditService auditService;

    @Transactional
    public ReadMarkResponse markAsRead(UUID materialId) {
        User currentUser = currentUserService.requireCurrentUserEntity();
        if (currentUser.getRole() != Role.STUDENT && currentUser.getRole() != Role.ADMIN) {
            throw new AccessForbiddenException("Само студенти могат да отбелязват материали като прочетени.");
        }

        Material material = materialRepository.findById(materialId)
                .orElseThrow(() -> new ResourceNotFoundException("Материалът с ID " + materialId + " не е намерен."));

        if (!currentUserService.isAdmin()
                && (material.isHidden()
                || !material.isEffectivelyPublished(Instant.now())
                || material.getProcessingStatus() != ProcessingStatus.PUBLISHED
                || material.getType() == MaterialType.ASSIGNMENT_TESTS)) {
            throw new ResourceNotFoundException("Материалът с ID " + materialId + " не е намерен.");
        }

        Optional<ReadMark> existingOpt = readMarkRepository.findByUserIdAndMaterialId(currentUser.getId(), materialId);
        ReadMark readMark;
        if (existingOpt.isPresent()) {
            readMark = existingOpt.get();
            readMark.setVersionAtRead(material.getCurrentVersion());
        } else {
            readMark = ReadMark.builder()
                    .user(currentUser)
                    .material(material)
                    .versionAtRead(material.getCurrentVersion())
                    .build();
        }

        ReadMark saved = readMarkRepository.save(readMark);
        auditService.append(AuditAction.READ_MARK_ADDED, AuditEntityType.READ_MARK,
                materialId + "/" + currentUser.getId(),
                java.util.Map.of("materialId", materialId.toString(),
                        "userId", currentUser.getId().toString(),
                        "version", material.getCurrentVersion()),
                null);
        log.info("Material marked as read: materialId={}, userId={}, version={}",
                materialId, currentUser.getId(), material.getCurrentVersion());

        // Same transaction as the read-mark write (transactional outbox, docs/ADR-001-availability.md §4):
        // either both land or both roll back.
        team4EventPublisher.recordMaterialRead(currentUser, material, material.getCurrentVersion());

        return mapToResponse(saved);
    }

    @Transactional
    public void unmarkAsRead(UUID materialId) {
        User currentUser = currentUserService.requireCurrentUserEntity();
        if (currentUser.getRole() != Role.STUDENT && currentUser.getRole() != Role.ADMIN) {
            throw new AccessForbiddenException("Само студенти могат да премахват отметки за прочетено.");
        }

        Material material = materialRepository.findById(materialId)
                .orElseThrow(() -> new ResourceNotFoundException("Материалът с ID " + materialId + " не е намерен."));

        if (!currentUserService.isAdmin()
                && (material.isHidden()
                || !material.isEffectivelyPublished(Instant.now())
                || material.getProcessingStatus() != ProcessingStatus.PUBLISHED
                || material.getType() == MaterialType.ASSIGNMENT_TESTS)) {
            throw new ResourceNotFoundException("Материалът с ID " + materialId + " не е намерен.");
        }

        readMarkRepository.deleteByUserIdAndMaterialId(currentUser.getId(), materialId);
        auditService.append(AuditAction.READ_MARK_REMOVED, AuditEntityType.READ_MARK,
                materialId + "/" + currentUser.getId(),
                java.util.Map.of("materialId", materialId.toString(),
                        "userId", currentUser.getId().toString()),
                null);
        log.info("Material read mark removed: materialId={}, userId={}", materialId, currentUser.getId());

        team4EventPublisher.recordMaterialUnread(currentUser, material);
    }

    @Transactional(readOnly = true)
    public CourseProgressResponse getProgress(UUID courseId) {
        User currentUser = currentUserService.requireCurrentUserEntity();
        Course course = courseService.getCourseEntity(courseId);

        List<ReadMark> readMarks = readMarkRepository.findByUserIdAndCourseId(currentUser.getId(), courseId);
        long totalMaterials = materialRepository.countVisibleMaterialsByCourseId(courseId);

        long upToDateReadCount = readMarks.stream()
                .filter(rm -> rm.getMaterial() == null || rm.getVersionAtRead() >= rm.getMaterial().getCurrentVersion())
                .count();

        double progressPct = totalMaterials > 0
                ? ((double) upToDateReadCount / (double) totalMaterials) * 100.0
                : 0.0;

        List<ReadMarkResponse> dtos = readMarks.stream().map(this::mapToResponse).toList();

        return CourseProgressResponse.builder()
                .courseId(course.getId())
                .courseCode(course.getCode())
                .totalMaterials((int) totalMaterials)
                .readMaterials((int) upToDateReadCount)
                .progressPercentage(Math.round(progressPct * 10.0) / 10.0)
                .readMarks(dtos)
                .build();
    }

    @Transactional(readOnly = true)
    public CourseReadSummaryResponse getCourseReadSummary(UUID courseId) {
        AuthenticatedUser currentUser = currentUserService.requireAuthenticatedUser();
        if (currentUser.getRole() != Role.DEAN) {
            throw new AccessForbiddenException("Обобщена статистика е достъпна само за ролята DEAN.");
        }

        Course course = courseService.getCourseEntity(courseId);
        return new CourseReadSummaryResponse(
                course.getId(),
                course.getCode(),
                readMarkRepository.getMaterialReadSummariesByCourseId(courseId, Role.STUDENT));
    }

    public ReadMarkResponse mapToResponse(ReadMark readMark) {
        boolean hasNewVersion = false;
        if (readMark.getMaterial() != null) {
            hasNewVersion = readMark.getVersionAtRead() < readMark.getMaterial().getCurrentVersion();
        }

        return ReadMarkResponse.builder()
                .id(readMark.getId())
                .userId(readMark.getUser() != null ? readMark.getUser().getId() : null)
                .materialId(readMark.getMaterial() != null ? readMark.getMaterial().getId() : null)
                .versionAtRead(readMark.getVersionAtRead())
                .hasNewVersion(hasNewVersion)
                .readAt(readMark.getReadAt())
                .build();
    }
}
