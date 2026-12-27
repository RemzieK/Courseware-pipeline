package bg.tu.unicloud.service;

import bg.tu.unicloud.dto.*;
import bg.tu.unicloud.exception.AccessForbiddenException;
import bg.tu.unicloud.exception.BadRequestException;
import bg.tu.unicloud.exception.ConflictException;
import bg.tu.unicloud.exception.ResourceNotFoundException;
import bg.tu.unicloud.integration.Team3NotificationPublisher;
import bg.tu.unicloud.integration.Team4EventPublisher;
import bg.tu.unicloud.model.*;
import bg.tu.unicloud.observability.MaterialTrafficMetrics;
import bg.tu.unicloud.repository.MaterialRepository;
import bg.tu.unicloud.repository.MaterialVersionRepository;
import bg.tu.unicloud.repository.TagRepository;
import bg.tu.unicloud.security.AuthenticatedUser;
import bg.tu.unicloud.security.CurrentUserService;
import bg.tu.unicloud.storage.FileValidationService;
import bg.tu.unicloud.storage.PresignedDownload;
import bg.tu.unicloud.storage.StorageService;
import bg.tu.unicloud.storage.StoredFile;
import lombok.Builder;
import lombok.RequiredArgsConstructor;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.*;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;

@Slf4j
@Service
@RequiredArgsConstructor
public class MaterialService {

    private final MaterialRepository materialRepository;
    private final MaterialVersionRepository materialVersionRepository;
    private final TagRepository tagRepository;
    private final LessonService lessonService;
    private final CourseService courseService;
    private final CurrentUserService currentUserService;
    private final StorageService storageService;
    private final FileValidationService fileValidationService;
    private final StorageQuotaService storageQuotaService;
    private final Team4EventPublisher team4EventPublisher;
    private final Team3NotificationPublisher team3NotificationPublisher;
    private final MaterialTrafficMetrics materialTrafficMetrics;
    private final AuditService auditService;

    @Value
    @Builder
    public static class DownloadFileResult {
        boolean redirect;
        String redirectUrl;
        Instant expiresAt;
        Resource resource;
        MaterialVersion materialVersion;
    }

    @Transactional(readOnly = true)
    public List<MaterialResponse> getMaterialsByLesson(UUID lessonId) {
        Lesson lesson = lessonService.getLessonEntity(lessonId);
        courseService.checkStudentCourseAccess(lesson.getModule().getCourse());
        boolean canSeeHidden = canViewHidden(lesson.getModule().getCourse());

        List<Material> materials = canSeeHidden
                ? materialRepository.findByLessonId(lessonId)
                : materialRepository.findByLessonIdAndHiddenFalse(lessonId).stream()
                        .filter(m -> !isRestrictedFromStudents(m))
                        .toList();

        return materials.stream().map(this::mapToResponse).toList();
    }

    @Transactional
    public MaterialResponse getMaterialById(UUID materialId) {
        Material material = materialRepository.findByIdWithDetails(materialId)
                .orElseThrow(() -> new ResourceNotFoundException("Материалът с ID " + materialId + " не е намерен."));

        courseService.checkStudentCourseAccess(material.getLesson().getModule().getCourse());
        if (isRestrictedFromStudents(material) && !canViewHidden(material.getLesson().getModule().getCourse())) {
            throw new ResourceNotFoundException("Материалът с ID " + materialId + " не е намерен.");
        }

        // Only authenticated callers get a "viewed" event for Team 4 (docs/API_CONTRACTS.md §5.1) -
        // this endpoint stays open to anonymous/public traffic, which has no identity to pseudonymize.
        currentUserService.getCurrentUserEntity()
                .ifPresent(user -> team4EventPublisher.recordMaterialViewed(user, material));

        return mapToResponse(material);
    }

    @Transactional
    public MaterialResponse createMaterial(UUID lessonId, MaterialCreateRequest request) {
        return createMaterial(lessonId, request, null);
    }

