package bg.tu.unicloud.seed;

import com.fasterxml.jackson.databind.ObjectMapper;
import bg.tu.unicloud.dto.AuthTokenRequest;
import bg.tu.unicloud.model.Course;
import bg.tu.unicloud.model.Material;
import bg.tu.unicloud.model.MaterialType;
import bg.tu.unicloud.model.MaterialVersion;
import bg.tu.unicloud.repository.CourseRepository;
import bg.tu.unicloud.repository.MaterialRepository;
import bg.tu.unicloud.repository.MaterialVersionRepository;
import bg.tu.unicloud.repository.UserRepository;
import bg.tu.unicloud.storage.StorageService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:demo-seeder;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"
})
@ActiveProfiles("demo")
@AutoConfigureMockMvc
class DemoDataSeederTest {

    @Autowired
    private DemoDataSeeder demoDataSeeder;

    @Autowired
    private CourseRepository courseRepository;

    @Autowired
    private MaterialRepository materialRepository;

    @Autowired
    private MaterialVersionRepository materialVersionRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private StorageService storageService;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @Transactional
    void seedsDemoCoursesWithOrderedStructureAndAccessibleMaterialFiles() throws Exception {
        List<Course> courses = courseRepository.findAll();
        assertThat(courses).hasSize(3);
        assertThat(courses).extracting(Course::getExternalCourseOfferingId)
                .containsExactlyInAnyOrder(101L, 205L, 306L);
        assertThat(userRepository.findByEmail("teacher1@tu-sofia.bg"))
                .get()
                .extracting(user -> user.getRole().name())
                .isEqualTo("TEACHER");

        assertThat(courses).allSatisfy(course -> {
            assertThat(course.getModules()).hasSize(2);
            assertThat(course.getModules()).extracting("orderIndex").containsExactly(0, 1);
            assertThat(course.getModules()).allSatisfy(module -> {
                assertThat(module.getLessons()).hasSize(1);
                assertThat(module.getLessons().getFirst().getOrderIndex()).isZero();
            });
        });

        List<Material> materials = materialRepository.findAll();
        Set<MaterialType> materialTypes = materials.stream()
                .map(Material::getType)
                .collect(Collectors.toSet());
        assertThat(materialTypes).containsExactlyInAnyOrder(MaterialType.NOTES, MaterialType.PRESENTATION,
                MaterialType.VIDEO_LINK, MaterialType.ASSIGNMENT, MaterialType.LITERATURE);
        assertThat(materials).allSatisfy(material -> assertThat(material.getTags()).isNotEmpty());
        assertThat(materials.stream()
                .filter(material -> material.getType() == MaterialType.VIDEO_LINK)
                .map(Material::getVideoUrl))
                .allSatisfy(videoUrl -> assertThat(videoUrl).startsWith("https://"));

        List<MaterialVersion> versions = materialVersionRepository.findAll();
        assertThat(versions).hasSize(11);
        for (MaterialVersion version : versions) {
            assertThat(version.getFileUrl()).contains("/api/v1/materials/");
            assertThat(version.getFileHash()).isNotBlank();
            assertThat(version.getMimeType()).isEqualTo("application/pdf");
            var resource = storageService.loadAsResource(version.getStoragePath());
            assertThat(resource.exists()).isTrue();
            try (var inputStream = resource.getInputStream()) {
                assertThat(new String(inputStream.readNBytes(8), java.nio.charset.StandardCharsets.US_ASCII))
                        .isEqualTo("%PDF-1.4");
            }
        }
    }

    @Test
    @Transactional
    void repeatedSeedingDoesNotCreateDuplicateRecords() throws Exception {
        long courseCount = courseRepository.count();
        long materialCount = materialRepository.count();
        long versionCount = materialVersionRepository.count();

        demoDataSeeder.run(new DefaultApplicationArguments(new String[0]));

        assertThat(courseRepository.count()).isEqualTo(courseCount);
        assertThat(materialRepository.count()).isEqualTo(materialCount);
        assertThat(materialVersionRepository.count()).isEqualTo(versionCount);
    }

    @Test
    void demoCoursesAppearInCatalogAndSampleFilesAreServedByTheApi() throws Exception {
        mockMvc.perform(get("/api/v1/courses").param("page", "0").param("size", "100"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].code", hasItem("DEMO-CLOUD-2026W")))
                .andExpect(jsonPath("$.content[*].code", hasItem("DEMO-JAVA-2026W")))
                .andExpect(jsonPath("$.content[*].code", hasItem("DEMO-DATA-2026W")));

        Course course = courseRepository.findByCode("DEMO-CLOUD-2026W").orElseThrow();
        mockMvc.perform(get("/api/v1/courses/" + course.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.modules").isArray())
                .andExpect(jsonPath("$.modules[0].title").value("Облачни основи"))
                .andExpect(jsonPath("$.modules[0].lessons[0].title").value("Модели на облачни услуги"));

        String studentToken = mockMvc.perform(post("/api/v1/auth/token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                AuthTokenRequest.builder().username("student1").build())))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        String token = objectMapper.readTree(studentToken).get("token").asText();
        Course dataCourse = courseRepository.findByCode("DEMO-DATA-2026W").orElseThrow();
        mockMvc.perform(get("/api/v1/courses/" + dataCourse.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        MaterialVersion version = materialVersionRepository.findAll().getFirst();
        mockMvc.perform(get("/api/v1/materials/" + version.getMaterial().getId() + "/file")
                        .param("version", String.valueOf(version.getVersionNumber())))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF))
                .andExpect(content().string(startsWith("%PDF-1.4")));
    }
}
