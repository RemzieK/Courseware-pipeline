package bg.tu.unicloud.service;

import bg.tu.unicloud.dto.MaterialReadSummaryDto;
import bg.tu.unicloud.exception.AccessForbiddenException;
import bg.tu.unicloud.model.Course;
import bg.tu.unicloud.model.Role;
import bg.tu.unicloud.repository.MaterialRepository;
import bg.tu.unicloud.repository.ReadMarkRepository;
import bg.tu.unicloud.security.AuthenticatedUser;
import bg.tu.unicloud.security.CurrentUserService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReadMarkServiceTest {

    @Mock
    private ReadMarkRepository readMarkRepository;

    @Mock
    private MaterialRepository materialRepository;

    @Mock
    private CourseService courseService;

    @Mock
    private CurrentUserService currentUserService;

    @InjectMocks
    private ReadMarkService readMarkService;

    @Test
    void deanCanReadAggregatedCourseSummary() {
        UUID courseId = UUID.randomUUID();
        Course course = Course.builder().id(courseId).code("CS-101").build();
        MaterialReadSummaryDto material = new MaterialReadSummaryDto(UUID.randomUUID(), "Lecture", 3);
        when(currentUserService.requireAuthenticatedUser()).thenReturn(
                AuthenticatedUser.builder().role(Role.DEAN).build());
        when(courseService.getCourseEntity(courseId)).thenReturn(course);
        when(readMarkRepository.getMaterialReadSummariesByCourseId(courseId, Role.STUDENT))
                .thenReturn(List.of(material));

        var result = readMarkService.getCourseReadSummary(courseId);

        assertThat(result.courseId()).isEqualTo(courseId);
        assertThat(result.courseCode()).isEqualTo("CS-101");
        assertThat(result.materials()).containsExactly(material);
    }

    @Test
    void inspectorCannotReadProgressSummary() {
        UUID courseId = UUID.randomUUID();
        when(currentUserService.requireAuthenticatedUser()).thenReturn(
                AuthenticatedUser.builder().role(Role.INSPECTOR).build());

        assertThatThrownBy(() -> readMarkService.getCourseReadSummary(courseId))
                .isInstanceOf(AccessForbiddenException.class);

        verifyNoInteractions(courseService, readMarkRepository);
    }
}