    @Transactional
    public MaterialResponse createMaterial(UUID lessonId, MaterialCreateRequest request, MultipartFile file) {
        Lesson lesson = lessonService.getLessonEntity(lessonId);
        Course course = lesson.getModule().getCourse();
        courseService.checkCourseOwnership(course);

        MaterialVisibility visibility = request.getVisibilityStatus() != null
                ? request.getVisibilityStatus()
                : (Boolean.TRUE.equals(request.getHidden()) ? MaterialVisibility.DRAFT : MaterialVisibility.PUBLISHED);
        validateVisibility(visibility, request.getPublishAt());

        if (file != null && !file.isEmpty()) {
            storageQuotaService.validateUpload(course, file.getOriginalFilename(), file.getSize());
            fileValidationService.validateFile(file);
        } else if (request.getFileUrl() != null && !request.getFileUrl().isBlank()) {
            Long fileSize = request.getFileSizeBytes();
            if (fileSize == null || fileSize <= 0) {
                throw new BadRequestException("Размерът на файла е задължителен при URL-базирано качване.");
            }
            storageQuotaService.validateUpload(course, request.getFileName(), fileSize);
        }

        Set<Tag> tags = resolveTags(request.getTags());

        Material material = Material.builder()
                .lesson(lesson)
                .type(request.getType())
                .title(request.getTitle().trim())
                .description(request.getDescription())
                .videoUrl(request.getVideoUrl())
                .currentVersion(1)
                .hidden(visibility != MaterialVisibility.PUBLISHED)
                .visibilityStatus(visibility)
                .publishAt(request.getPublishAt())
                .tags(tags)
                .build();

        Material saved = materialRepository.save(material);
        User uploader = currentUserService.requireCurrentUserEntity();

        if (file != null && !file.isEmpty()) {
            String subDir = "materials/" + saved.getId() + "/v1";
            StoredFile stored = storageService.store(file, subDir);

            MaterialVersion version = MaterialVersion.builder()
                    .material(saved)
                    .versionNumber(1)
                    .fileUrl("/api/v1/materials/" + saved.getId() + "/file?version=1")
                    .fileName(stored.getFileName())
                    .mimeType(stored.getMimeType())
                    .fileSizeBytes(stored.getFileSizeBytes())
                    .fileHash(stored.getFileHash())
                    .storagePath(stored.getStoragePath())
                    .uploadedBy(uploader)
                    .build();
            MaterialVersion savedVersion = materialVersionRepository.save(version);
            saved.getVersions().add(savedVersion);
            auditService.append(AuditAction.VERSION_UPLOADED, AuditEntityType.MATERIAL_VERSION,
                    saved.getId() + "/v" + savedVersion.getVersionNumber(),
                    Map.of("materialId", saved.getId().toString(), "version", savedVersion.getVersionNumber(),
                            "fileName", savedVersion.getFileName()),
                    savedVersion.getFileHash());

            saved.setProcessingStatus(ProcessingStatus.PROCESSING);
        } else if (request.getFileUrl() != null && !request.getFileUrl().isBlank()) {
            MaterialVersion version = MaterialVersion.builder()
                    .material(saved)
                    .versionNumber(1)
                    .fileUrl(request.getFileUrl().trim())
                    .fileName(request.getFileName() != null ? request.getFileName() : "file")
                    .mimeType(request.getMimeType() != null ? request.getMimeType() : "application/octet-stream")
                    .fileSizeBytes(request.getFileSizeBytes() != null ? request.getFileSizeBytes() : 0L)
                    .fileHash(request.getFileHash())
                    .uploadedBy(uploader)
                    .build();
            MaterialVersion savedVersion = materialVersionRepository.save(version);
            saved.getVersions().add(savedVersion);
            auditService.append(AuditAction.VERSION_UPLOADED, AuditEntityType.MATERIAL_VERSION,
                    saved.getId() + "/v" + savedVersion.getVersionNumber(),
                    Map.of("materialId", saved.getId().toString(), "version", savedVersion.getVersionNumber(),
                            "fileName", savedVersion.getFileName()),
                    savedVersion.getFileHash());
            saved.setProcessingStatus(ProcessingStatus.PROCESSING);
        }

        materialRepository.save(saved);
        log.info("Material created: id={}, lessonId={}, type={}, processingStatus={}",
                saved.getId(), lessonId, saved.getType(), saved.getProcessingStatus());

        // "Published" to students (docs/API_CONTRACTS.md §5.4) requires both visibility
        // (not hidden) and a finished, successful processing pass (UC-74).
        if (isEffectivelyPublished(saved) && saved.getProcessingStatus() == ProcessingStatus.PUBLISHED) {
            auditService.append(AuditAction.PUBLISHED, AuditEntityType.MATERIAL, saved.getId().toString(),
                    Map.of("visibility", saved.getVisibilityStatus().name()), null);
            team4EventPublisher.recordMaterialPublished(saved);
            team3NotificationPublisher.recordAssignmentChanged(saved);
        }

        return mapToResponse(saved);
    }

