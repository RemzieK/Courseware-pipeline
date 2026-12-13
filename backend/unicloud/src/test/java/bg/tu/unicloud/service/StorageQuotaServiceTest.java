package bg.tu.unicloud.service;

import bg.tu.unicloud.exception.QuotaExceededException;
import bg.tu.unicloud.model.Course;
import bg.tu.unicloud.model.User;
import bg.tu.unicloud.repository.CourseRepository;
import bg.tu.unicloud.repository.MaterialVersionRepository;
import bg.tu.unicloud.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StorageQuotaServiceTest {

    private MaterialVersionRepository materialVersionRepository;
    private CourseRepository courseRepository;
    private UserRepository userRepository;
    private StorageQuotaService quotaService;
    private Course course;
    private User teacher;

    @BeforeEach
    void setUp() {
        materialVersionRepository = mock(MaterialVersionRepository.class);
        courseRepository = mock(CourseRepository.class);
        userRepository = mock(UserRepository.class);
        teacher = User.builder().id(UUID.randomUUID()).build();
        course = Course.builder().id(UUID.randomUUID()).teacher(teacher).build();
        when(courseRepository.findByIdForUpdate(course.getId())).thenReturn(Optional.of(course));
        when(userRepository.findByIdForUpdate(teacher.getId())).thenReturn(Optional.of(teacher));
        when(materialVersionRepository.sumBytesByCourseId(course.getId())).thenReturn(0L);
        when(materialVersionRepository.sumBytesByTeacherId(teacher.getId())).thenReturn(0L);

        quotaService = new StorageQuotaService(
                materialVersionRepository,
                courseRepository,
                userRepository,
                DataSize.ofMegabytes(50),
                DataSize.ofMegabytes(50),
                DataSize.ofMegabytes(100),
                DataSize.ofMegabytes(50),
                DataSize.ofMegabytes(200),
                DataSize.ofMegabytes(200));
    }

    @Test
    void rejectsDocumentOverPerTypeLimitWith413ExceptionDetails() {
        long oversized = DataSize.ofMegabytes(51).toBytes();

        assertThatThrownBy(() -> quotaService.validateUpload(course, "lecture.pdf", oversized))
                .isInstanceOf(QuotaExceededException.class)
                .hasMessageContaining("лимит:")
                .hasMessageContaining("заявени:");
    }

    @Test
    void acceptsVideoUpToConfiguredVideoLimit() {
        quotaService.validateUpload(course, "lecture.mp4", DataSize.ofMegabytes(100).toBytes());

        assertThat(quotaService.maxFileSizeBytes("lecture.mp4"))
                .isEqualTo(DataSize.ofMegabytes(100).toBytes());
    }

    @Test
    void rejectsUploadWhenCourseQuotaWouldBeExceeded() {
        when(materialVersionRepository.sumBytesByCourseId(course.getId()))
                .thenReturn(DataSize.ofMegabytes(1).toBytes());
        StorageQuotaService smallCourseQuota = new StorageQuotaService(
                materialVersionRepository,
                courseRepository,
                userRepository,
                DataSize.ofMegabytes(50),
                DataSize.ofMegabytes(50),
                DataSize.ofMegabytes(100),
                DataSize.ofMegabytes(50),
                DataSize.ofMegabytes(5),
                DataSize.ofMegabytes(1));

        assertThatThrownBy(() -> smallCourseQuota.validateUpload(course, "lecture.pdf", 600_000L))
                .isInstanceOf(QuotaExceededException.class)
                .hasMessageContaining("КУРС")
                .hasMessageContaining("Използвано:");
    }
}
