package bg.tu.unicloud;

import bg.tu.unicloud.integration.Team4EventPayload;
import bg.tu.unicloud.model.Course;
import bg.tu.unicloud.model.Lesson;
import bg.tu.unicloud.model.Material;
import bg.tu.unicloud.model.MaterialType;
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
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * UC-77: contract tests verifying that the JSON we actually send to/receive from our Week-2
 * partners (Team 1, Team 3/AutoJudge, Team 4) matches the shapes promised in
 * {@code docs/API_CONTRACTS.md} (sections 3.2/3.4, 4.2/4.6 and 5.1/5.4). Runs against H2 - no
 * Docker needed - so it stays fast and always runs in CI.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
class PartnerApiContractTest {

    private static final JsonSchemaFactory SCHEMA_FACTORY = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V7);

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
    private UserRepository userRepository;

    @Test
    void team1JwtClaimsMatchContract() throws Exception {
        String token = jwtTokenService.createToken(
                "usr-contract-" + UUID.randomUUID(), "STUDENT", List.of(101L, 205L), 1800);

        // Decode the actual wire payload (not the Java-typed claims map) - that's what Team 1's
        // consumer and our own JwtAuthenticationFilter both see on the wire.
        JsonNode claims = objectMapper.readTree(SignedJWT.parse(token).getPayload().toString());

        assertNoViolations(claims, "team1-jwt-claims.schema.json");
    }

    @Test
    void team1MaterialsCountResponseMatchesContract() throws Exception {
        long courseOfferingId = 177001L;
        String teacherToken = jwtTokenService.createToken("teacher-uc77-1", "TEACHER", List.of(), 1800);

        Course course = courseRepository.save(Course.builder()
                .code("UC77A-" + UUID.randomUUID().toString().substring(0, 8))
                .title("UC-77 Contract Course")
                .discipline("CS")
                .semester("2026W")
                .externalCourseOfferingId(courseOfferingId)
                .teacher(requireTeacher(teacherToken))
                .archived(false)
                .build());
        Module module = moduleRepository.save(Module.builder().course(course).title("Module").orderIndex(1).build());
        Lesson lesson = lessonRepository.save(Lesson.builder().module(module).title("Lesson").orderIndex(1).build());
        materialRepository.save(Material.builder()
                .lesson(lesson)
                .type(MaterialType.NOTES)
                .title("UC-77 Published Material")
                .currentVersion(1)
                .hidden(false)
                .processingStatus(ProcessingStatus.PUBLISHED)
                .build());
        materialRepository.save(Material.builder()
                .lesson(lesson)
                .type(MaterialType.NOTES)
                .title("UC-77 Processing Material")
                .currentVersion(1)
                .hidden(false)
                .processingStatus(ProcessingStatus.PROCESSING)
                .build());
        materialRepository.save(Material.builder()
                .lesson(lesson)
                .type(MaterialType.NOTES)
                .title("UC-77 Hidden Material")
                .currentVersion(1)
                .hidden(true)
                .processingStatus(ProcessingStatus.PUBLISHED)
                .build());
        materialRepository.save(Material.builder()
                .lesson(lesson)
                .type(MaterialType.ASSIGNMENT_TESTS)
                .title("UC-77 Test Archive")
                .currentVersion(1)
                .hidden(false)
                .processingStatus(ProcessingStatus.PUBLISHED)
                .build());

        String serviceToken = jwtTokenService.createToken("service-uc77", "SERVICE", List.of(), 1800);
        JsonNode response = objectMapper.readTree(mockMvc.perform(get("/api/v1/integrations/courses/materials/count")
                        .header("Authorization", "Bearer " + serviceToken)
                        .param("courseOfferingIds", courseOfferingId + "," + 177099L))
                .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());

        assertNoViolations(response, "team1-materials-count-response.schema.json");
        assertThat(response.get(0).get("publishedMaterials").asLong()).isEqualTo(1);
        assertThat(response.get(1).get("courseOfferingId").asLong()).isEqualTo(177099L);
        assertThat(response.get(1).get("publishedMaterials").asLong()).isZero();
        assertThat(response.get(1).get("updatedAt").isNull()).isTrue();

        JsonNode singularResponse = objectMapper.readTree(mockMvc.perform(
                get("/api/v1/integrations/courses/{courseOfferingId}/materials/count", courseOfferingId)
                    .header("Authorization", "Bearer " + serviceToken))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());
        assertThat(singularResponse.get("courseOfferingId").asLong()).isEqualTo(courseOfferingId);
        assertThat(singularResponse.get("publishedMaterials").asLong()).isEqualTo(1);

        JsonNode emptyResponse = objectMapper.readTree(mockMvc.perform(
                get("/api/v1/integrations/courses/{courseOfferingId}/materials/count", 177099L)
                    .header("Authorization", "Bearer " + serviceToken))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());
        assertThat(emptyResponse.get("publishedMaterials").asLong()).isZero();
        assertThat(emptyResponse.get("updatedAt").isNull()).isTrue();

        String studentToken = jwtTokenService.createToken("student-uc77", "STUDENT", List.of(), 1800);
        mockMvc.perform(get("/api/v1/integrations/courses/{courseOfferingId}/materials/count", courseOfferingId)
                .header("Authorization", "Bearer " + studentToken))
            .andExpect(status().isForbidden());
    }

    @Test
    void team3AssignmentsResponseMatchesContract() throws Exception {
        long courseOfferingId = 177002L;
        String teacherToken = jwtTokenService.createToken("teacher-uc77-2", "TEACHER", List.of(), 1800);

        Course course = courseRepository.save(Course.builder()
                .code("UC77B-" + UUID.randomUUID().toString().substring(0, 8))
                .title("UC-77 Assignment Course")
                .discipline("CS")
                .semester("2026W")
                .externalCourseOfferingId(courseOfferingId)
                .teacher(requireTeacher(teacherToken))
                .archived(false)
                .build());
        Module module = moduleRepository.save(Module.builder().course(course).title("Module").orderIndex(1).build());
        Lesson lesson = lessonRepository.save(Lesson.builder().module(module).title("Lesson").orderIndex(1).build());

        materialRepository.save(Material.builder()
                .lesson(lesson)
                .type(MaterialType.ASSIGNMENT)
                .title("UC-77 Задача")
                .currentVersion(1)
                .hidden(false)
                .processingStatus(ProcessingStatus.PUBLISHED)
                .build());
        materialRepository.save(Material.builder()
                .lesson(lesson)
                .type(MaterialType.ASSIGNMENT_TESTS)
                .title("UC-77 Тестове")
                .currentVersion(1)
                .hidden(false)
                .processingStatus(ProcessingStatus.PUBLISHED)
                .build());

        String serviceToken = jwtTokenService.createToken("service-uc77-2", "SERVICE", List.of(), 1800);
        String body = mockMvc.perform(get("/api/v1/integrations/assignments")
                        .header("Authorization", "Bearer " + serviceToken)
                        .param("courseOfferingId", String.valueOf(courseOfferingId)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        JsonNode response = objectMapper.readTree(body);
        assertThat(response.path("content")).hasSize(1);
        assertThat(response.path("content").get(0).path("testMaterials")).hasSize(1);
        assertNoViolations(response, "team3-assignments-response.schema.json");
    }

    @Test
    void team4StudentEventPayloadMatchesContract() throws Exception {
        // Mirrors exactly what Team4EventPublisher builds for a student action (e.g.
        // material.read): a pseudonym, no materialType/title (those are content-event-only).
        Team4EventPayload payload = Team4EventPayload.builder()
                .eventId(UUID.randomUUID())
                .type("material.read")
                .occurredAt(Instant.now())
                .userId("p-5d9e1b")
                .courseOfferingId(101L)
                .materialId(UUID.randomUUID())
                .version(2)
                .build();

        JsonNode node = objectMapper.valueToTree(payload);
        assertThat(node.has("userId")).isTrue();
        assertThat(node.has("materialType")).isFalse();
        assertNoViolations(node, "team4-webhook-event.schema.json");
    }

    @Test
    void team4ContentEventPayloadMatchesContract() throws Exception {
        // Mirrors exactly what Team4EventPublisher builds for a content event (material.published):
        // no student/pseudonym, materialType/title present instead (UC-75).
        Team4EventPayload payload = Team4EventPayload.builder()
                .eventId(UUID.randomUUID())
                .type("material.published")
                .occurredAt(Instant.now())
                .courseOfferingId(101L)
                .materialId(UUID.randomUUID())
                .version(1)
                .materialType("NOTES")
                .title("UC-77 Content Event Material")
                .build();

        JsonNode node = objectMapper.valueToTree(payload);
        assertThat(node.has("userId")).isFalse();
        assertThat(node.path("materialType").asText()).isEqualTo("NOTES");
        assertNoViolations(node, "team4-webhook-event.schema.json");
    }

    /**
     * Creating a course needs an owning TEACHER User row, synced the same way the JWT filter
     * would sync one on first login - there's no HTTP call here to trigger that automatically.
     */
    private User requireTeacher(String teacherToken) {
        String sub = tokenSubject(teacherToken);
        Optional<User> existing = userRepository.findByExternalSubject(sub);
        return existing.orElseGet(() -> userRepository.save(User.builder()
                .externalSubject(sub)
                .role(Role.TEACHER)
                .active(true)
                .build()));
    }

    private String tokenSubject(String token) {
        try {
            return SignedJWT.parse(token).getJWTClaimsSet().getSubject();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void assertNoViolations(JsonNode node, String schemaResourceName) throws Exception {
        JsonSchema schema = loadSchema(schemaResourceName);
        Set<ValidationMessage> violations = schema.validate(node);
        assertThat(violations)
                .withFailMessage(() -> "Contract violations against " + schemaResourceName + ": " + violations
                        + "\nActual JSON: " + node)
                .isEmpty();
    }

    private JsonSchema loadSchema(String resourceName) throws Exception {
        try (InputStream in = new ClassPathResource("contracts/" + resourceName).getInputStream()) {
            return SCHEMA_FACTORY.getSchema(in);
        }
    }
}
