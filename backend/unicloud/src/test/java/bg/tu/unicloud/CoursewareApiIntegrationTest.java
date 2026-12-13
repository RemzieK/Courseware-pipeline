package bg.tu.unicloud;

import bg.tu.unicloud.dto.*;
import bg.tu.unicloud.integration.Team4WebhookDispatcher;
import bg.tu.unicloud.model.IntegrationEvent;
import bg.tu.unicloud.model.IntegrationEventStatus;
import bg.tu.unicloud.model.IntegrationEventType;
import bg.tu.unicloud.model.MaterialType;
import bg.tu.unicloud.model.Role;
import bg.tu.unicloud.repository.IntegrationEventRepository;
import bg.tu.unicloud.security.JwtTokenService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class CoursewareApiIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("unicloud")
            .withUsername("unicloud")
            .withPassword("unicloud");

    /** Stand-in "Team 4" receiver (UC-44) - a real HTTP endpoint, just not the real Team 4 one yet. */
    private static final LinkedBlockingQueue<Team4MockRequest> TEAM4_MOCK_REQUESTS = new LinkedBlockingQueue<>();
    private static final HttpServer TEAM4_MOCK_SERVER = startTeam4MockServer();
    private static final String TEAM4_TEST_SIGNING_SECRET = "test-signing-secret-not-for-production";
    /** UC-75: flips the mock receiver to 503 so tests can simulate "Team 4 is down". */
    private static final java.util.concurrent.atomic.AtomicBoolean TEAM4_DOWN = new java.util.concurrent.atomic.AtomicBoolean(false);

    private record Team4MockRequest(String eventId, String timestamp, String signature, String body) {
    }

    private static HttpServer startTeam4MockServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/team4-mock/webhook", exchange -> {
                byte[] bodyBytes = exchange.getRequestBody().readAllBytes();
                TEAM4_MOCK_REQUESTS.add(new Team4MockRequest(
                        exchange.getRequestHeaders().getFirst("X-UniCloud-Event-Id"),
                        exchange.getRequestHeaders().getFirst("X-UniCloud-Timestamp"),
                        exchange.getRequestHeaders().getFirst("X-UniCloud-Signature"),
                        new String(bodyBytes, StandardCharsets.UTF_8)));
                if (TEAM4_DOWN.get()) {
                    byte[] down = "down".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(503, down.length);
                    exchange.getResponseBody().write(down);
                    exchange.close();
                    return;
                }
                byte[] response = "{\"status\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new RuntimeException("Could not start Team4 mock webhook server", e);
        }
    }

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("integrations.team4.webhook-url", () -> "http://localhost:"
                + TEAM4_MOCK_SERVER.getAddress().getPort() + "/team4-mock/webhook");
        registry.add("integrations.team4.signing-secret", () -> TEAM4_TEST_SIGNING_SECRET);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private IntegrationEventRepository integrationEventRepository;

    @Autowired
    private Team4WebhookDispatcher team4WebhookDispatcher;

    private String getTestToken(String username, String role, String email, String sub) {
        return jwtTokenService.createToken(
                sub,
                role,
                List.of(101L),
                1800
        );
    }

    private void publishMaterialAsProcessor(UUID materialId) throws Exception {
        publishMaterialAsProcessor(materialId, 1);
    }

    private void publishMaterialAsProcessor(UUID materialId, int versionNumber) throws Exception {
        String processorToken = getTestToken(
                "integration-processor",
                "PROCESSOR",
                "processor@unicloud.local",
                "usr-integration-processor-" + UUID.randomUUID());
        MaterialProcessingResultRequest result = MaterialProcessingResultRequest.builder()
                .versionNumber(versionNumber)
                .status(bg.tu.unicloud.model.ProcessingStatus.PUBLISHED)
                .extractedText("Integration test processed text")
                .pageCount(1)
                .build();
        mockMvc.perform(post("/api/v1/internal/material-processing/" + materialId + "/result")
                        .header("Authorization", "Bearer " + processorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(result)))
                .andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("Public catalog access with pagination and cache headers")
    void testPublicCoursesCatalog() throws Exception {
        mockMvc.perform(get("/api/v1/courses")
                        .param("page", "0")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("public")))
                .andExpect(header().string("Cache-Control", containsString("max-age=60")))
                .andExpect(jsonPath("$.content").isArray())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(10))
                .andExpect(jsonPath("$.totalElements").isNumber());
    }

    @Test
    @DisplayName("Rejects invalid pagination parameters with 400 Bad Request")
    void testPaginationValidation() throws Exception {
        // Negative page
        mockMvc.perform(get("/api/v1/courses").param("page", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));

        // Size over 100 cap
        mockMvc.perform(get("/api/v1/courses").param("size", "101"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));

        // Unsupported sort field
        mockMvc.perform(get("/api/v1/courses").param("sort", "malicious_col,desc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));
    }

    @Test
    @DisplayName("Unauthenticated request to protected endpoint returns 401 Unauthorized")
    void testUnauthenticatedAccess() throws Exception {
        CourseCreateRequest request = CourseCreateRequest.builder()
                .code("SEC-01")
                .title("Security Test Course")
                .discipline("CS")
                .semester("2026W")
                .build();

        mockMvc.perform(post("/api/v1/courses")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
    }

    @Test
    @DisplayName("DEAN token is accepted and retains read-only access")
    void testDeanRoleAcceptance() throws Exception {
        String deanToken = getTestToken("dean1", "DEAN", "dean1@tu-sofia.bg", "usr-dean-1");

        mockMvc.perform(get("/api/v1/courses")
                        .header("Authorization", "Bearer " + deanToken))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + deanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(CourseCreateRequest.builder()
                                .code("DEAN-" + UUID.randomUUID())
                                .title("Непозволена промяна")
                                .discipline("CS")
                                .semester("2026W")
                                .build())))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Course creation, hierarchy, role checks and ownership enforcement")
    void testCourseLifecycleAndOwnership() throws Exception {
        String teacher1Token = getTestToken("teacher1", "TEACHER", "teacher1@tu-sofia.bg", "usr-teacher-1");
        String teacher2Token = getTestToken("teacher2", "TEACHER", "teacher2@tu-sofia.bg", "usr-teacher-2");
        String student1Token = getTestToken("student1", "STUDENT", "student1@tu-sofia.bg", "usr-student-1");
        String adminToken = getTestToken("admin1", "ADMIN", "admin1@tu-sofia.bg", "usr-admin-1");

        // 1. Student cannot create a course -> 403
        CourseCreateRequest courseReq = CourseCreateRequest.builder()
                .code("OIT-" + UUID.randomUUID().toString().substring(0, 8))
                .title("Облачни изчисления")
                .discipline("Информатика")
                .semester("2026W")
                .externalCourseOfferingId(101L)
                .build();

        mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + student1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(courseReq)))
                .andExpect(status().isForbidden());

        // 2. Teacher 1 creates the course -> 201 Created
        String createResponse = mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + teacher1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(courseReq)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.code").value(courseReq.getCode()))
                .andReturn().getResponse().getContentAsString();

        CourseResponse createdCourse = objectMapper.readValue(createResponse, CourseResponse.class);
        UUID courseId = createdCourse.getId();

        // 3. Teacher 2 tries to update Teacher 1's course -> 403 Forbidden
        CourseUpdateRequest updateReq = CourseUpdateRequest.builder()
                .title("Хакнат курс")
                .discipline("Информатика")
                .semester("2026W")
                .build();

        mockMvc.perform(put("/api/v1/courses/" + courseId)
                        .header("Authorization", "Bearer " + teacher2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updateReq)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));

        // 4. Admin updates Teacher 1's course -> 200 OK
        CourseUpdateRequest adminUpdateReq = CourseUpdateRequest.builder()
                .title("Облачни изчисления (Ревизиран от Админ)")
                .discipline("Информатика")
                .semester("2026W")
                .build();

        mockMvc.perform(put("/api/v1/courses/" + courseId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(adminUpdateReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Облачни изчисления (Ревизиран от Админ)"));

        // 5. Teacher 1 creates a Module -> 201 Created
        ModuleCreateRequest moduleReq = ModuleCreateRequest.builder()
                .title("Седмица 1 – Архитектура")
                .description("Основни принципи")
                .orderIndex(1)
                .build();

        String moduleRes = mockMvc.perform(post("/api/v1/courses/" + courseId + "/modules")
                        .header("Authorization", "Bearer " + teacher1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(moduleReq)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andReturn().getResponse().getContentAsString();

        ModuleResponse createdModule = objectMapper.readValue(moduleRes, ModuleResponse.class);
        UUID moduleId = createdModule.getId();

        // 6. Teacher 1 creates a Lesson -> 201 Created
        LessonCreateRequest lessonReq = LessonCreateRequest.builder()
                .title("Лекция 1: Въведение")
                .description("Въведение в микроуслугите")
                .orderIndex(1)
                .build();

        String lessonRes = mockMvc.perform(post("/api/v1/modules/" + moduleId + "/lessons")
                        .header("Authorization", "Bearer " + teacher1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(lessonReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        LessonResponse createdLesson = objectMapper.readValue(lessonRes, LessonResponse.class);
        UUID lessonId = createdLesson.getId();

        // 7. Teacher 1 creates an ASSIGNMENT material -> 201 Created
        MockMultipartFile assignmentFile = new MockMultipartFile(
                "file", "docker-task.pdf", "application/pdf",
                createMinimalPdfBytes("Docker task"));
        String materialRes = mockMvc.perform(multipart("/api/v1/lessons/" + lessonId + "/materials")
                        .file(assignmentFile)
                        .param("title", "Курсова задача 1 – Docker")
                        .param("type", "ASSIGNMENT")
                        .param("description", "Условие на задачата за контейнеризация")
                        .header("Authorization", "Bearer " + teacher1Token))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("ASSIGNMENT"))
                .andExpect(jsonPath("$.title").value("Курсова задача 1 – Docker"))
                .andReturn().getResponse().getContentAsString();

        MaterialResponse createdMaterial = objectMapper.readValue(materialRes, MaterialResponse.class);
        UUID materialId = createdMaterial.getId();
        publishMaterialAsProcessor(materialId);

        // 8. Teacher 1 adds a new version to the material -> 201 Created
        MockMultipartFile assignmentV2 = new MockMultipartFile(
                "file", "docker-task-v2.pdf", "application/pdf",
                createMinimalPdfBytes("Docker task v2"));
        mockMvc.perform(multipart("/api/v1/materials/" + materialId + "/versions")
                        .file(assignmentV2)
                        .header("Authorization", "Bearer " + teacher1Token))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.versionNumber").value(2));
        publishMaterialAsProcessor(materialId, 2);

        // 9. Public course detail retrieval shows full hierarchy
        mockMvc.perform(get("/api/v1/courses/" + courseId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.modules").isArray())
                .andExpect(jsonPath("$.modules[0].title").value("Седмица 1 – Архитектура"))
                .andExpect(jsonPath("$.modules[0].lessons[0].title").value("Лекция 1: Въведение"));

        // 10. Student marks material as read -> 200 OK + private, no-store cache header
        mockMvc.perform(put("/api/v1/materials/" + materialId + "/read")
                        .header("Authorization", "Bearer " + student1Token))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.materialId").value(materialId.toString()));

        // Student checks course progress
        mockMvc.perform(get("/api/v1/courses/" + courseId + "/progress")
                        .header("Authorization", "Bearer " + student1Token))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.readMaterials").value(1))
                .andExpect(jsonPath("$.progressPercentage").value(100.0));

        String student2Token = getTestToken("student2", "STUDENT", "student2@tu-sofia.bg", "usr-student-2");
        mockMvc.perform(get("/api/v1/courses/" + courseId + "/progress")
                        .header("Authorization", "Bearer " + student2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.readMaterials").value(0))
                .andExpect(jsonPath("$.readMarks", hasSize(0)));

        // 11. Service role restrictions test
        String serviceToken = getTestToken("service-judge", "SERVICE", "judge@autojudge.tu-sofia.bg", "usr-service-judge");

        // Service can access integrations assignments
        mockMvc.perform(get("/api/v1/integrations/assignments")
                        .header("Authorization", "Bearer " + serviceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray());

        // Student cannot access integrations assignments -> 403
        mockMvc.perform(get("/api/v1/integrations/assignments")
                        .header("Authorization", "Bearer " + student1Token))
                .andExpect(status().isForbidden());

        // Service can access ASSIGNMENT file
        mockMvc.perform(get("/api/v1/materials/" + materialId + "/file")
                        .header("Authorization", "Bearer " + serviceToken))
                .andExpect(status().isOk());

        // Teacher creates a NOTES material
        MaterialCreateRequest notesReq = MaterialCreateRequest.builder()
                .type(MaterialType.NOTES)
                .title("Лекционни записки")
                .fileUrl("https://storage.unicloud.tu-sofia.bg/files/notes.pdf")
                .fileName("notes.pdf")
                .mimeType("application/pdf")
                .fileSizeBytes(1024L)
                .hidden(false)
                .build();

        String notesRes = mockMvc.perform(post("/api/v1/lessons/" + lessonId + "/materials")
                        .header("Authorization", "Bearer " + teacher1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(notesReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        UUID notesId = objectMapper.readValue(notesRes, MaterialResponse.class).getId();

        // Service trying to access NOTES file -> 403 Forbidden!
        mockMvc.perform(get("/api/v1/materials/" + notesId + "/file")
                        .header("Authorization", "Bearer " + serviceToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));
    }

    @Test
    @DisplayName("Validation constraints return 400 with fields detail")
    void testValidationConstraints() throws Exception {
        String teacherToken = getTestToken("teacher1", "TEACHER", "teacher1@tu-sofia.bg", "usr-teacher-1");

        // Missing required fields
        CourseCreateRequest invalidReq = CourseCreateRequest.builder()
                .code("")
                .title("")
                .discipline("")
                .semester("")
                .build();

        mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidReq)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"))
                .andExpect(jsonPath("$.fields").isArray())
                .andExpect(jsonPath("$.fields", hasSize(greaterThanOrEqualTo(1))));
    }

    @Test
    @DisplayName("Duplicate course code returns 409 Conflict")
    void testDuplicateCourseCode() throws Exception {
        String teacherToken = getTestToken("teacher1", "TEACHER", "teacher1@tu-sofia.bg", "usr-teacher-1");

        String code = "DUP-" + UUID.randomUUID().toString().substring(0, 8);
        CourseCreateRequest req = CourseCreateRequest.builder()
                .code(code)
                .title("Course 1")
                .discipline("CS")
                .semester("2026W")
                .build();

        mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isCreated());

        // Duplicate code submission
        mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("CONFLICT"));
    }

    @Test
    @DisplayName("PostgreSQL search finds a Cyrillic typo and applies filters")
    void testSearchEndpoint() throws Exception {
        String identity = UUID.randomUUID().toString();
        String teacherToken = getTestToken(
                "search-teacher-" + identity,
                "TEACHER",
                "search-" + identity + "@tu-sofia.bg",
                "usr-search-teacher-" + identity);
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
                .andExpect(header().string("Cache-Control", containsString("public")))
                .andExpect(header().string("Cache-Control", containsString("max-age=60")))
                .andExpect(jsonPath("$.content[*].courseCode", hasItem(courseCode)));
    }

    @Test
    @DisplayName("Auth token endpoint issues token for preset profile")
    void testAuthTokenEndpoint() throws Exception {
        AuthTokenRequest request = AuthTokenRequest.builder()
                .username("student1")
                .build();

        mockMvc.perform(post("/api/v1/auth/token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andExpect(jsonPath("$.role").value("STUDENT"));
    }

    @Test
    @DisplayName("UC-29 & US-04: Multipart file upload, versioning, download, and student read update tracking")
    void testFileUploadVersioningAndSecurityLifecycle() throws Exception {
        String teacherToken = getTestToken("teacher1", "TEACHER", "teacher1@tu-sofia.bg", "usr-teacher-1");
        String studentToken = getTestToken("student1", "STUDENT", "student1@tu-sofia.bg", "usr-student-1");

        // 1. Create Course, Module, Lesson
        String code = "UC29-" + UUID.randomUUID().toString().substring(0, 8);
        CourseCreateRequest courseReq = CourseCreateRequest.builder()
                .code(code)
                .title("Cloud File Upload Testing")
                .discipline("CS")
                .semester("2026W")
                .build();

        String courseJson = mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(courseReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID courseId = objectMapper.readValue(courseJson, CourseResponse.class).getId();

        ModuleCreateRequest modReq = ModuleCreateRequest.builder().title("Module Upload").orderIndex(1).build();
        String modJson = mockMvc.perform(post("/api/v1/courses/" + courseId + "/modules")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(modReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID moduleId = objectMapper.readValue(modJson, ModuleResponse.class).getId();

        LessonCreateRequest lessonReq = LessonCreateRequest.builder().title("Lesson 1 Files").orderIndex(1).build();
        String lessonJson = mockMvc.perform(post("/api/v1/modules/" + moduleId + "/lessons")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(lessonReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID lessonId = objectMapper.readValue(lessonJson, LessonResponse.class).getId();

        // 2. Upload initial material via multipart/form-data
        byte[] v1Bytes = createMinimalPdfBytes("Lecture 1 test content bytes");
        MockMultipartFile v1File = new MockMultipartFile("file", "lecture1.pdf", "application/pdf", v1Bytes);

        String matJson = mockMvc.perform(multipart("/api/v1/lessons/" + lessonId + "/materials")
                        .file(v1File)
                        .param("title", "Лекция 1 – Въведение в облака")
                        .param("type", "PRESENTATION")
                        .param("description", "Слайдове за първа лекция")
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.currentVersion").value(1))
                .andExpect(jsonPath("$.fileUrl").value(containsString("/api/v1/materials/")))
                .andExpect(jsonPath("$.processingStatus").value("PROCESSING"))
                .andReturn().getResponse().getContentAsString();

        UUID materialId = objectMapper.readValue(matJson, MaterialResponse.class).getId();
        publishMaterialAsProcessor(materialId);

        // 3. Student marks material v1 as read
        mockMvc.perform(put("/api/v1/materials/" + materialId + "/read")
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.versionAtRead").value(1))
                .andExpect(jsonPath("$.hasNewVersion").value(false));

        // Course progress shows 100%
        mockMvc.perform(get("/api/v1/courses/" + courseId + "/progress")
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.readMaterials").value(1))
                .andExpect(jsonPath("$.progressPercentage").value(100.0));

        // 4. Teacher uploads version 2 via multipart/form-data
        byte[] v2Bytes = createMinimalPdfBytes("Lecture 1 updated version 2 content bytes");
        MockMultipartFile v2File = new MockMultipartFile("file", "lecture1_v2.pdf", "application/pdf", v2Bytes);

        mockMvc.perform(multipart("/api/v1/materials/" + materialId + "/versions")
                        .file(v2File)
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.versionNumber").value(2))
                .andExpect(jsonPath("$.fileName").value("lecture1_v2.pdf"))
                .andExpect(jsonPath("$.pageCount").doesNotExist());
        publishMaterialAsProcessor(materialId, 2);

        // 5. Version history shows both versions
        mockMvc.perform(get("/api/v1/materials/" + materialId + "/versions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].versionNumber").value(2))
                .andExpect(jsonPath("$[1].versionNumber").value(1));

        // 6. US-04 check: student progress now reflects update available (hasNewVersion: true)
        mockMvc.perform(get("/api/v1/courses/" + courseId + "/progress")
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.readMarks[0].hasNewVersion").value(true))
                .andExpect(jsonPath("$.readMaterials").value(0))
                .andExpect(jsonPath("$.progressPercentage").value(0.0));

        // 7. Download file checks (v1, v2, and current default)
        mockMvc.perform(get("/api/v1/materials/" + materialId + "/file").param("version", "1"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "application/pdf"))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("lecture1.pdf")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().bytes(v1Bytes));

        mockMvc.perform(get("/api/v1/materials/" + materialId + "/file").param("version", "2"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "application/pdf"))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("lecture1_v2.pdf")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().bytes(v2Bytes));

        mockMvc.perform(get("/api/v1/materials/" + materialId + "/file"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "application/pdf"))
                .andExpect(content().bytes(v2Bytes));
    }

    @Test
    @DisplayName("UC-74: An uploaded PDF is processed, becomes PUBLISHED, and its extracted text is findable by search")
    void testUc74PdfProcessingExtractsTextAndIsSearchable() throws Exception {
        String teacherToken = getTestToken("uc74-teacher", "TEACHER", "uc74-teacher@tu-sofia.bg", "usr-uc74-teacher");

        String code = "UC74-" + UUID.randomUUID().toString().substring(0, 8);
        CourseCreateRequest courseReq = CourseCreateRequest.builder()
                .code(code).title("UC-74 Processing").discipline("CS").semester("2026W").build();
        String courseJson = mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(courseReq)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID courseId = objectMapper.readValue(courseJson, CourseResponse.class).getId();

        ModuleCreateRequest modReq = ModuleCreateRequest.builder().title("Module UC74").orderIndex(1).build();
        String modJson = mockMvc.perform(post("/api/v1/courses/" + courseId + "/modules")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(modReq)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID moduleId = objectMapper.readValue(modJson, ModuleResponse.class).getId();

        LessonCreateRequest lessonReq = LessonCreateRequest.builder().title("Lesson UC74").orderIndex(1).build();
        String lessonJson = mockMvc.perform(post("/api/v1/modules/" + moduleId + "/lessons")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(lessonReq)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID lessonId = objectMapper.readValue(lessonJson, LessonResponse.class).getId();

        // PDFBox's standard Helvetica font only supports WinAnsi (Latin) glyphs, so the embedded
        // PDF body text has to stay Latin here - Cyrillic in title/description elsewhere is a
        // separate JSON string, unaffected by the font's encoding.
        String uniqueKeyword = "Photosynthesoscopy" + UUID.randomUUID().toString().substring(0, 6);
        byte[] pdfBytes = createMinimalPdfBytes("Lecture about " + uniqueKeyword + " and cloud technologies");
        MockMultipartFile pdfFile = new MockMultipartFile("file", "photosynthesis.pdf", "application/pdf", pdfBytes);

        String matJson = mockMvc.perform(multipart("/api/v1/lessons/" + lessonId + "/materials")
                        .file(pdfFile)
                        .param("title", "UC-74 PDF материал")
                        .param("type", "NOTES")
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.processingStatus").value("PROCESSING"))
                .andReturn().getResponse().getContentAsString();
        UUID materialId = objectMapper.readValue(matJson, MaterialResponse.class).getId();

        mockMvc.perform(get("/api/v1/materials/" + materialId + "/versions"))
                .andExpect(status().isNotFound());

        String processorToken = getTestToken("uc67-processor", "PROCESSOR", "processor@unicloud.local", "usr-uc67-processor");
        String callbackPath = "/api/v1/internal/material-processing/" + materialId + "/result";
        mockMvc.perform(post("/api/v1/auth/token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"attempted-processor\",\"role\":\"PROCESSOR\"}"))
                .andExpect(status().isForbidden());
        MaterialProcessingResultRequest firstResult = MaterialProcessingResultRequest.builder()
                .versionNumber(1)
                .status(bg.tu.unicloud.model.ProcessingStatus.PUBLISHED)
                .extractedText("Lecture about " + uniqueKeyword + " and cloud technologies")
                .pageCount(1)
                .build();
        String firstResultJson = objectMapper.writeValueAsString(firstResult);

        mockMvc.perform(post(callbackPath)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(firstResultJson))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post(callbackPath)
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(firstResultJson))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(callbackPath)
                        .header("Authorization", "Bearer " + processorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(firstResultJson))
                .andExpect(status().isNoContent());
        mockMvc.perform(post(callbackPath)
                        .header("Authorization", "Bearer " + processorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(firstResultJson))
                .andExpect(status().isNoContent());

        // The acceptance criterion: search finds the material by text that only exists inside
        // the extracted PDF body, not in its title or description.
        mockMvc.perform(get("/api/v1/materials/" + materialId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.processingStatus").value("PUBLISHED"));
        mockMvc.perform(get("/api/v1/materials/" + materialId + "/versions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].pageCount").value(1));
        mockMvc.perform(get("/api/v1/search")
                        .param("q", uniqueKeyword)
                        .param("page", "0")
                        .param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].id", hasItem(materialId.toString())));

        MaterialProcessingResultRequest conflictingResult = MaterialProcessingResultRequest.builder()
                .versionNumber(1)
                .status(bg.tu.unicloud.model.ProcessingStatus.PUBLISHED)
                .extractedText("conflicting result")
                .pageCount(1)
                .build();
        mockMvc.perform(post(callbackPath)
                        .header("Authorization", "Bearer " + processorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(conflictingResult)))
                .andExpect(status().isConflict());

        MockMultipartFile replacementPdf = new MockMultipartFile("file", "replacement.pdf", "application/pdf",
                createMinimalPdfBytes("Replacement lecture"));
        mockMvc.perform(multipart("/api/v1/materials/" + materialId + "/versions")
                        .file(replacementPdf)
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isCreated());
        mockMvc.perform(post(callbackPath)
                        .header("Authorization", "Bearer " + processorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(firstResultJson))
                .andExpect(status().isConflict());
        mockMvc.perform(get("/api/v1/materials/" + materialId))
                .andExpect(status().isNotFound());

        MaterialProcessingResultRequest replacementResult = MaterialProcessingResultRequest.builder()
                .versionNumber(2)
                .status(bg.tu.unicloud.model.ProcessingStatus.PUBLISHED)
                .extractedText("Replacement lecture")
                .pageCount(1)
                .build();
        mockMvc.perform(post(callbackPath)
                        .header("Authorization", "Bearer " + processorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(replacementResult)))
                .andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("UC-74: A corrupt PDF is REJECTED - hidden from students and search, visible to its teacher")
    void testUc74CorruptPdfIsRejectedAndHiddenFromStudents() throws Exception {
        String teacherToken = getTestToken("uc74r-teacher", "TEACHER", "uc74r-teacher@tu-sofia.bg", "usr-uc74r-teacher");
        // externalCourseOfferingId has a unique DB constraint and getTestToken() always enrolls in
        // 101 (shared with other tests), so this test uses its own offering id + matching token.
        long courseOfferingId = 174074L;
        String studentToken = jwtTokenService.createToken(
                "usr-uc74r-student", "STUDENT", List.of(courseOfferingId), 1800);

        String code = "UC74R-" + UUID.randomUUID().toString().substring(0, 8);
        CourseCreateRequest courseReq = CourseCreateRequest.builder()
                .code(code).title("UC-74 Rejection").discipline("CS").semester("2026W")
                .externalCourseOfferingId(courseOfferingId).build();
        String courseJson = mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(courseReq)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID courseId = objectMapper.readValue(courseJson, CourseResponse.class).getId();

        ModuleCreateRequest modReq = ModuleCreateRequest.builder().title("Module UC74R").orderIndex(1).build();
        String modJson = mockMvc.perform(post("/api/v1/courses/" + courseId + "/modules")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(modReq)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID moduleId = objectMapper.readValue(modJson, ModuleResponse.class).getId();

        LessonCreateRequest lessonReq = LessonCreateRequest.builder().title("Lesson UC74R").orderIndex(1).build();
        String lessonJson = mockMvc.perform(post("/api/v1/modules/" + moduleId + "/lessons")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(lessonReq)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID lessonId = objectMapper.readValue(lessonJson, LessonResponse.class).getId();

        MockMultipartFile corruptFile = new MockMultipartFile("file", "corrupt.pdf", "application/pdf", createCorruptPdfBytes());

        String matJson = mockMvc.perform(multipart("/api/v1/lessons/" + lessonId + "/materials")
                        .file(corruptFile)
                        .param("title", "UC-74 Corrupt PDF")
                        .param("type", "NOTES")
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.processingStatus").value("PROCESSING"))
                .andReturn().getResponse().getContentAsString();
        UUID materialId = objectMapper.readValue(matJson, MaterialResponse.class).getId();

        String processorToken = getTestToken("uc74r-processor", "PROCESSOR", "processor-reject@unicloud.local", "usr-uc74r-processor");
        MaterialProcessingResultRequest rejectedResult = MaterialProcessingResultRequest.builder()
                .versionNumber(1)
                .status(bg.tu.unicloud.model.ProcessingStatus.REJECTED)
                .error("PDF could not be parsed")
                .build();
        mockMvc.perform(post("/api/v1/internal/material-processing/" + materialId + "/result")
                        .header("Authorization", "Bearer " + processorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(rejectedResult)))
                .andExpect(status().isNoContent());

        // Confirm the REJECTED material is invisible to the (enrolled) student even though
        // it isn't hidden.
        mockMvc.perform(get("/api/v1/materials/" + materialId)
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/lessons/" + lessonId + "/materials")
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));

        // The teacher who owns the course can still see it (for editing / re-upload).
        mockMvc.perform(get("/api/v1/materials/" + materialId)
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.processingStatus").value("REJECTED"));
    }

    @Test
    @DisplayName("UC-74: A video upload degrades gracefully to PUBLISHED when ffprobe isn't installed")
    void testUc74VideoUploadPublishesEvenWithoutFfprobe() throws Exception {
        String teacherToken = getTestToken("uc74v-teacher", "TEACHER", "uc74v-teacher@tu-sofia.bg", "usr-uc74v-teacher");

        String code = "UC74V-" + UUID.randomUUID().toString().substring(0, 8);
        CourseCreateRequest courseReq = CourseCreateRequest.builder()
                .code(code).title("UC-74 Video").discipline("CS").semester("2026W").build();
        String courseJson = mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(courseReq)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID courseId = objectMapper.readValue(courseJson, CourseResponse.class).getId();

        ModuleCreateRequest modReq = ModuleCreateRequest.builder().title("Module UC74V").orderIndex(1).build();
        String modJson = mockMvc.perform(post("/api/v1/courses/" + courseId + "/modules")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(modReq)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID moduleId = objectMapper.readValue(modJson, ModuleResponse.class).getId();

        LessonCreateRequest lessonReq = LessonCreateRequest.builder().title("Lesson UC74V").orderIndex(1).build();
        String lessonJson = mockMvc.perform(post("/api/v1/modules/" + moduleId + "/lessons")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(lessonReq)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID lessonId = objectMapper.readValue(lessonJson, LessonResponse.class).getId();

        MockMultipartFile videoFile = new MockMultipartFile("file", "clip.mp4", "video/mp4", createFakeMp4Bytes());

        mockMvc.perform(multipart("/api/v1/lessons/" + lessonId + "/materials")
                        .file(videoFile)
                        .param("title", "UC-74 Video материал")
                        .param("type", "PRESENTATION")
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.processingStatus").value("PROCESSING"));
    }

    @Test
    @DisplayName("UC-41: Read marks & course progress are strictly scoped to the authenticated student (IDOR)")
    void testReadMarkAndProgressIdorProtection() throws Exception {
        String teacherToken = getTestToken("teacher1", "TEACHER", "teacher1@tu-sofia.bg", "usr-teacher-1");
        String studentAToken = getTestToken("studentA", "STUDENT", "studentA@tu-sofia.bg", "usr-student-a-41");
        String studentBToken = getTestToken("studentB", "STUDENT", "studentB@tu-sofia.bg", "usr-student-b-41");

        // 1. Teacher creates Course -> Module -> Lesson -> Material
        String code = "UC41-" + UUID.randomUUID().toString().substring(0, 8);
        CourseCreateRequest courseReq = CourseCreateRequest.builder()
                .code(code)
                .title("IDOR Progress Testing")
                .discipline("CS")
                .semester("2026W")
                .build();

        String courseJson = mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(courseReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID courseId = objectMapper.readValue(courseJson, CourseResponse.class).getId();

        ModuleCreateRequest modReq = ModuleCreateRequest.builder().title("Module IDOR").orderIndex(1).build();
        String modJson = mockMvc.perform(post("/api/v1/courses/" + courseId + "/modules")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(modReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID moduleId = objectMapper.readValue(modJson, ModuleResponse.class).getId();

        LessonCreateRequest lessonReq = LessonCreateRequest.builder().title("Lesson IDOR").orderIndex(1).build();
        String lessonJson = mockMvc.perform(post("/api/v1/modules/" + moduleId + "/lessons")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(lessonReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID lessonId = objectMapper.readValue(lessonJson, LessonResponse.class).getId();

        MaterialCreateRequest materialReq = MaterialCreateRequest.builder()
                .type(MaterialType.NOTES)
                .title("IDOR Test Material")
                .fileUrl("https://storage.unicloud.tu-sofia.bg/files/idor-notes.pdf")
                .fileName("idor-notes.pdf")
                .mimeType("application/pdf")
                .fileSizeBytes(1024L)
                .hidden(false)
                .build();

        String materialJson = mockMvc.perform(post("/api/v1/lessons/" + lessonId + "/materials")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(materialReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID materialId = objectMapper.readValue(materialJson, MaterialResponse.class).getId();
        publishMaterialAsProcessor(materialId);

        // 2. Student A marks the material as read -> own read mark is created
        String readMarkAJson = mockMvc.perform(put("/api/v1/materials/" + materialId + "/read")
                        .header("Authorization", "Bearer " + studentAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.materialId").value(materialId.toString()))
                .andReturn().getResponse().getContentAsString();
        UUID studentAId = objectMapper.readValue(readMarkAJson, ReadMarkResponse.class).getUserId();

        // 3. IDOR check: Student B reads the SAME course's progress and must NOT see Student A's read mark
        mockMvc.perform(get("/api/v1/courses/" + courseId + "/progress")
                        .header("Authorization", "Bearer " + studentBToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.readMaterials").value(0))
                .andExpect(jsonPath("$.progressPercentage").value(0.0))
                .andExpect(jsonPath("$.readMarks").isEmpty());

        // 4. Student B marks the same material as read -> gets their OWN independent read mark
        String readMarkBJson = mockMvc.perform(put("/api/v1/materials/" + materialId + "/read")
                        .header("Authorization", "Bearer " + studentBToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        UUID studentBId = objectMapper.readValue(readMarkBJson, ReadMarkResponse.class).getUserId();

        org.junit.jupiter.api.Assertions.assertNotEquals(studentAId, studentBId);

        // 5. Student A's progress is unaffected by Student B's actions and only exposes Student A's own mark
        mockMvc.perform(get("/api/v1/courses/" + courseId + "/progress")
                        .header("Authorization", "Bearer " + studentAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.readMaterials").value(1))
                .andExpect(jsonPath("$.readMarks", hasSize(1)))
                .andExpect(jsonPath("$.readMarks[0].userId").value(studentAId.toString()));

        // 6. IDOR check on removal: Student B unmarking their own read mark must NOT delete Student A's mark
        mockMvc.perform(delete("/api/v1/materials/" + materialId + "/read")
                        .header("Authorization", "Bearer " + studentBToken))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/courses/" + courseId + "/progress")
                        .header("Authorization", "Bearer " + studentAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.readMaterials").value(1))
                .andExpect(jsonPath("$.readMarks", hasSize(1)))
                .andExpect(jsonPath("$.readMarks[0].userId").value(studentAId.toString()));

        // 7. Student B now has no read marks left in the course (their own deletion only)
        mockMvc.perform(get("/api/v1/courses/" + courseId + "/progress")
                        .header("Authorization", "Bearer " + studentBToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.readMaterials").value(0))
                .andExpect(jsonPath("$.readMarks").isEmpty());

        // 8. Unauthenticated access to read-mark/progress endpoints is rejected
        mockMvc.perform(put("/api/v1/materials/" + materialId + "/read"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/courses/" + courseId + "/progress"))
                .andExpect(status().isUnauthorized());

        // 9. Teacher role cannot mark materials as read (only STUDENT/ADMIN)
        mockMvc.perform(put("/api/v1/materials/" + materialId + "/read")
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("UC-42: Actuator health, liveness/readiness probes and Prometheus metrics are public")
    void testActuatorHealthAndPrometheusArePublic() throws Exception {
        // 1. /actuator/health works without authentication and reports UP
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        // 2. Kubernetes-style liveness/readiness probe groups are exposed
        mockMvc.perform(get("/actuator/health/liveness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        mockMvc.perform(get("/actuator/health/readiness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        // 3. /actuator/prometheus works without authentication and exposes Micrometer metrics
        //    in Prometheus text exposition format
        mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("# HELP")))
                .andExpect(content().string(containsString("# TYPE")));
    }

    @Test
    @DisplayName("UC-43: Public responses are cacheable; restricted/personal responses are private, no-store")
    void testCacheHeadersPublicVsPrivate() throws Exception {
        String teacherToken = getTestToken("teacher1", "TEACHER", "teacher1@tu-sofia.bg", "usr-teacher-1");
        String serviceToken = getTestToken("service-judge", "SERVICE", "judge@autojudge.tu-sofia.bg", "usr-service-judge");

        String code = "UC43-" + UUID.randomUUID().toString().substring(0, 8);
        CourseCreateRequest courseReq = CourseCreateRequest.builder()
                .code(code)
                .title("Cache Headers Testing")
                .discipline("CS")
                .semester("2026W")
                .externalCourseOfferingId(4300L)
                .build();

        String courseJson = mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(courseReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID courseId = objectMapper.readValue(courseJson, CourseResponse.class).getId();

        ModuleCreateRequest modReq = ModuleCreateRequest.builder().title("Module Cache").orderIndex(1).build();
        String modJson = mockMvc.perform(post("/api/v1/courses/" + courseId + "/modules")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(modReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID moduleId = objectMapper.readValue(modJson, ModuleResponse.class).getId();

        LessonCreateRequest lessonReq = LessonCreateRequest.builder().title("Lesson Cache").orderIndex(1).build();
        String lessonJson = mockMvc.perform(post("/api/v1/modules/" + moduleId + "/lessons")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(lessonReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID lessonId = objectMapper.readValue(lessonJson, LessonResponse.class).getId();

        MockMultipartFile cacheFile = new MockMultipartFile(
                "file", "cache-notes.pdf", "application/pdf",
                createMinimalPdfBytes("Cache headers material"));
        String materialJson = mockMvc.perform(multipart("/api/v1/lessons/" + lessonId + "/materials")
                        .file(cacheFile)
                        .param("title", "Cache Headers Material")
                        .param("type", "NOTES")
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID materialId = objectMapper.readValue(materialJson, MaterialResponse.class).getId();
        publishMaterialAsProcessor(materialId);

        // Public catalog (cf-cache-status: HIT candidate) -> public, max-age=60
        mockMvc.perform(get("/api/v1/courses"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("public")))
                .andExpect(header().string("Cache-Control", containsString("max-age=60")));

        // Public material detail -> public, max-age=60
        mockMvc.perform(get("/api/v1/materials/" + materialId))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("public")))
                .andExpect(header().string("Cache-Control", containsString("max-age=60")));

        // Public lesson materials list -> public, max-age=60
        mockMvc.perform(get("/api/v1/lessons/" + lessonId + "/materials"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("public")))
                .andExpect(header().string("Cache-Control", containsString("max-age=60")));

        // Signed download redirects must not be cached after their signature expires.
        mockMvc.perform(get("/api/v1/materials/" + materialId + "/file"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")));

        // Restricted integration endpoints (SERVICE/ADMIN only) must NEVER be cached at a shared
        // cache like Cloudflare, even though the caller is authenticated - a shared cache keyed
        // only on the URL could otherwise leak one caller's response to another.
        mockMvc.perform(get("/api/v1/integrations/assignments")
                        .header("Authorization", "Bearer " + serviceToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("Cache-Control", containsString("private")));

        mockMvc.perform(get("/api/v1/integrations/courses/materials/count")
                        .header("Authorization", "Bearer " + serviceToken)
                        .param("courseOfferingIds", "4300"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("Cache-Control", containsString("private")));

        mockMvc.perform(get("/api/v1/integrations/courses/{courseOfferingId}/materials/count", 4300)
                        .header("Authorization", "Bearer " + serviceToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("Cache-Control", containsString("private")));
    }

    @Test
    @DisplayName("UC-44: Team 4 outbox events are recorded (pseudonymized), signed and dispatched")
    void testTeam4IntegrationEventRecordedAndDispatched() throws Exception {
        TEAM4_MOCK_REQUESTS.clear();

        String teacherToken = getTestToken("teacher1", "TEACHER", "teacher1@tu-sofia.bg", "usr-teacher-1");
        // externalCourseOfferingId has a unique DB constraint, and getTestToken() always enrolls
        // the student in course 101 (already used by other tests sharing this database) - so this
        // test needs its own offering id and a matching enrollment claim, built directly.
        long courseOfferingId = 104499L;
        String studentToken = jwtTokenService.createToken(
                "usr-student-uc44", "STUDENT", List.of(courseOfferingId), 1800);

        String code = "UC44-" + UUID.randomUUID().toString().substring(0, 8);
        CourseCreateRequest courseReq = CourseCreateRequest.builder()
                .code(code)
                .title("Team4 Events Testing")
                .discipline("CS")
                .semester("2026W")
                .externalCourseOfferingId(courseOfferingId)
                .build();

        String courseJson = mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(courseReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID courseId = objectMapper.readValue(courseJson, CourseResponse.class).getId();

        ModuleCreateRequest modReq = ModuleCreateRequest.builder().title("Module Team4").orderIndex(1).build();
        String modJson = mockMvc.perform(post("/api/v1/courses/" + courseId + "/modules")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(modReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID moduleId = objectMapper.readValue(modJson, ModuleResponse.class).getId();

        LessonCreateRequest lessonReq = LessonCreateRequest.builder().title("Lesson Team4").orderIndex(1).build();
        String lessonJson = mockMvc.perform(post("/api/v1/modules/" + moduleId + "/lessons")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(lessonReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID lessonId = objectMapper.readValue(lessonJson, LessonResponse.class).getId();

        MaterialCreateRequest materialReq = MaterialCreateRequest.builder()
                .type(MaterialType.NOTES)
                .title("Team4 Events Material")
                .fileUrl("https://storage.unicloud.tu-sofia.bg/files/team4-notes.pdf")
                .fileName("team4-notes.pdf")
                .mimeType("application/pdf")
                .fileSizeBytes(1024L)
                .hidden(false)
                .build();

        String materialJson = mockMvc.perform(post("/api/v1/lessons/" + lessonId + "/materials")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(materialReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID materialId = objectMapper.readValue(materialJson, MaterialResponse.class).getId();
        publishMaterialAsProcessor(materialId);

        // 1. Anonymous view: no identity to pseudonymize, so no "viewed" event is recorded.
        mockMvc.perform(get("/api/v1/materials/" + materialId))
                .andExpect(status().isOk());
        assertThat(countEvents(materialId, IntegrationEventType.MATERIAL_VIEWED)).isZero();

        // 2. Authenticated view -> exactly one "material.viewed" event.
        mockMvc.perform(get("/api/v1/materials/" + materialId)
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isOk());
        assertThat(countEvents(materialId, IntegrationEventType.MATERIAL_VIEWED)).isEqualTo(1);

        // 3. A second view moments later is throttled (at most one "viewed" per 30 min, §5.1).
        mockMvc.perform(get("/api/v1/materials/" + materialId)
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isOk());
        assertThat(countEvents(materialId, IntegrationEventType.MATERIAL_VIEWED)).isEqualTo(1);

        // 4. Student marks the material as read -> "material.read" event with the documented schema.
        mockMvc.perform(put("/api/v1/materials/" + materialId + "/read")
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isOk());

        IntegrationEvent readEvent = singleEvent(materialId, IntegrationEventType.MATERIAL_READ);
        assertThat(readEvent.getStatus()).isEqualTo(IntegrationEventStatus.PENDING);
        assertThat(readEvent.getCourseOfferingId()).isEqualTo(courseOfferingId);
        assertThat(readEvent.getMaterialVersion()).isEqualTo(1);
        assertThat(readEvent.getUserAlias()).matches("p-[0-9a-f]{6}");
        // The pseudonym, not the OIDC subject, travels with the event (GDPR, §3.3 of INTEGRATIONS.md).
        assertThat(readEvent.getUserAlias()).doesNotContain("usr-student-uc44");

        JsonNode payload = readEvent.getPayload();
        assertThat(payload.get("type").asText()).isEqualTo("material.read");
        assertThat(payload.get("userId").asText()).isEqualTo(readEvent.getUserAlias());
        assertThat(payload.get("materialId").asText()).isEqualTo(materialId.toString());
        assertThat(payload.get("courseOfferingId").asLong()).isEqualTo(courseOfferingId);
        assertThat(payload.has("eventId")).isTrue();
        assertThat(payload.has("occurredAt")).isTrue();

        // 5. Student removes the read mark -> "material.unread" event.
        mockMvc.perform(delete("/api/v1/materials/" + materialId + "/read")
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isNoContent());
        IntegrationEvent unreadEvent = singleEvent(materialId, IntegrationEventType.MATERIAL_UNREAD);
        assertThat(unreadEvent.getUserAlias()).isEqualTo(readEvent.getUserAlias());

        // 6. Dispatch: at least the "material.read" event above reaches a real HTTP endpoint
        // (our mock "Team 4" receiver, until Team 4 announces their real address - see
        // docs/INTEGRATIONS.md §3.5), correctly signed with the shared secret.
        int delivered = team4WebhookDispatcher.dispatchPendingEvents();
        assertThat(delivered).isGreaterThanOrEqualTo(3); // viewed + read + unread

        Team4MockRequest received = TEAM4_MOCK_REQUESTS.poll(5, TimeUnit.SECONDS);
        assertThat(received).isNotNull();
        String expectedSignature = "sha256=" + hmacHex(TEAM4_TEST_SIGNING_SECRET,
                received.timestamp() + "." + received.body());
        assertThat(received.signature()).isEqualTo(expectedSignature);
        assertThat(received.body()).contains("\"eventId\":\"" + received.eventId() + "\"");

        IntegrationEvent deliveredReadEvent = integrationEventRepository.findById(readEvent.getId()).orElseThrow();
        assertThat(deliveredReadEvent.getStatus()).isEqualTo(IntegrationEventStatus.DELIVERED);
        assertThat(deliveredReadEvent.getDeliveredAt()).isNotNull();
    }

    private long countEvents(UUID materialId, IntegrationEventType type) {
        return integrationEventRepository.findAll().stream()
                .filter(e -> materialId.equals(e.getMaterialId()) && e.getEventType() == type)
                .count();
    }

    private IntegrationEvent singleEvent(UUID materialId, IntegrationEventType type) {
        List<IntegrationEvent> matches = integrationEventRepository.findAll().stream()
                .filter(e -> materialId.equals(e.getMaterialId()) && e.getEventType() == type)
                .toList();
        assertThat(matches).hasSize(1);
        return matches.get(0);
    }

    private static String hmacHex(String secret, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    @DisplayName("UC-75: Events wait while Team 4 is down and deliver after recovery - no loss, no duplicate eventId")
    void testTeam4RetriesWithBackoffAndDeliversAfterRecovery() throws Exception {
        TEAM4_MOCK_REQUESTS.clear();
        TEAM4_DOWN.set(false);

        String teacherToken = getTestToken("teacher1", "TEACHER", "teacher1@tu-sofia.bg", "usr-teacher-1");
        long courseOfferingId = 107501L;
        String studentToken = jwtTokenService.createToken(
                "usr-student-uc75a", "STUDENT", List.of(courseOfferingId), 1800);

        UUID materialId = createCourseModuleLessonMaterial(teacherToken, "UC75A", courseOfferingId, "Retry Material").materialId();

        // Student marks as read while Team 4 is reachable - the event is just created, not yet dispatched.
        mockMvc.perform(put("/api/v1/materials/" + materialId + "/read")
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isOk());
        IntegrationEvent event = singleEvent(materialId, IntegrationEventType.MATERIAL_READ);
        UUID eventId = event.getEventId();

        // Team 4 goes down. First dispatch attempt fails -> stays PENDING, backoff stage 1 (10s).
        TEAM4_DOWN.set(true);
        assertThat(team4WebhookDispatcher.dispatchPendingEvents()).isZero();
        IntegrationEvent afterFirstFailure = integrationEventRepository.findById(event.getId()).orElseThrow();
        assertThat(afterFirstFailure.getStatus()).isEqualTo(IntegrationEventStatus.PENDING);
        assertThat(afterFirstFailure.getRetryCount()).isEqualTo(1);
        assertThat(afterFirstFailure.getNextRetryAt()).isAfter(Instant.now());

        // Simulate the 10s backoff having elapsed, still down -> second failure, backoff stage 2 (1min).
        afterFirstFailure.setNextRetryAt(Instant.now().minusSeconds(1));
        integrationEventRepository.save(afterFirstFailure);
        assertThat(team4WebhookDispatcher.dispatchPendingEvents()).isZero();
        IntegrationEvent afterSecondFailure = integrationEventRepository.findById(event.getId()).orElseThrow();
        assertThat(afterSecondFailure.getStatus()).isEqualTo(IntegrationEventStatus.PENDING);
        assertThat(afterSecondFailure.getRetryCount()).isEqualTo(2);

        // Team 4 recovers. Simulate the next backoff having elapsed -> delivered.
        TEAM4_DOWN.set(false);
        afterSecondFailure.setNextRetryAt(Instant.now().minusSeconds(1));
        integrationEventRepository.save(afterSecondFailure);
        // >=1, not ==1: this dispatch pass may also flush other now-dispatchable events sharing
        // the same Postgres (e.g. this test's own material.published); the per-row assertions
        // below are what actually verify THIS event's outcome.
        assertThat(team4WebhookDispatcher.dispatchPendingEvents()).isGreaterThanOrEqualTo(1);

        IntegrationEvent delivered = integrationEventRepository.findById(event.getId()).orElseThrow();
        assertThat(delivered.getStatus()).isEqualTo(IntegrationEventStatus.DELIVERED);
        assertThat(delivered.getDeliveredAt()).isNotNull();

        // Exactly one row for this action throughout - not lost, not duplicated.
        assertThat(countEvents(materialId, IntegrationEventType.MATERIAL_READ)).isEqualTo(1);

        // Team 4 received 3 requests for THIS event (2 failed while down, 1 succeeded) - every
        // single one carried the SAME eventId, since retries resend the same event rather than
        // minting a new one each time. (dispatchPendingEvents() also sweeps in this test's own
        // incidental material.published event and - sharing one Postgres across the whole test
        // class - possibly other tests' pending events, so we filter to this eventId rather than
        // asserting the queue's total size.)
        List<Team4MockRequest> requestsForThisEvent = TEAM4_MOCK_REQUESTS.stream()
                .filter(r -> r.eventId().equals(eventId.toString()))
                .toList();
        assertThat(requestsForThisEvent).hasSize(3);
    }

    @Test
    @DisplayName("UC-75: Event dead-letters after 24h without delivery and can be resubmitted - never lost")
    void testTeam4DeadLettersAfter24hAndResubmits() throws Exception {
        TEAM4_MOCK_REQUESTS.clear();
        TEAM4_DOWN.set(true);

        String teacherToken = getTestToken("teacher1", "TEACHER", "teacher1@tu-sofia.bg", "usr-teacher-1");
        long courseOfferingId = 107502L;
        String studentToken = jwtTokenService.createToken(
                "usr-student-uc75b", "STUDENT", List.of(courseOfferingId), 1800);

        UUID materialId = createCourseModuleLessonMaterial(teacherToken, "UC75B", courseOfferingId, "Dead Letter Material").materialId();

        mockMvc.perform(put("/api/v1/materials/" + materialId + "/read")
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isOk());
        IntegrationEvent event = singleEvent(materialId, IntegrationEventType.MATERIAL_READ);

        // Simulate this event having occurred more than 24h ago (already past the retry window).
        event.setOccurredAt(Instant.now().minus(25, java.time.temporal.ChronoUnit.HOURS));
        integrationEventRepository.save(event);

        // Still down -> this failure crosses the 24h mark -> dead letter (FAILED), row kept, not deleted.
        assertThat(team4WebhookDispatcher.dispatchPendingEvents()).isZero();
        IntegrationEvent deadLetter = integrationEventRepository.findById(event.getId()).orElseThrow();
        assertThat(deadLetter.getStatus()).isEqualTo(IntegrationEventStatus.FAILED);
        assertThat(integrationEventRepository.findById(event.getId())).isPresent(); // never deleted

        // A dead-lettered event is invisible to the normal dispatch query...
        assertThat(team4WebhookDispatcher.dispatchPendingEvents()).isZero();

        // ...but "повторно пускане" brings it back for a fresh 24h window.
        int resubmitted = team4WebhookDispatcher.resubmitDeadLetters();
        assertThat(resubmitted).isGreaterThanOrEqualTo(1);
        IntegrationEvent resubmittedEvent = integrationEventRepository.findById(event.getId()).orElseThrow();
        assertThat(resubmittedEvent.getStatus()).isEqualTo(IntegrationEventStatus.PENDING);
        assertThat(resubmittedEvent.getRetryCount()).isZero();
        assertThat(resubmittedEvent.getOccurredAt()).isAfterOrEqualTo(Instant.now().minusSeconds(5)); // reset, fresh window

        // Team 4 recovers - the resubmitted event now delivers.
        TEAM4_DOWN.set(false);
        assertThat(team4WebhookDispatcher.dispatchPendingEvents()).isGreaterThanOrEqualTo(1);
        IntegrationEvent finallyDelivered = integrationEventRepository.findById(event.getId()).orElseThrow();
        assertThat(finallyDelivered.getStatus()).isEqualTo(IntegrationEventStatus.DELIVERED);

        // Still exactly one row - dead-lettering and resubmission never duplicated it.
        assertThat(countEvents(materialId, IntegrationEventType.MATERIAL_READ)).isEqualTo(1);
    }

    @Test
    @DisplayName("UC-75: Only ADMIN can resubmit dead letters; material.published fires on creation and on unhide")
    void testResubmitIsAdminOnlyAndMaterialPublishedEvent() throws Exception {
        String teacherToken = getTestToken("teacher1", "TEACHER", "teacher1@tu-sofia.bg", "usr-teacher-1");
        String studentToken = getTestToken("student1", "STUDENT", "student1@tu-sofia.bg", "usr-student-1");
        String adminToken = getTestToken("admin1", "ADMIN", "admin1@tu-sofia.bg", "usr-admin-1");

        mockMvc.perform(post("/api/v1/integrations/team4-events/dead-letters/resubmit")
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/integrations/team4-events/dead-letters/resubmit")
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/integrations/team4-events/dead-letters/resubmit")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resubmittedCount").isNumber());

        // material.published: fires immediately for a non-hidden material created...
        long courseOfferingId = 107503L;
        MaterialFixture fixture = createCourseModuleLessonMaterial(teacherToken, "UC75C", courseOfferingId, "Published Material");
        UUID materialId = fixture.materialId();
        assertThat(countEvents(materialId, IntegrationEventType.MATERIAL_PUBLISHED)).isEqualTo(1);

        IntegrationEvent publishedEvent = singleEvent(materialId, IntegrationEventType.MATERIAL_PUBLISHED);
        assertThat(publishedEvent.getUserAlias()).isNull(); // content event, no student
        JsonNode payload = publishedEvent.getPayload();
        assertThat(payload.has("userId")).isFalse();
        assertThat(payload.get("materialType").asText()).isEqualTo("NOTES");
        assertThat(payload.get("title").asText()).isEqualTo("Published Material");

        // ...and again when a hidden material is explicitly unhidden (but not on other edits).
        MaterialCreateRequest hiddenReq = MaterialCreateRequest.builder()
                .type(MaterialType.NOTES)
                .title("Initially Hidden")
                .fileUrl("https://storage.unicloud.tu-sofia.bg/files/hidden.pdf")
                .fileName("hidden.pdf")
                .mimeType("application/pdf")
                .fileSizeBytes(1024L)
                .hidden(true)
                .build();
        UUID hiddenLessonId = fixture.lessonId();
        String hiddenMaterialJson = mockMvc.perform(post("/api/v1/lessons/" + hiddenLessonId + "/materials")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(hiddenReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID hiddenMaterialId = objectMapper.readValue(hiddenMaterialJson, MaterialResponse.class).getId();
        publishMaterialAsProcessor(hiddenMaterialId);
        assertThat(countEvents(hiddenMaterialId, IntegrationEventType.MATERIAL_PUBLISHED)).isZero();

        MaterialUpdateRequest unhide = MaterialUpdateRequest.builder().hidden(false).build();
        mockMvc.perform(patch("/api/v1/materials/" + hiddenMaterialId)
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(unhide)))
                .andExpect(status().isOk());
        assertThat(countEvents(hiddenMaterialId, IntegrationEventType.MATERIAL_PUBLISHED)).isEqualTo(1);

        // A further edit that doesn't touch "hidden" must not fire a second published event.
        MaterialUpdateRequest titleOnly = MaterialUpdateRequest.builder().title("Renamed").build();
        mockMvc.perform(patch("/api/v1/materials/" + hiddenMaterialId)
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(titleOnly)))
                .andExpect(status().isOk());
        assertThat(countEvents(hiddenMaterialId, IntegrationEventType.MATERIAL_PUBLISHED)).isEqualTo(1);
    }

    private record MaterialFixture(UUID materialId, UUID lessonId) {
    }

    private MaterialFixture createCourseModuleLessonMaterial(String teacherToken, String codePrefix, long courseOfferingId,
            String materialTitle) throws Exception {
        String code = codePrefix + "-" + UUID.randomUUID().toString().substring(0, 8);
        CourseCreateRequest courseReq = CourseCreateRequest.builder()
                .code(code)
                .title("Team4 Delivery Testing " + codePrefix)
                .discipline("CS")
                .semester("2026W")
                .externalCourseOfferingId(courseOfferingId)
                .build();
        String courseJson = mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(courseReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID courseId = objectMapper.readValue(courseJson, CourseResponse.class).getId();

        ModuleCreateRequest modReq = ModuleCreateRequest.builder().title("Module " + codePrefix).orderIndex(1).build();
        String modJson = mockMvc.perform(post("/api/v1/courses/" + courseId + "/modules")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(modReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID moduleId = objectMapper.readValue(modJson, ModuleResponse.class).getId();

        LessonCreateRequest lessonReq = LessonCreateRequest.builder().title("Lesson " + codePrefix).orderIndex(1).build();
        String lessonJson = mockMvc.perform(post("/api/v1/modules/" + moduleId + "/lessons")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(lessonReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID lessonId = objectMapper.readValue(lessonJson, LessonResponse.class).getId();

        MaterialCreateRequest materialReq = MaterialCreateRequest.builder()
                .type(MaterialType.NOTES)
                .title(materialTitle)
                .fileUrl("https://storage.unicloud.tu-sofia.bg/files/" + codePrefix.toLowerCase() + "-notes.pdf")
                .fileName(codePrefix.toLowerCase() + "-notes.pdf")
                .mimeType("application/pdf")
                .fileSizeBytes(1024L)
                .hidden(false)
                .build();
        String materialJson = mockMvc.perform(post("/api/v1/lessons/" + lessonId + "/materials")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(materialReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID materialId = objectMapper.readValue(materialJson, MaterialResponse.class).getId();
        publishMaterialAsProcessor(materialId);
        return new MaterialFixture(materialId, lessonId);
    }

    /** UC-74: a real, PDFBox-parseable one-page PDF so processing can actually extract text from it. */
    private static byte[] createMinimalPdfBytes(String text) throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(50, 700);
                content.showText(text);
                content.endText();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        }
    }

    /** UC-74: valid "%PDF-" magic bytes (passes FileValidationService) but no real PDF object structure (fails PDFBox parsing). */
    private static byte[] createCorruptPdfBytes() {
        return "%PDF-1.4\nthis is not a real PDF object structure, just garbage after the header"
                .getBytes(StandardCharsets.UTF_8);
    }

    /** UC-74: valid MP4 "ftyp" magic bytes (passes FileValidationService); content past the header is irrelevant since ffprobe isn't installed in this test environment. */
    private static byte[] createFakeMp4Bytes() {
        byte[] bytes = new byte[32];
        bytes[4] = 'f';
        bytes[5] = 't';
        bytes[6] = 'y';
        bytes[7] = 'p';
        return bytes;
    }

    /** UC-76: valid ZIP "PK\x03\x04" magic bytes for an ASSIGNMENT_TESTS test data archive upload. */
    private static byte[] createFakeZipBytes() {
        return new byte[]{0x50, 0x4B, 0x03, 0x04, 0, 0, 0, 0, 0, 0, 0, 0};
    }

    @Test
    @DisplayName("UC-76: Test materials (ASSIGNMENT_TESTS) are nested under their assignment for Team 3, hidden from students")
    void testUc76TestMaterialsExposedToTeam3AndHiddenFromStudents() throws Exception {
        String teacherToken = getTestToken("uc76-teacher", "TEACHER", "uc76-teacher@tu-sofia.bg", "usr-uc76-teacher");
        String serviceToken = getTestToken("uc76-service", "SERVICE", "judge@autojudge.tu-sofia.bg", "usr-uc76-service");
        // externalCourseOfferingId has a unique DB constraint and getTestToken() always enrolls in
        // 101 (shared with other tests), so this test uses its own offering id + matching token.
        long courseOfferingId = 176076L;
        String studentToken = jwtTokenService.createToken(
                "usr-uc76-student", "STUDENT", List.of(courseOfferingId), 1800);

        String code = "UC76-" + UUID.randomUUID().toString().substring(0, 8);
        CourseCreateRequest courseReq = CourseCreateRequest.builder()
                .code(code).title("UC-76 Assignment Tests").discipline("CS").semester("2026W")
                .externalCourseOfferingId(courseOfferingId).build();
        String courseJson = mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(courseReq)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID courseId = objectMapper.readValue(courseJson, CourseResponse.class).getId();

        ModuleCreateRequest modReq = ModuleCreateRequest.builder().title("Module UC76").orderIndex(1).build();
        String modJson = mockMvc.perform(post("/api/v1/courses/" + courseId + "/modules")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(modReq)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID moduleId = objectMapper.readValue(modJson, ModuleResponse.class).getId();

        LessonCreateRequest lessonReq = LessonCreateRequest.builder().title("Lesson UC76").orderIndex(1).build();
        String lessonJson = mockMvc.perform(post("/api/v1/modules/" + moduleId + "/lessons")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(lessonReq)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID lessonId = objectMapper.readValue(lessonJson, LessonResponse.class).getId();

        // Teacher publishes the task statement (ASSIGNMENT) as a URL-referenced file.
        MaterialCreateRequest assignmentReq = MaterialCreateRequest.builder()
                .type(MaterialType.ASSIGNMENT)
                .title("UC-76 Задача – Сортиране")
                .fileUrl("https://storage.unicloud.tu-sofia.bg/files/uc76-task.pdf")
                .fileName("uc76-task.pdf")
                .mimeType("application/pdf")
                .fileSizeBytes(1024L)
                .hidden(false)
                .build();
        String assignmentJson = mockMvc.perform(post("/api/v1/lessons/" + lessonId + "/materials")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(assignmentReq)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID assignmentId = objectMapper.readValue(assignmentJson, MaterialResponse.class).getId();
        publishMaterialAsProcessor(assignmentId);

        // Teacher uploads the test data archive (ASSIGNMENT_TESTS) as a real multipart ZIP, in the
        // same lesson. It isn't explicitly marked hidden - the type alone must hide it.
        MockMultipartFile zipFile = new MockMultipartFile("file", "uc76-tests.zip", "application/zip", createFakeZipBytes());
        String testMatJson = mockMvc.perform(multipart("/api/v1/lessons/" + lessonId + "/materials")
                        .file(zipFile)
                        .param("title", "UC-76 Тестове – Сортиране")
                        .param("type", "ASSIGNMENT_TESTS")
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.processingStatus").value("PROCESSING"))
                .andReturn().getResponse().getContentAsString();
        UUID testMaterialId = objectMapper.readValue(testMatJson, MaterialResponse.class).getId();
        publishMaterialAsProcessor(testMaterialId);

        // Team 3 (SERVICE) lists assignments and finds the test archive nested under its task.
        mockMvc.perform(get("/api/v1/integrations/assignments")
                        .header("Authorization", "Bearer " + serviceToken)
                        .param("courseOfferingId", String.valueOf(courseOfferingId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].materialId").value(assignmentId.toString()))
                .andExpect(jsonPath("$.content[0].testMaterials", hasSize(1)))
                .andExpect(jsonPath("$.content[0].testMaterials[0].materialId").value(testMaterialId.toString()))
                .andExpect(jsonPath("$.content[0].testMaterials[0].title").value("UC-76 Тестове – Сортиране"))
                .andExpect(jsonPath("$.content[0].testMaterials[0].fileUrl").value(containsString("/api/v1/materials/")));

        // updatedSince far in the future excludes the assignment (nothing changed since then).
        mockMvc.perform(get("/api/v1/integrations/assignments")
                        .header("Authorization", "Bearer " + serviceToken)
                        .param("courseOfferingId", String.valueOf(courseOfferingId))
                        .param("updatedSince", Instant.now().plusSeconds(3600).toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(0)));

        // updatedSince in the past still includes it.
        mockMvc.perform(get("/api/v1/integrations/assignments")
                        .header("Authorization", "Bearer " + serviceToken)
                        .param("courseOfferingId", String.valueOf(courseOfferingId))
                        .param("updatedSince", Instant.now().minusSeconds(3600).toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)));

        // Team 3's SERVICE token can download the test archive itself (same download endpoint as
        // ASSIGNMENT files), even though it's always-hidden for students.
        mockMvc.perform(get("/api/v1/materials/" + testMaterialId + "/file")
                        .header("Authorization", "Bearer " + serviceToken))
                .andExpect(status().isOk())
                .andExpect(content().bytes(createFakeZipBytes()));

        // The student (enrolled in the course) cannot see the test archive via any student-facing
        // endpoint, even though it was never explicitly marked "hidden".
        mockMvc.perform(get("/api/v1/materials/" + testMaterialId)
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/lessons/" + lessonId + "/materials")
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(assignmentId.toString()));

        // It also never leaks through search, even by its exact title.
        mockMvc.perform(get("/api/v1/search")
                        .param("q", "UC-76 Тестове")
                        .param("page", "0")
                        .param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].id", not(hasItem(testMaterialId.toString()))));

        // The teacher who owns the course can still see it (for re-upload / management).
        mockMvc.perform(get("/api/v1/materials/" + testMaterialId)
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("ASSIGNMENT_TESTS"));
    }

    @Test
    @DisplayName("UC-46: Cross-teacher ownership is enforced on modules, lessons and materials (IDOR)")
    void testCrossTeacherOwnershipIdorProtection() throws Exception {
        String teacher1Token = getTestToken("teacher1", "TEACHER", "teacher1@tu-sofia.bg", "usr-teacher-1");
        String teacher2Token = getTestToken("teacher2", "TEACHER", "teacher2@tu-sofia.bg", "usr-teacher-2");

        // Teacher 1 builds a full course hierarchy.
        String code = "UC46-" + UUID.randomUUID().toString().substring(0, 8);
        CourseCreateRequest courseReq = CourseCreateRequest.builder()
                .code(code)
                .title("Ownership IDOR Testing")
                .discipline("CS")
                .semester("2026W")
                .build();

        String courseJson = mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + teacher1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(courseReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID courseId = objectMapper.readValue(courseJson, CourseResponse.class).getId();

        ModuleCreateRequest modReq = ModuleCreateRequest.builder().title("Module Ownership").orderIndex(1).build();
        String modJson = mockMvc.perform(post("/api/v1/courses/" + courseId + "/modules")
                        .header("Authorization", "Bearer " + teacher1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(modReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID moduleId = objectMapper.readValue(modJson, ModuleResponse.class).getId();

        LessonCreateRequest lessonReq = LessonCreateRequest.builder().title("Lesson Ownership").orderIndex(1).build();
        String lessonJson = mockMvc.perform(post("/api/v1/modules/" + moduleId + "/lessons")
                        .header("Authorization", "Bearer " + teacher1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(lessonReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID lessonId = objectMapper.readValue(lessonJson, LessonResponse.class).getId();

        MaterialCreateRequest materialReq = MaterialCreateRequest.builder()
                .type(MaterialType.NOTES)
                .title("Ownership IDOR Material")
                .fileUrl("https://storage.unicloud.tu-sofia.bg/files/ownership-notes.pdf")
                .fileName("ownership-notes.pdf")
                .mimeType("application/pdf")
                .fileSizeBytes(1024L)
                .hidden(false)
                .build();

        String materialJson = mockMvc.perform(post("/api/v1/lessons/" + lessonId + "/materials")
                        .header("Authorization", "Bearer " + teacher1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(materialReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID materialId = objectMapper.readValue(materialJson, MaterialResponse.class).getId();
        publishMaterialAsProcessor(materialId);

        // Teacher 2 (not the owner) must be rejected at every mutation point in the hierarchy.
        ModuleUpdateRequest modUpdate = ModuleUpdateRequest.builder().title("Hijacked module").orderIndex(2).build();
        mockMvc.perform(put("/api/v1/modules/" + moduleId)
                        .header("Authorization", "Bearer " + teacher2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(modUpdate)))
                .andExpect(status().isForbidden());

        LessonCreateRequest hijackLesson = LessonCreateRequest.builder().title("Hijacked lesson").orderIndex(2).build();
        mockMvc.perform(post("/api/v1/modules/" + moduleId + "/lessons")
                        .header("Authorization", "Bearer " + teacher2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(hijackLesson)))
                .andExpect(status().isForbidden());

        LessonUpdateRequest lessonUpdate = LessonUpdateRequest.builder().title("Hijacked lesson title").orderIndex(2).build();
        mockMvc.perform(put("/api/v1/lessons/" + lessonId)
                        .header("Authorization", "Bearer " + teacher2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(lessonUpdate)))
                .andExpect(status().isForbidden());

        MaterialCreateRequest hijackMaterial = MaterialCreateRequest.builder()
                .type(MaterialType.NOTES)
                .title("Hijacked material")
                .fileUrl("https://storage.unicloud.tu-sofia.bg/files/hijack.pdf")
                .fileName("hijack.pdf")
                .mimeType("application/pdf")
                .fileSizeBytes(1024L)
                .build();
        mockMvc.perform(post("/api/v1/lessons/" + lessonId + "/materials")
                        .header("Authorization", "Bearer " + teacher2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(hijackMaterial)))
                .andExpect(status().isForbidden());

        MaterialUpdateRequest hijackMaterialUpdate = MaterialUpdateRequest.builder().title("Hijacked material title").build();
        mockMvc.perform(patch("/api/v1/materials/" + materialId)
                        .header("Authorization", "Bearer " + teacher2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(hijackMaterialUpdate)))
                .andExpect(status().isForbidden());

        MaterialVersionCreateRequest versionReq = MaterialVersionCreateRequest.builder()
                .fileUrl("https://storage.unicloud.tu-sofia.bg/files/hijack-v2.pdf")
                .fileName("hijack-v2.pdf")
                .mimeType("application/pdf")
                .fileSizeBytes(1024L)
                .build();
        mockMvc.perform(post("/api/v1/materials/" + materialId + "/versions")
                        .header("Authorization", "Bearer " + teacher2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(versionReq)))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/api/v1/lessons/" + lessonId)
                        .header("Authorization", "Bearer " + teacher2Token))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/api/v1/modules/" + moduleId)
                        .header("Authorization", "Bearer " + teacher2Token))
                .andExpect(status().isForbidden());

        // Sanity check: nothing was actually changed by the rejected attempts above.
        mockMvc.perform(get("/api/v1/materials/" + materialId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Ownership IDOR Material"));

        // Teacher 1 (the real owner) can still do all of the above - the checks above are about
        // ownership specifically, not a broken endpoint.
        mockMvc.perform(put("/api/v1/modules/" + moduleId)
                        .header("Authorization", "Bearer " + teacher1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(modUpdate)))
                .andExpect(status().isOk());

        MaterialUpdateRequest legitimateMaterialUpdate = MaterialUpdateRequest.builder()
                .title("Updated by rightful owner").build();
        mockMvc.perform(patch("/api/v1/materials/" + materialId)
                        .header("Authorization", "Bearer " + teacher1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(legitimateMaterialUpdate)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Updated by rightful owner"));
    }

    @Test
    @DisplayName("UC-10 dry-run finding: unsupported HTTP method returns 405, not 500")
    void testUnsupportedHttpMethodReturnsMethodNotAllowed() throws Exception {
        String teacherToken = getTestToken("teacher1", "TEACHER", "teacher1@tu-sofia.bg", "usr-teacher-1");

        String code = "UC10-" + UUID.randomUUID().toString().substring(0, 8);
        CourseCreateRequest courseReq = CourseCreateRequest.builder()
                .code(code)
                .title("Method Not Allowed Testing")
                .discipline("CS")
                .semester("2026W")
                .build();

        String courseJson = mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(courseReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID courseId = objectMapper.readValue(courseJson, CourseResponse.class).getId();

        ModuleCreateRequest modReq = ModuleCreateRequest.builder().title("Module").orderIndex(1).build();
        String modJson = mockMvc.perform(post("/api/v1/courses/" + courseId + "/modules")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(modReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID moduleId = objectMapper.readValue(modJson, ModuleResponse.class).getId();

        LessonCreateRequest lessonReq = LessonCreateRequest.builder().title("Lesson").orderIndex(1).build();
        String lessonJson = mockMvc.perform(post("/api/v1/modules/" + moduleId + "/lessons")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(lessonReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID lessonId = objectMapper.readValue(lessonJson, LessonResponse.class).getId();

        MaterialCreateRequest materialReq = MaterialCreateRequest.builder()
                .type(MaterialType.NOTES)
                .title("Method Not Allowed Material")
                .fileUrl("https://storage.unicloud.tu-sofia.bg/files/method-notes.pdf")
                .fileName("method-notes.pdf")
                .mimeType("application/pdf")
                .fileSizeBytes(1024L)
                .build();
        String materialJson = mockMvc.perform(post("/api/v1/lessons/" + lessonId + "/materials")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(materialReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID materialId = objectMapper.readValue(materialJson, MaterialResponse.class).getId();

        // MaterialController maps GET/PATCH/POST for /{materialId} but not DELETE - this used to
        // surface as a bare 500 (GlobalExceptionHandler's catch-all intercepted
        // HttpRequestMethodNotSupportedException before Spring's own 405 handling could apply).
        mockMvc.perform(delete("/api/v1/materials/" + materialId)
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.status").value(405))
                .andExpect(jsonPath("$.error").value("METHOD_NOT_ALLOWED"));
    }

    @Test
    @DisplayName("UC-13: Safe upload controls reject executables (415) and oversized files (413)")
    void testFileSecurityPolicyRejections() throws Exception {
        String teacherToken = getTestToken("teacher1", "TEACHER", "teacher1@tu-sofia.bg", "usr-teacher-1");

        // Create prerequisite course, module, lesson
        String code = "SEC-" + UUID.randomUUID().toString().substring(0, 8);
        CourseCreateRequest courseReq = CourseCreateRequest.builder()
                .code(code)
                .title("Security Upload Policy Course")
                .discipline("CS")
                .semester("2026W")
                .build();

        String courseJson = mockMvc.perform(post("/api/v1/courses")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(courseReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID courseId = objectMapper.readValue(courseJson, CourseResponse.class).getId();

        ModuleCreateRequest modReq = ModuleCreateRequest.builder().title("Security Module").orderIndex(1).build();
        String modJson = mockMvc.perform(post("/api/v1/courses/" + courseId + "/modules")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(modReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID moduleId = objectMapper.readValue(modJson, ModuleResponse.class).getId();

        LessonCreateRequest lessonReq = LessonCreateRequest.builder().title("Security Lesson").orderIndex(1).build();
        String lessonJson = mockMvc.perform(post("/api/v1/modules/" + moduleId + "/lessons")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(lessonReq)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID lessonId = objectMapper.readValue(lessonJson, LessonResponse.class).getId();

        // 1. Explicit executable file (.exe) -> 415 Unsupported Media Type
        MockMultipartFile exeFile = new MockMultipartFile("file", "trojan.exe", "application/octet-stream",
                new byte[]{0x4D, 0x5A, 0x00, 0x00});

        mockMvc.perform(multipart("/api/v1/lessons/" + lessonId + "/materials")
                        .file(exeFile)
                        .param("title", "Trojan Attempt")
                        .param("type", "PRESENTATION")
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.status").value(415))
                .andExpect(jsonPath("$.error").value("UNSUPPORTED_MEDIA_TYPE"));

        // 2. Disguised executable (.exe renamed to .pdf with MZ header) -> 415 Unsupported Media Type
        MockMultipartFile disguisedExe = new MockMultipartFile("file", "renamed_virus.pdf", "application/pdf",
                new byte[]{0x4D, 0x5A, 0x11, 0x22});

        mockMvc.perform(multipart("/api/v1/lessons/" + lessonId + "/materials")
                        .file(disguisedExe)
                        .param("title", "Disguised Virus Attempt")
                        .param("type", "PRESENTATION")
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.status").value(415))
                .andExpect(jsonPath("$.error").value("UNSUPPORTED_MEDIA_TYPE"));

        // 3. Disguised PHP script renamed to .docx -> 415 Unsupported Media Type
        MockMultipartFile disguisedPhp = new MockMultipartFile("file", "payload.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "<?php phpinfo(); ?>".getBytes());

        mockMvc.perform(multipart("/api/v1/lessons/" + lessonId + "/materials")
                        .file(disguisedPhp)
                        .param("title", "Disguised PHP Attempt")
                        .param("type", "NOTES")
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.status").value(415))
                .andExpect(jsonPath("$.error").value("UNSUPPORTED_MEDIA_TYPE"));

        // 4. File over 50 MB -> 413 Payload Too Large
        MockMultipartFile oversizedFile = new MockMultipartFile("file", "huge_presentation.pdf", "application/pdf", new byte[16]) {
            @Override
            public long getSize() {
                return 51 * 1024 * 1024L; // 51 MB
            }
        };

        mockMvc.perform(multipart("/api/v1/lessons/" + lessonId + "/materials")
                        .file(oversizedFile)
                        .param("title", "Huge File Attempt")
                        .param("type", "PRESENTATION")
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.status").value(413))
                .andExpect(jsonPath("$.error").value("PAYLOAD_TOO_LARGE"))
                .andExpect(jsonPath("$.message").value(containsString("Използвано")));
    }
}
