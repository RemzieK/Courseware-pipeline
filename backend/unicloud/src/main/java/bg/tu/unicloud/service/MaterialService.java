package bg.tu.unicloud.service;

import bg.tu.unicloud.dto.*;
import bg.tu.unicloud.exception.AccessForbiddenException;
import bg.tu.unicloud.exception.BadRequestException;
import bg.tu.unicloud.exception.ResourceNotFoundException;
import bg.tu.unicloud.integration.Team4EventPublisher;
import bg.tu.unicloud.model.*;
import bg.tu.unicloud.repository.MaterialRepository;
import bg.tu.unicloud.repository.MaterialVersionRepository;
import bg.tu.unicloud.repository.TagRepository;
import bg.tu.unicloud.security.AuthenticatedUser;
import bg.tu.unicloud.security.CurrentUserService;
import bg.tu.unicloud.storage.FileValidationService;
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
    private final Team4EventPublisher team4EventPublisher;
    private final MaterialProcessingService materialProcessingService;

    @Value
    @Builder
    public static class DownloadFileResult {
        boolean redirect;
        String redirectUrl;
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
        courseService.checkCourseOwnership(lesson.getModule().getCourse());

        if (file != null && !file.isEmpty()) {
            fileValidationService.validateFile(file);
        }

        Set<Tag> tags = resolveTags(request.getTags());

        Material material = Material.builder()
                .lesson(lesson)
                .type(request.getType())
                .title(request.getTitle().trim())
                .description(request.getDescription())
                .videoUrl(request.getVideoUrl())
                .currentVersion(1)
                .hidden(Boolean.TRUE.equals(request.getHidden()))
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
            materialVersionRepository.save(version);
            saved.getVersions().add(version);

            // UC-74: extract text/metadata from the just-stored file before deciding whether
            // this material is actually publishable.
            saved.setProcessingStatus(ProcessingStatus.UPLOADED);
            applyProcessingResult(saved, version, materialProcessingService.process(version));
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
            materialVersionRepository.save(version);
            saved.getVersions().add(version);
        }

        materialRepository.save(saved);
        log.info("Material created: id={}, lessonId={}, type={}, processingStatus={}",
                saved.getId(), lessonId, saved.getType(), saved.getProcessingStatus());

        // "Published" to students (docs/API_CONTRACTS.md §5.4) requires both visibility
        // (not hidden) and a finished, successful processing pass (UC-74).
        if (!saved.isHidden() && saved.getProcessingStatus() == ProcessingStatus.PUBLISHED) {
            team4EventPublisher.recordMaterialPublished(saved);
        }

        return mapToResponse(saved);
    }

    /**
     * UC-74: applies a {@link MaterialProcessingService.ProcessingResult} to the material/version
     * pair it was computed for and persists the version's extracted stats.
     */
    private void applyProcessingResult(Material material, MaterialVersion version,
            MaterialProcessingService.ProcessingResult result) {
        version.setPageCount(result.getPageCount());
        version.setDurationSeconds(result.getDurationSeconds());
        materialVersionRepository.save(version);

        material.setProcessingStatus(result.getStatus());
        material.setExtractedText(result.getExtractedText());
        material.setProcessingError(result.getError());

        if (result.getStatus() == ProcessingStatus.REJECTED) {
            log.warn("UC-74: material processing rejected for materialId={}, versionId={}: {}",
                    material.getId(), version.getId(), result.getError());
        }
    }

    @Transactional
    public MaterialResponse updateMaterial(UUID materialId, MaterialUpdateRequest request) {
        Material material = getMaterialEntity(materialId);
        courseService.checkCourseOwnership(material.getLesson().getModule().getCourse());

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
        }
        if (request.getTags() != null) {
            material.setTags(resolveTags(request.getTags()));
        }

        Material updated = materialRepository.save(material);
        log.info("Material updated: id={}", updated.getId());

        // Transition from hidden -> visible is also a "publish" (docs/API_CONTRACTS.md §5.4),
        // but only once UC-74 processing has actually finished successfully.
        if (wasHidden && !updated.isHidden() && updated.getProcessingStatus() == ProcessingStatus.PUBLISHED) {
            team4EventPublisher.recordMaterialPublished(updated);
        }

        return mapToResponse(updated);
    }

    @Transactional
    public MaterialVersionResponse addVersion(UUID materialId, MaterialVersionCreateRequest request) {
        Material material = getMaterialEntity(materialId);
        courseService.checkCourseOwnership(material.getLesson().getModule().getCourse());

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
        material.getVersions().add(0, saved);
        materialRepository.save(material);

        log.info("Material version added: materialId={}, version={}", materialId, newVersionNumber);
        return mapToVersionResponse(saved);
    }

    @Transactional
    public MaterialVersionResponse addVersion(UUID materialId, MultipartFile file) {
        Material material = getMaterialEntity(materialId);
        courseService.checkCourseOwnership(material.getLesson().getModule().getCourse());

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
        material.getVersions().add(0, saved);

        // UC-74: a replacement file needs to be (re-)processed before the material counts
        // as published again - e.g. a corrupt replacement PDF must not silently keep serving
        // stale extracted text from the previous version.
        material.setProcessingStatus(ProcessingStatus.UPLOADED);
        applyProcessingResult(material, saved, materialProcessingService.process(saved));
        materialRepository.save(material);

        if (!material.isHidden() && material.getProcessingStatus() == ProcessingStatus.PUBLISHED) {
            team4EventPublisher.recordMaterialPublished(material);
        }

        log.info("Material version added via multipart: materialId={}, version={}, processingStatus={}",
                materialId, newVersionNumber, material.getProcessingStatus());
        return mapToVersionResponse(saved);
    }

    @Transactional(readOnly = true)
    public PresignedUploadResponse createPresignedUpload(UUID materialId, PresignedUploadRequest request) {
        Material material = getMaterialEntity(materialId);
        courseService.checkCourseOwnership(material.getLesson().getModule().getCourse());

        String fileName = sanitizeFileName(request.getFileName());
        String expectedMimeType = fileValidationService.resolveMimeType(fileName);
        String mimeType = request.getMimeType().trim();
        if (!expectedMimeType.equalsIgnoreCase(mimeType)) {
            throw new BadRequestException("MIME типът не съвпада с разширението на файла.");
        }

        int versionNumber = nextFileVersion(material);
        String objectKey = "materials/" + materialId + "/v" + versionNumber + "/"
                + UUID.randomUUID() + "_" + fileName;
        var signedUpload = storageService.presignUpload(objectKey, mimeType)
                .orElseThrow(() -> new BadRequestException("Подписаното качване изисква S3-съвместимо хранилище."));
        return new PresignedUploadResponse(objectKey, signedUpload.url(), signedUpload.expiresAt());
    }

    @Transactional
    public MaterialVersionResponse completePresignedUpload(UUID materialId, CompleteUploadRequest request) {
        Material material = getMaterialEntity(materialId);
        courseService.checkCourseOwnership(material.getLesson().getModule().getCourse());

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
        if (stored.getFileSizeBytes() <= 0 || stored.getFileSizeBytes() > FileValidationService.MAX_FILE_SIZE) {
            throw new BadRequestException("Размерът на качения файл е невалиден или надвишава 50 MB.");
        }
        if (!mimeType.equalsIgnoreCase(stored.getMimeType())) {
            throw new BadRequestException("MIME типът на качения обект не съвпада със заявения.");
        }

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
        material.getVersions().add(0, saved);
        material.setCurrentVersion(versionNumber);
        material.setProcessingStatus(ProcessingStatus.UPLOADED);
        applyProcessingResult(material, saved, materialProcessingService.process(saved));
        materialRepository.save(material);

        if (!material.isHidden() && material.getProcessingStatus() == ProcessingStatus.PUBLISHED) {
            team4EventPublisher.recordMaterialPublished(material);
        }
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

        if (materialVersion.getFileUrl() != null &&
                (materialVersion.getFileUrl().startsWith("http://") || materialVersion.getFileUrl().startsWith("https://"))) {
            return DownloadFileResult.builder()
                    .redirect(true)
                    .redirectUrl(materialVersion.getFileUrl())
                    .materialVersion(materialVersion)
                    .build();
        }

        String path = materialVersion.getStoragePath() != null
                ? materialVersion.getStoragePath()
                : materialVersion.getFileUrl();
        Optional<String> downloadUrl = storageService.presignDownload(path);
        if (downloadUrl.isPresent()) {
            return DownloadFileResult.builder()
                    .redirect(true)
                    .redirectUrl(downloadUrl.get())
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
                || material.getProcessingStatus() != ProcessingStatus.PUBLISHED
                || material.getType() == MaterialType.ASSIGNMENT_TESTS;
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
                    .map(MaterialVersion::getFileUrl)
                    .orElse(material.getVersions().get(0).getFileUrl());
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
                .fileUrl(version.getFileUrl())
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