    @Transactional
    public void recordProcessingResult(UUID materialId, MaterialProcessingResultRequest request) {
        Material material = materialRepository.findByIdForUpdate(materialId)
                .orElseThrow(() -> new ResourceNotFoundException("Материалът с ID " + materialId + " не е намерен."));

        if (request.getStatus() != ProcessingStatus.PUBLISHED && request.getStatus() != ProcessingStatus.REJECTED) {
            throw new BadRequestException("Резултатът трябва да е PUBLISHED или REJECTED.");
        }
        if (request.getStatus() == ProcessingStatus.REJECTED
                && (request.getError() == null || request.getError().isBlank())) {
            throw new BadRequestException("Причината за отхвърляне е задължителна.");
        }
        if (request.getStatus() == ProcessingStatus.PUBLISHED
                && request.getError() != null && !request.getError().isBlank()) {
            throw new BadRequestException("Успешната обработка не трябва да съдържа грешка.");
        }

        int versionNumber = request.getVersionNumber();
        if (material.getCurrentVersion() != versionNumber) {
            throw new ConflictException("Резултатът се отнася до стара версия на материала.");
        }
        MaterialVersion version = materialVersionRepository.findByMaterialIdAndVersionNumber(materialId, versionNumber)
                .orElseThrow(() -> new ResourceNotFoundException("Версията на материала не е намерена."));

        if (material.getProcessingStatus() == ProcessingStatus.PUBLISHED
                || material.getProcessingStatus() == ProcessingStatus.REJECTED) {
            if (isSameProcessingResult(material, version, request)) {
                return;
            }
            throw new ConflictException("За тази версия вече е записан различен резултат.");
        }
        if (material.getProcessingStatus() != ProcessingStatus.PROCESSING) {
            throw new ConflictException("Материалът не е в състояние за приключване на обработката.");
        }

        version.setPageCount(request.getPageCount());
        version.setDurationSeconds(request.getDurationSeconds());
        materialVersionRepository.save(version);

        material.setProcessingStatus(request.getStatus());
        material.setExtractedText(request.getExtractedText());
        material.setProcessingError(request.getStatus() == ProcessingStatus.REJECTED ? request.getError() : null);
        materialRepository.save(material);

        if (request.getStatus() == ProcessingStatus.REJECTED) {
            log.warn("UC-67: material processing rejected for materialId={}, version={}: {}",
                    materialId, versionNumber, request.getError());
        } else if (isEffectivelyPublished(material)) {
            team4EventPublisher.recordMaterialPublished(material);
            team3NotificationPublisher.recordAssignmentChanged(material);
        }
    }

    private boolean isSameProcessingResult(Material material, MaterialVersion version,
            MaterialProcessingResultRequest request) {
        String error = request.getStatus() == ProcessingStatus.REJECTED ? request.getError() : null;
        return material.getProcessingStatus() == request.getStatus()
                && Objects.equals(material.getExtractedText(), request.getExtractedText())
                && Objects.equals(material.getProcessingError(), error)
                && Objects.equals(version.getPageCount(), request.getPageCount())
                && Objects.equals(version.getDurationSeconds(), request.getDurationSeconds());
    }

