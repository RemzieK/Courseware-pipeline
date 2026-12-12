package bg.tu.unicloud;

import bg.tu.unicloud.model.Course;
import bg.tu.unicloud.model.Lesson;
import bg.tu.unicloud.model.Material;
import bg.tu.unicloud.model.MaterialType;
import bg.tu.unicloud.model.MaterialVisibility;
import bg.tu.unicloud.model.Module;
import bg.tu.unicloud.model.ProcessingStatus;
import bg.tu.unicloud.model.Role;
import bg.tu.unicloud.model.User;
import bg.tu.unicloud.repository.CourseRepository;
import bg.tu.unicloud.repository.LessonRepository;
import bg.tu.unicloud.repository.MaterialRepository;
import bg.tu.unicloud.repository.ModuleRepository;
import bg.tu.unicloud.repository.UserRepository;
import bg.tu.unicloud.security.JwtTokenService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:uc96;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;INIT=CREATE ALIAS IF NOT EXISTS similarity FOR 'bg.tu.unicloud.testsupport.H2SimilarityFunction.similarity'",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.flyway.enabled=false"
})
@AutoConfigureMockMvc
class Uc96VisibilityTest {

    @Autowired MockMvc mockMvc;
    @Autowired JwtTokenService jwtTokenService;
    @Autowired UserRepository userRepository;
    @Autowired CourseRepository courseRepository;
    @Autowired ModuleRepository moduleRepository;
    @Autowired LessonRepository lessonRepository;
    @Autowired MaterialRepository materialRepository;

    @Test
    void draftAndFutureScheduledMaterialsAreInvisibleToStudents() throws Exception {
        long offeringId = 96001L;
        User teacher = userRepository.save(User.builder()
                .externalSubject("uc96-teacher-" + UUID.randomUUID())
                .role(Role.TEACHER)
                .build());
        Course course = courseRepository.save(Course.builder()
                .code("UC96-" + UUID.randomUUID().toString().substring(0, 8))
                .title("UC-96 Course")
                .discipline("Security")
                .semester("2026W")
                .externalCourseOfferingId(offeringId)
                .teacher(teacher)
                .build());
        Module module = moduleRepository.save(Module.builder().course(course).title("Module").build());
        Lesson lesson = lessonRepository.save(Lesson.builder().module(module).title("Lesson").build());

        Material draft = materialRepository.save(Material.builder()
                .lesson(lesson)
                .type(MaterialType.ASSIGNMENT)
                .title("UC96 Secret Draft")
                .hidden(true)
                .visibilityStatus(MaterialVisibility.DRAFT)
                .processingStatus(ProcessingStatus.PUBLISHED)
                .build());
        Material scheduled = materialRepository.save(Material.builder()
                .lesson(lesson)
                .type(MaterialType.ASSIGNMENT)
                .title("UC96 Scheduled Exam")
                .hidden(true)
                .visibilityStatus(MaterialVisibility.SCHEDULED)
                .publishAt(Instant.now().plusSeconds(86400))
                .processingStatus(ProcessingStatus.PUBLISHED)
                .build());

        String studentToken = jwtTokenService.createToken(
                "uc96-student-" + UUID.randomUUID(), "STUDENT", List.of(offeringId), 1800);

        mockMvc.perform(get("/api/v1/lessons/{lessonId}/materials", lesson.getId())
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());

        mockMvc.perform(get("/api/v1/search")
                        .param("q", "UC96 Secret")
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty());

        mockMvc.perform(get("/api/v1/materials/{materialId}", draft.getId())
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/materials/{materialId}", scheduled.getId())
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isNotFound());
    }
}
