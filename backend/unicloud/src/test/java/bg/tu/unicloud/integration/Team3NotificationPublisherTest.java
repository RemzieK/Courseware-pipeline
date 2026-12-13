package bg.tu.unicloud.integration;

import bg.tu.unicloud.model.Course;
import bg.tu.unicloud.model.Lesson;
import bg.tu.unicloud.model.Material;
import bg.tu.unicloud.model.MaterialType;
import bg.tu.unicloud.model.Module;
import bg.tu.unicloud.model.Team3NotificationEvent;
import bg.tu.unicloud.repository.Team3NotificationEventRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * UC-105: publishing an ASSIGNMENT material must record a Team 3 outbox row - a plain,
 * same-transaction database insert with no outbound call - so the teacher's request never
 * waits on, or fails because of, Team 3. Every other material type is a no-op: Team 3 only
 * cares about assignment statements.
 */
@ExtendWith(MockitoExtension.class)
class Team3NotificationPublisherTest {

    @Mock
    private Team3NotificationEventRepository team3NotificationEventRepository;

    @Test
    void recordsOutboxRowForPublishedAssignment() {
        Team3NotificationPublisher publisher = new Team3NotificationPublisher(team3NotificationEventRepository);
        Material material = assignmentMaterial(101L, 2);

        publisher.recordAssignmentChanged(material);

        ArgumentCaptor<Team3NotificationEvent> captor = ArgumentCaptor.forClass(Team3NotificationEvent.class);
        verify(team3NotificationEventRepository).save(captor.capture());
        Team3NotificationEvent saved = captor.getValue();
        assertThat(saved.getMaterialId()).isEqualTo(material.getId());
        assertThat(saved.getCourseOfferingId()).isEqualTo(101L);
        assertThat(saved.getMaterialVersion()).isEqualTo(2);
        assertThat(saved.getOccurredAt()).isNotNull();
    }

    @Test
    void ignoresNonAssignmentMaterialTypes() {
        Team3NotificationPublisher publisher = new Team3NotificationPublisher(team3NotificationEventRepository);
        Material notes = Material.builder()
                .id(UUID.randomUUID())
                .type(MaterialType.NOTES)
                .currentVersion(1)
                .build();

        publisher.recordAssignmentChanged(notes);

        verifyNoInteractions(team3NotificationEventRepository);
    }

    @Test
    void toleratesMissingCourseLinkage() {
        Team3NotificationPublisher publisher = new Team3NotificationPublisher(team3NotificationEventRepository);
        Material orphanAssignment = Material.builder()
                .id(UUID.randomUUID())
                .type(MaterialType.ASSIGNMENT)
                .currentVersion(1)
                .lesson(null)
                .build();

        publisher.recordAssignmentChanged(orphanAssignment);

        ArgumentCaptor<Team3NotificationEvent> captor = ArgumentCaptor.forClass(Team3NotificationEvent.class);
        verify(team3NotificationEventRepository).save(captor.capture());
        assertThat(captor.getValue().getCourseOfferingId()).isNull();
        verify(team3NotificationEventRepository, never()).delete(org.mockito.ArgumentMatchers.any());
    }

    private static Material assignmentMaterial(long courseOfferingId, int version) {
        Course course = Course.builder().externalCourseOfferingId(courseOfferingId).build();
        Module module = Module.builder().course(course).build();
        Lesson lesson = Lesson.builder().module(module).build();
        return Material.builder()
                .id(UUID.randomUUID())
                .type(MaterialType.ASSIGNMENT)
                .currentVersion(version)
                .lesson(lesson)
                .build();
    }
}