    @Transactional
    public MaterialResponse updateMaterial(UUID materialId, MaterialUpdateRequest request) {
        Material material = getMaterialEntity(materialId);
        courseService.checkCourseOwnership(material.getLesson().getModule().getCourse());
        MaterialVisibility oldVisibility = material.getVisibilityStatus();
        boolean oldHidden = material.isHidden();

        if (request.getVisibilityStatus() != null && request.getPublishAt() == null
                && request.getVisibilityStatus() == MaterialVisibility.SCHEDULED) {
            throw new BadRequestException("publishAt е задължителна дата за статус SCHEDULED.");
        }
        if (request.getVisibilityStatus() != null) {
            Instant publishAt = request.getPublishAt() != null
                    ? request.getPublishAt()
                    : material.getPublishAt();
            validateVisibility(request.getVisibilityStatus(), publishAt);
        }

        if (request.getTitle() != null && !request.getTitle().isBlank()) {
            material.setTitle(request.getTitle().trim());
        }
        if (request.getDescription() != null) {
            material.setDescription(request.getDescription());
        }
        if (request.getVideoUrl() != null) {
            material.setVideoUrl(request.getVideoUrl());
        }
        boolean wasHidden = material.isHidden();
        if (request.getHidden() != null) {
            material.setHidden(request.getHidden());
            if (request.getVisibilityStatus() == null) {
                material.setVisibilityStatus(request.getHidden()
                        ? MaterialVisibility.DRAFT
                        : MaterialVisibility.PUBLISHED);
            }
        }
        if (request.getVisibilityStatus() != null) {
            material.setVisibilityStatus(request.getVisibilityStatus());
            material.setHidden(request.getVisibilityStatus() != MaterialVisibility.PUBLISHED);
        }
        if (request.getPublishAt() != null) {
            material.setPublishAt(request.getPublishAt());
        } else if (request.getVisibilityStatus() != null
                && request.getVisibilityStatus() != MaterialVisibility.SCHEDULED) {
            material.setPublishAt(null);
        }
        if (request.getTags() != null) {
            material.setTags(resolveTags(request.getTags()));
        }

        Material updated = materialRepository.save(material);
        log.info("Material updated: id={}", updated.getId());

        if (oldVisibility != updated.getVisibilityStatus()
                || oldHidden != updated.isHidden()) {
            AuditAction action = updated.getVisibilityStatus() == MaterialVisibility.PUBLISHED
                    ? AuditAction.PUBLISHED
                    : (updated.isHidden() ? AuditAction.HIDDEN : AuditAction.VISIBILITY_CHANGED);
            auditService.append(action, AuditEntityType.MATERIAL, updated.getId().toString(),
                    Map.of("oldVisibility", oldVisibility.name(),
                            "newVisibility", updated.getVisibilityStatus().name(),
                            "oldHidden", oldHidden,
                            "newHidden", updated.isHidden()),
                    null);
        }

        // Transition from hidden -> visible is also a "publish" (docs/API_CONTRACTS.md §5.4),
        // but only once UC-74 processing has actually finished successfully.
        if (wasHidden && isEffectivelyPublished(updated)
                && updated.getProcessingStatus() == ProcessingStatus.PUBLISHED) {
            team4EventPublisher.recordMaterialPublished(updated);
            team3NotificationPublisher.recordAssignmentChanged(updated);
        }

        return mapToResponse(updated);
    }

    @Transactional
    public MaterialVersionResponse addVersion(UUID materialId, MaterialVersionCreateRequest request) {
        Material material = materialRepository.findByIdForUpdate(materialId)
            .orElseThrow(() -> new ResourceNotFoundException("Материалът с ID " + materialId + " не е намерен."));
        Course course = material.getLesson().getModule().getCourse();
        courseService.checkCourseOwnership(course);
        storageQuotaService.validateUpload(course, request.getFileName(), request.getFileSizeBytes());

        User uploader = currentUserService.requireCurrentUserEntity();
        int newVersionNumber = material.getCurrentVersion() + 1;
        material.setCurrentVersion(newVersionNumber);

        MaterialVersion version = MaterialVersion.builder()
                .material(material)
                .versionNumber(newVersionNumber)
                .fileUrl(request.getFileUrl().trim())
                .fileName(request.getFileName().trim())
                .mimeType(request.getMimeType().trim())
                .fileSizeBytes(request.getFileSizeBytes())
                .fileHash(request.getFileHash())
                .uploadedBy(uploader)
                .build();

        MaterialVersion saved = materialVersionRepository.save(version);
        auditService.append(AuditAction.VERSION_UPLOADED, AuditEntityType.MATERIAL_VERSION,
                materialId + "/v" + saved.getVersionNumber(),
                Map.of("materialId", materialId.toString(), "version", saved.getVersionNumber(),
                        "fileName", saved.getFileName()),
                saved.getFileHash());
        material.getVersions().add(0, saved);
        material.setProcessingStatus(ProcessingStatus.PROCESSING);
        material.setExtractedText(null);
        material.setProcessingError(null);
        materialRepository.save(material);

        log.info("Material version added: materialId={}, version={}", materialId, newVersionNumber);
        return mapToVersionResponse(saved);
    }

