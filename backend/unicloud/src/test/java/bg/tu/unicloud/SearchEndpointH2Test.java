package bg.tu.unicloud;

import bg.tu.unicloud.dto.CourseCreateRequest;
import bg.tu.unicloud.model.Course;
import bg.tu.unicloud.model.Lesson;
import bg.tu.unicloud.model.Material;
import bg.tu.unicloud.model.MaterialType;
import bg.tu.unicloud.model.Module;
import bg.tu.unicloud.model.ReadMark;
import bg.tu.unicloud.model.Role;
import bg.tu.unicloud.model.User;
import bg.tu.unicloud.repository.CourseRepository;
import bg.tu.unicloud.repository.LessonRepository;
import bg.tu.unicloud.repository.MaterialRepository;
import bg.tu.unicloud.repository.ModuleRepository;
import bg.tu.unicloud.repository.ReadMarkRepository;
import bg.tu.unicloud.repository.UserRepository;
import bg.tu.unicloud.security.JwtTokenService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:search-endpoint;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;INIT=CREATE ALIAS IF NOT EXISTS similarity FOR 'bg.tu.unicloud.testsupport.H2SimilarityFunction.similarity'",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.flyway.enabled=false"
})
@AutoConfigureMockMvc
class SearchEndpointH2Test {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private CourseRepository courseRepository;

    @Autowired
    private ModuleRepository moduleRepository;

    @Autowired
    private LessonRepository lessonRepository;

    @Autowired
    private MaterialRepository materialRepository;

    @Autowired
    private ReadMarkRepository readMarkRepository;

    @Autowired
    private UserRepository userRepository;

    @Test
    void searchEndpointReturnsOkWithoutDocker() throws Exception {
        String teacherToken = jwtTokenService.createToken(
                "search-teacher-" + UUID.randomUUID(),
                "TEACHER",
                List.of(101L),
                1800);
        String courseCode = "SEARCH-" + UUID.randomUUID().toString().substring(0, 8);
        CourseCreateRequest request = CourseCreateRequest.builder()
                .code(courseCode)
                .title("Облачни технологии")
                .discipline("Информатика")
                .semester("2026W")
                .build();

        mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/api/v1/search")
                        .param("q", "облчни")
                        .param("discipline", "Информатика")
                        .param("page", "0")
                        .param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].courseCode", hasItem(courseCode)));

        Course course = courseRepository.findByCode(courseCode).orElseThrow();
        Module module = moduleRepository.save(Module.builder().course(course).title("Module").build());
        Lesson lesson = lessonRepository.save(Lesson.builder().module(module).title("Lesson").build());
        Material material = materialRepository.save(Material.builder()
                .lesson(lesson)
                .type(MaterialType.NOTES)
                .title("Lecture")
                .build());
        User student = userRepository.save(User.builder()
                .externalSubject("summary-student-" + UUID.randomUUID())
                .role(Role.STUDENT)
                .build());
        User admin = userRepository.save(User.builder()
                .externalSubject("summary-admin-" + UUID.randomUUID())
                .role(Role.ADMIN)
                .build());
        readMarkRepository.save(ReadMark.builder().user(student).material(material).build());
        readMarkRepository.save(ReadMark.builder().user(admin).material(material).build());

        String courseId = course.getId().toString();
        String deanToken = jwtTokenService.createToken("dean-" + UUID.randomUUID(), "DEAN", List.of(), 1800);
        mockMvc.perform(get("/api/v1/courses/{courseId}/progress/summary", courseId)
                        .header("Authorization", "Bearer " + deanToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.courseCode").value(courseCode))
                .andExpect(jsonPath("$.materials[0].studentCount").value(1))
                .andExpect(jsonPath("$.materials[0].userId").doesNotExist());
        mockMvc.perform(get("/api/v1/courses/{courseId}/progress", courseId)
                        .header("Authorization", "Bearer " + deanToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + deanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden());

        String inspectorToken = jwtTokenService.createToken(
                "inspector-" + UUID.randomUUID(), "INSPECTOR", List.of(), 1800);
        mockMvc.perform(get("/api/v1/courses/{courseId}/progress/summary", courseId)
                        .header("Authorization", "Bearer " + inspectorToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/courses/{courseId}/progress", courseId)
                        .header("Authorization", "Bearer " + inspectorToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + inspectorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden());
    }
}
