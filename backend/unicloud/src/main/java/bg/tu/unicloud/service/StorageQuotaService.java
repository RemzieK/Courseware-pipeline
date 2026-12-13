package bg.tu.unicloud.service;

import bg.tu.unicloud.dto.QuotaUsageResponse;
import bg.tu.unicloud.exception.QuotaExceededException;
import bg.tu.unicloud.model.Course;
import bg.tu.unicloud.model.User;
import bg.tu.unicloud.repository.CourseRepository;
import bg.tu.unicloud.repository.MaterialVersionRepository;
import bg.tu.unicloud.repository.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.unit.DataSize;

import java.util.Locale;
import java.util.UUID;

@Slf4j
@Service
public class StorageQuotaService {

    private final MaterialVersionRepository materialVersionRepository;
    private final CourseRepository courseRepository;
    private final UserRepository userRepository;
    private final long documentMaxBytes;
    private final long presentationMaxBytes;
    private final long videoMaxBytes;
    private final long otherMaxBytes;
    private final long teacherLimitBytes;
    private final long courseLimitBytes;

    public StorageQuotaService(
            MaterialVersionRepository materialVersionRepository,
            CourseRepository courseRepository,
            UserRepository userRepository,
            @Value("${unicloud.quota.document.max-file-size:50MB}") DataSize documentMaxSize,
            @Value("${unicloud.quota.presentation.max-file-size:50MB}") DataSize presentationMaxSize,
            @Value("${unicloud.quota.video.max-file-size:100MB}") DataSize videoMaxSize,
            @Value("${unicloud.quota.other.max-file-size:50MB}") DataSize otherMaxSize,
            @Value("${unicloud.quota.teacher.max-total-size:5GB}") DataSize teacherLimit,
            @Value("${unicloud.quota.course.max-total-size:2GB}") DataSize courseLimit) {
        this.materialVersionRepository = materialVersionRepository;
        this.courseRepository = courseRepository;
        this.userRepository = userRepository;
        this.documentMaxBytes = documentMaxSize.toBytes();
        this.presentationMaxBytes = presentationMaxSize.toBytes();
        this.videoMaxBytes = videoMaxSize.toBytes();
        this.otherMaxBytes = otherMaxSize.toBytes();
        this.teacherLimitBytes = teacherLimit.toBytes();
        this.courseLimitBytes = courseLimit.toBytes();
    }

    @Transactional
    public void validateUpload(Course course, String fileName, long fileSizeBytes) {
        if (fileSizeBytes <= 0) {
            throw new bg.tu.unicloud.exception.BadRequestException("Файлът не може да бъде празен.");
        }

        Course lockedCourse = courseRepository.findByIdForUpdate(course.getId())
                .orElseThrow(() -> new bg.tu.unicloud.exception.ResourceNotFoundException("Курсът не е намерен."));
        User lockedTeacher = userRepository.findByIdForUpdate(lockedCourse.getTeacher().getId())
                .orElseThrow(() -> new bg.tu.unicloud.exception.ResourceNotFoundException("Преподавателят не е намерен."));

        long typeLimit = maxFileSizeBytes(fileName);
        if (fileSizeBytes > typeLimit) {
            throw quotaExceeded(
                    "ТИП",
                    0,
                    typeLimit,
                    fileSizeBytes,
                    "Файлът надвишава лимита за типа.");
        }

        long courseUsed = materialVersionRepository.sumBytesByCourseId(lockedCourse.getId());
        if (courseUsed + fileSizeBytes > courseLimitBytes) {
            throw quotaExceeded("КУРС", courseUsed, courseLimitBytes,
                    fileSizeBytes, "Превишена квота на курс.");
        }

        long teacherUsed = materialVersionRepository.sumBytesByTeacherId(lockedTeacher.getId());
        if (teacherUsed + fileSizeBytes > teacherLimitBytes) {
            throw quotaExceeded("ПРЕПОДАВАТЕЛ", teacherUsed, teacherLimitBytes,
                    fileSizeBytes, "Превишена квота на преподавател.");
        }

        log.debug("Quota accepted: courseId={}, teacherId={}, fileBytes={}",
                lockedCourse.getId(), lockedTeacher.getId(), fileSizeBytes);
    }

    @Transactional(readOnly = true)
    public QuotaUsageResponse getCourseQuota(UUID courseId) {
        long used = materialVersionRepository.sumBytesByCourseId(courseId);
        return QuotaUsageResponse.builder()
                .scope("COURSE")
                .scopeId(courseId)
                .usedBytes(used)
                .limitBytes(courseLimitBytes)
                .remainingBytes(Math.max(0, courseLimitBytes - used))
                .build();
    }

    @Transactional(readOnly = true)
    public QuotaUsageResponse getTeacherQuota(UUID teacherId) {
        long used = materialVersionRepository.sumBytesByTeacherId(teacherId);
        return QuotaUsageResponse.builder()
                .scope("TEACHER")
                .scopeId(teacherId)
                .usedBytes(used)
                .limitBytes(teacherLimitBytes)
                .remainingBytes(Math.max(0, teacherLimitBytes - used))
                .build();
    }

    public long maxFileSizeBytes(String fileName) {
        String extension = extractExtension(fileName);
        return switch (extension) {
            case "ppt", "pptx" -> presentationMaxBytes;
            case "mp4" -> videoMaxBytes;
            case "pdf", "doc", "docx" -> documentMaxBytes;
            default -> otherMaxBytes;
        };
    }

    private QuotaExceededException quotaExceeded(
            String scope, long usedBytes, long limitBytes, long requestedBytes, String reason) {
        long remaining = Math.max(0, limitBytes - usedBytes);
        return new QuotaExceededException(reason
                + " Обхват: " + scope
                + ". Използвано: " + usedBytes + " bytes"
                + ", лимит: " + limitBytes + " bytes"
                + ", останали: " + remaining + " bytes"
                + ", заявени: " + requestedBytes + " bytes.");
    }

    private String extractExtension(String fileName) {
        if (fileName == null) {
            return "";
        }
        String name = fileName.trim();
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "";
        }
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