    @Transactional
    public MaterialVersionResponse addVersion(UUID materialId, MultipartFile file) {
        Material material = materialRepository.findByIdForUpdate(materialId)
            .orElseThrow(() -> new ResourceNotFoundException("Материалът с ID " + materialId + " не е намерен."));
        Course course = material.getLesson().getModule().getCourse();
        courseService.checkCourseOwnership(course);

        storageQuotaService.validateUpload(course, file.getOriginalFilename(), file.getSize());
        fileValidationService.validateFile(file);

        User uploader = currentUserService.requireCurrentUserEntity();
        int newVersionNumber = material.getCurrentVersion() + 1;
        material.setCurrentVersion(newVersionNumber);

        String subDir = "materials/" + materialId + "/v" + newVersionNumber;
        StoredFile stored = storageService.store(file, subDir);

        MaterialVersion version = MaterialVersion.builder()
                .material(material)
                .versionNumber(newVersionNumber)
                .fileUrl("/api/v1/materials/" + materialId + "/file?version=" + newVersionNumber)
                .fileName(stored.getFileName())
                .mimeType(stored.getMimeType())
                .fileSizeBytes(stored.getFileSizeBytes())
                .fileHash(stored.getFileHash())
                .storagePath(stored.getStoragePath())
                .uploadedBy(uploader)
                .build();

        MaterialVersion saved = materialVersionRepository.save(version);
        auditService.append(AuditAction.VERSION_UPLOADED, AuditEntityType.MATERIAL_VERSION,
                materialId + "/v" + saved.getVersionNumber(),
                Map.of("materialId", materialId.toString(), "version", saved.getVersionNumber(),
                        "fileName", saved.getFileName()),
                saved.getFileHash());
        material.getVersions().add(0, saved);

        material.setProcessingStatus(ProcessingStatus.PROCESSING);
        material.setExtractedText(null);
        material.setProcessingError(null);
        materialRepository.save(material);

        log.info("Material version added via multipart: materialId={}, version={}, processingStatus={}",
                materialId, newVersionNumber, material.getProcessingStatus());
        return mapToVersionResponse(saved);
    }

    @Transactional(readOnly = true)
    public PresignedUploadResponse createPresignedUpload(UUID materialId, PresignedUploadRequest request) {
        Material material = getMaterialEntity(materialId);
        Course course = material.getLesson().getModule().getCourse();
        courseService.checkCourseOwnership(course);

        String fileName = sanitizeFileName(request.getFileName());
        String expectedMimeType = fileValidationService.resolveMimeType(fileName);
        String mimeType = request.getMimeType().trim();
        if (!expectedMimeType.equalsIgnoreCase(mimeType)) {
            throw new BadRequestException("MIME типът не съвпада с разширението на файла.");
        }
        storageQuotaService.validateUpload(course, fileName,
                request.getFileSizeBytes() != null ? request.getFileSizeBytes() : 0L);

        int versionNumber = nextFileVersion(material);
        String objectKey = "materials/" + materialId + "/v" + versionNumber + "/"
                + UUID.randomUUID() + "_" + fileName;
        var signedUpload = storageService.presignUpload(objectKey, mimeType)
                .orElseThrow(() -> new BadRequestException("Подписаното качване изисква S3-съвместимо хранилище."));
        return new PresignedUploadResponse(objectKey, signedUpload.url(), signedUpload.expiresAt());
    }

    @Transactional
    public MaterialVersionResponse completePresignedUpload(UUID materialId, CompleteUploadRequest request) {
        Material material = materialRepository.findByIdForUpdate(materialId)
            .orElseThrow(() -> new ResourceNotFoundException("Материалът с ID " + materialId + " не е намерен."));
        Course course = material.getLesson().getModule().getCourse();
        courseService.checkCourseOwnership(course);

        String fileName = sanitizeFileName(request.getFileName());
        String mimeType = request.getMimeType().trim();
        if (!fileValidationService.resolveMimeType(fileName).equalsIgnoreCase(mimeType)) {
            throw new BadRequestException("MIME типът не съвпада с разширението на файла.");
        }

        int versionNumber = nextFileVersion(material);
        String keyPrefix = "materials/" + materialId + "/v" + versionNumber + "/";
        String key = request.getObjectKey();
        if (key == null || !key.startsWith(keyPrefix)
                || !key.substring(keyPrefix.length()).matches(
                        "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}_[a-zA-Z0-9._-]+")
                || !key.endsWith("_" + fileName)) {
            throw new BadRequestException("Ключът на файла не е валиден за този материал и версия.");
        }

        StoredFile stored = storageService.inspectUploaded(key, fileName)
                .orElseThrow(() -> new BadRequestException("Потвърждаването изисква S3-съвместимо хранилище."));
        if (stored.getFileSizeBytes() <= 0) {
            throw new BadRequestException("Размерът на качения файл е невалиден.");
        }
        if (!mimeType.equalsIgnoreCase(stored.getMimeType())) {
            throw new BadRequestException("MIME типът на качения обект не съвпада със заявения.");
        }

        storageQuotaService.validateUpload(course, fileName, stored.getFileSizeBytes());

        try (InputStream input = storageService.loadAsResource(key).getInputStream()) {
            fileValidationService.validateFile(fileName, stored.getFileSizeBytes(), input);
        } catch (IOException e) {
            throw new IllegalStateException("Неуспешна проверка на качения файл.", e);
        }

        User uploader = currentUserService.requireCurrentUserEntity();
        MaterialVersion version = MaterialVersion.builder()
                .material(material)
                .versionNumber(versionNumber)
                .fileUrl("/api/v1/materials/" + materialId + "/file?version=" + versionNumber)
                .fileName(stored.getFileName())
                .mimeType(stored.getMimeType())
                .fileSizeBytes(stored.getFileSizeBytes())
                .fileHash(stored.getFileHash())
                .storagePath(stored.getStoragePath())
                .uploadedBy(uploader)
                .build();
        MaterialVersion saved = materialVersionRepository.save(version);
        auditService.append(AuditAction.VERSION_UPLOADED, AuditEntityType.MATERIAL_VERSION,
                materialId + "/v" + saved.getVersionNumber(),
                Map.of("materialId", materialId.toString(), "version", saved.getVersionNumber(),
                        "fileName", saved.getFileName()),
                saved.getFileHash());
        material.getVersions().add(0, saved);
        material.setCurrentVersion(versionNumber);
        material.setProcessingStatus(ProcessingStatus.PROCESSING);
        material.setExtractedText(null);
        material.setProcessingError(null);
        materialRepository.save(material);

        return mapToVersionResponse(saved);
    }

    private int nextFileVersion(Material material) {
        return materialVersionRepository.findByMaterialIdAndVersionNumber(material.getId(), material.getCurrentVersion())
                .isPresent() ? material.getCurrentVersion() + 1 : material.getCurrentVersion();
    }

    private static String sanitizeFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            throw new BadRequestException("Името на файла е задължително.");
        }
        String basename = fileName.replace('\\', '/');
        basename = basename.substring(basename.lastIndexOf('/') + 1);
        String sanitized = basename.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (sanitized.isBlank() || sanitized.equals(".") || sanitized.equals("..")) {
            throw new BadRequestException("Името на файла е невалидно.");
        }
        return sanitized;
    }

    @Transactional(readOnly = true)
    public List<MaterialVersionResponse> getVersions(UUID materialId) {
        Material material = getMaterialEntity(materialId);
        courseService.checkStudentCourseAccess(material.getLesson().getModule().getCourse());
        if (isRestrictedFromStudents(material) && !canViewHidden(material.getLesson().getModule().getCourse())) {
            throw new ResourceNotFoundException("Материалът с ID " + materialId + " не е намерен.");
        }

        List<MaterialVersion> versions = materialVersionRepository.findByMaterialIdOrderByVersionNumberDesc(materialId);
        return versions.stream().map(this::mapToVersionResponse).toList();
    }

    @Transactional(readOnly = true)
    public MaterialVersionResponse getFileMetadata(UUID materialId, Integer version) {
        Material material = getMaterialEntity(materialId);
        courseService.checkStudentCourseAccess(material.getLesson().getModule().getCourse());

        Optional<AuthenticatedUser> authUserOpt = currentUserService.getAuthenticatedUser();
        boolean serviceAssignmentAccess = false;
        if (authUserOpt.isPresent()) {
            AuthenticatedUser authUser = authUserOpt.get();
            if (authUser.getRole() == Role.SERVICE) {
                // Strict check: SERVICE role can only access ASSIGNMENT / ASSIGNMENT_TESTS files
                // (UC-76: Team 3 also fetches the hidden test data archive for a task).
                if (!isAssignmentFamily(material.getType())) {
                    throw new AccessForbiddenException("Служебният акаунт има достъп само до файлове на материали от тип ASSIGNMENT или ASSIGNMENT_TESTS.");
                }
                serviceAssignmentAccess = true;
            }
        }

        if (!serviceAssignmentAccess && isRestrictedFromStudents(material)
                && !canViewHidden(material.getLesson().getModule().getCourse())) {
            throw new ResourceNotFoundException("Материалът с ID " + materialId + " не е намерен.");
        }

        int targetVersion = version != null ? version : material.getCurrentVersion();
        MaterialVersion materialVersion = materialVersionRepository.findByMaterialIdAndVersionNumber(materialId, targetVersion)
                .orElseThrow(() -> new ResourceNotFoundException("Версия " + targetVersion + " на материала не е намерена."));

        return mapToVersionResponse(materialVersion);
    }

    @Transactional(readOnly = true)
    public DownloadFileResult downloadFile(UUID materialId, Integer version) {
        Material material = getMaterialEntity(materialId);
        courseService.checkStudentCourseAccess(material.getLesson().getModule().getCourse());

        Optional<AuthenticatedUser> authUserOpt = currentUserService.getAuthenticatedUser();
        boolean serviceAssignmentAccess = false;
        if (authUserOpt.isPresent()) {
            AuthenticatedUser authUser = authUserOpt.get();
            if (authUser.getRole() == Role.SERVICE) {
                // Strict check: SERVICE role can only access ASSIGNMENT / ASSIGNMENT_TESTS files
                // (UC-76: Team 3 also fetches the hidden test data archive for a task).
                if (!isAssignmentFamily(material.getType())) {
                    throw new AccessForbiddenException("Служебният акаунт има достъп само до файлове на материали от тип ASSIGNMENT или ASSIGNMENT_TESTS.");
                }
                serviceAssignmentAccess = true;
            }
        }

        if (!serviceAssignmentAccess && isRestrictedFromStudents(material)
                && !canViewHidden(material.getLesson().getModule().getCourse())) {
            throw new ResourceNotFoundException("Материалът с ID " + materialId + " не е намерен.");
        }

        int targetVersion = version != null ? version : material.getCurrentVersion();
        MaterialVersion materialVersion = materialVersionRepository.findByMaterialIdAndVersionNumber(materialId, targetVersion)
                .orElseThrow(() -> new ResourceNotFoundException("Версия " + targetVersion + " на материала не е намерена."));

        String path = materialVersion.getStoragePath() != null
                ? materialVersion.getStoragePath()
                : null;
        if (path == null || path.isBlank()) {
            throw new ResourceNotFoundException("Файлът няма достъпно съхранение в обектното хранилище.");
        }

        // UC-108 (docs/FINOPS.md §4): "cacheable" here means publicly servable by policy
        // (published, not hidden/draft/exam) - exactly the population that's SUPPOSED to be
        // offloadable to the CDN, regardless of whatever Cache-Control header this particular
        // response ends up carrying. Recorded only once we know the download will actually
        // succeed, so a 404 never counts as served traffic.
        materialTrafficMetrics.recordDownload(
                material.getType(), !isRestrictedFromStudents(material), materialVersion.getFileSizeBytes());

        Optional<PresignedDownload> downloadUrl = storageService.presignDownload(path);
        if (downloadUrl.isPresent()) {
            return DownloadFileResult.builder()
                    .redirect(true)
                    .redirectUrl(downloadUrl.get().url())
                    .expiresAt(downloadUrl.get().expiresAt())
                    .materialVersion(materialVersion)
                    .build();
        }

        Resource resource = storageService.loadAsResource(path);

        return DownloadFileResult.builder()
                .redirect(false)
                .resource(resource)
                .materialVersion(materialVersion)
                .build();
    }

    @Transactional(readOnly = true)
    public Material getMaterialEntity(UUID materialId) {
        return materialRepository.findById(materialId)
                .orElseThrow(() -> new ResourceNotFoundException("Материалът с ID " + materialId + " не е намерен."));
    }

    /**
     * UC-74/UC-76: a material is restricted from ordinary students if it's explicitly hidden,
     * its file hasn't successfully finished processing yet (still UPLOADED/PROCESSING, or
     * REJECTED), or it's an ASSIGNMENT_TESTS archive - which is always hidden from students by
     * type, regardless of the {@code hidden} flag. Privileged roles bypass this the same way
     * they bypass {@code hidden}.
     */
    private boolean isRestrictedFromStudents(Material material) {
        return material.isHidden()
                || !isEffectivelyPublished(material)
                || material.getProcessingStatus() != ProcessingStatus.PUBLISHED
                || material.getType() == MaterialType.ASSIGNMENT_TESTS;
    }

    private boolean isEffectivelyPublished(Material material) {
        return material.isEffectivelyPublished(Instant.now())
                && material.getType() != MaterialType.ASSIGNMENT_TESTS;
    }

    private void validateVisibility(MaterialVisibility visibility, Instant publishAt) {
        if (visibility == MaterialVisibility.SCHEDULED) {
            if (publishAt == null) {
                throw new BadRequestException("publishAt е задължителна дата за статус SCHEDULED.");
            }
            if (!publishAt.isAfter(Instant.now())) {
                throw new BadRequestException("publishAt трябва да е бъдеща дата.");
            }
        }
    }

    /** UC-76: Team 3's SERVICE token may read/download ASSIGNMENT and ASSIGNMENT_TESTS content only. */
    private static boolean isAssignmentFamily(MaterialType type) {
        return type == MaterialType.ASSIGNMENT || type == MaterialType.ASSIGNMENT_TESTS;
    }

    private boolean canViewHidden(Course course) {
        if (currentUserService.isAdmin()) {
            return true;
        }
        Optional<AuthenticatedUser> authUser = currentUserService.getAuthenticatedUser();
        if (authUser.isPresent()) {
            Role role = authUser.get().getRole();
            if (role == Role.TEACHER) {
                return course.getTeacher().getId().equals(authUser.get().getId());
            }
            if (role == Role.DEAN || role == Role.INSPECTOR) {
                return true;
            }
        }
        return false;
    }

    private Set<Tag> resolveTags(List<String> tagNames) {
        if (tagNames == null || tagNames.isEmpty()) {
            return new HashSet<>();
        }
        Set<Tag> tags = new HashSet<>();
        for (String rawName : tagNames) {
            if (rawName == null || rawName.isBlank()) continue;
            String normalized = rawName.trim().toLowerCase();
            Tag tag = tagRepository.findByName(normalized)
                    .orElseGet(() -> tagRepository.save(Tag.builder().name(normalized).build()));
            tags.add(tag);
        }
        return tags;
    }

    public MaterialResponse mapToResponse(Material material) {
        List<String> tags = material.getTags() != null
                ? material.getTags().stream().map(Tag::getName).sorted().toList()
                : Collections.emptyList();

        Course course = material.getLesson() != null && material.getLesson().getModule() != null
                ? material.getLesson().getModule().getCourse() : null;

        String fileUrl = null;
        if (material.getVersions() != null && !material.getVersions().isEmpty()) {
            fileUrl = material.getVersions().stream()
                    .filter(v -> v.getVersionNumber() == material.getCurrentVersion())
                    .findFirst()
                    .map(v -> "/api/v1/materials/" + material.getId() + "/file?version=" + v.getVersionNumber())
                    .orElse("/api/v1/materials/" + material.getId() + "/file");
        }

        return MaterialResponse.builder()
                .id(material.getId())
                .lessonId(material.getLesson() != null ? material.getLesson().getId() : null)
                .courseOfferingId(course != null ? course.getExternalCourseOfferingId() : null)
                .courseCode(course != null ? course.getCode() : null)
                .type(material.getType())
                .title(material.getTitle())
                .description(material.getDescription())
                .tags(tags)
                .currentVersion(material.getCurrentVersion())
                .fileUrl(fileUrl)
                .videoUrl(material.getVideoUrl())
                .hidden(material.isHidden())
                .visibilityStatus(material.getVisibilityStatus())
                .extractedText(material.getExtractedText())
                .publishAt(material.getPublishAt())
                .updatedAt(material.getUpdatedAt())
                .processingStatus(material.getProcessingStatus())
                .processingError(material.getProcessingError())
                .build();
    }

    public MaterialVersionResponse mapToVersionResponse(MaterialVersion version) {
        return MaterialVersionResponse.builder()
                .id(version.getId())
                .materialId(version.getMaterial() != null ? version.getMaterial().getId() : null)
                .versionNumber(version.getVersionNumber())
                .fileUrl(version.getMaterial() != null
                        ? "/api/v1/materials/" + version.getMaterial().getId()
                                + "/file?version=" + version.getVersionNumber()
                        : null)
                .fileName(version.getFileName())
                .mimeType(version.getMimeType())
                .fileSizeBytes(version.getFileSizeBytes())
                .fileHash(version.getFileHash())
                .uploadedById(version.getUploadedBy() != null ? version.getUploadedBy().getId() : null)
                .uploadedByName(version.getUploadedBy() != null ? version.getUploadedBy().getFullName() : null)
                .uploadedAt(version.getUploadedAt())
                .pageCount(version.getPageCount())
                .durationSeconds(version.getDurationSeconds())
                .build();
    }
}
