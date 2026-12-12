package bg.tu.unicloud.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.containers.wait.strategy.Wait;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
@EnabledIfSystemProperty(named = "uc65.run-minio-integration", matches = "true")
class S3StorageServiceIntegrationTest {

    private static final String ACCESS_KEY = "uc65-minio-user";
    private static final String SECRET_KEY = "uc65-minio-secret";
    private static final Path LOCAL_STORAGE_PATH = Path.of("target/uc65-storage-must-not-be-created");
    private static final String MINIO_IMAGE = System.getProperty(
            "uc65.minio.image",
            System.getenv().getOrDefault("UC65_MINIO_IMAGE", "minio/minio:latest"));

    @Container
    private static final GenericContainer<?> MINIO = new GenericContainer<>(
            DockerImageName.parse(MINIO_IMAGE))
            .withExposedPorts(9000)
            .withEnv("MINIO_ROOT_USER", ACCESS_KEY)
            .withEnv("MINIO_ROOT_PASSWORD", SECRET_KEY)
            .withEnv("MINIO_ACCESS_KEY", ACCESS_KEY)
            .withEnv("MINIO_SECRET_KEY", SECRET_KEY)
            .waitingFor(Wait.forHttp("/minio/health/ready").forPort(9000).forStatusCode(200));

    @DynamicPropertySource
    static void configureObjectStorage(DynamicPropertyRegistry registry) {
        registry.add("storage.provider", () -> "s3");
        registry.add("storage.s3.endpoint", S3StorageServiceIntegrationTest::minioEndpoint);
        registry.add("storage.s3.public-endpoint", S3StorageServiceIntegrationTest::minioEndpoint);
        registry.add("storage.s3.region", () -> "us-east-1");
        registry.add("storage.s3.bucket", () -> "uc65-test");
        registry.add("storage.s3.access-key", () -> ACCESS_KEY);
        registry.add("storage.s3.secret-key", () -> SECRET_KEY);
        registry.add("storage.s3.presigned-url-ttl-seconds", () -> "300");
        registry.add("storage.s3.create-bucket-if-missing", () -> "true");
        registry.add("storage.local.root-dir", () -> LOCAL_STORAGE_PATH.toString());
    }

    @Autowired
    private StorageService storageService;

    @Autowired
    private S3StorageService s3StorageService;

    @Test
    void storesFilesInObjectStorageAndPresignsUploadAndDownload() throws Exception {
        byte[] fileContents = "%PDF-1.4\nUC-65 integration\n%%EOF".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile("file", "lesson.pdf", "application/pdf", fileContents);

        StoredFile stored = storageService.store(file, "materials/uc65/v1");
        assertEquals(fileContents.length, stored.getFileSizeBytes());
        assertEquals("application/pdf", stored.getMimeType());
        assertArrayEquals(fileContents, storageService.loadAsResource(stored.getStoragePath()).getContentAsByteArray());

        String uploadKey = "materials/uc65/direct-upload.pdf";
        PresignedUpload presignedUpload = s3StorageService.presignUpload(uploadKey, "application/pdf")
                .orElseThrow();
        assertTrue(presignedUpload.expiresAt().isAfter(Instant.now()));
        assertTrue(presignedUpload.url().contains("X-Amz-Expires=300"));

        HttpClient httpClient = HttpClient.newHttpClient();
        HttpResponse<Void> uploadResponse = httpClient.send(
                HttpRequest.newBuilder(URI.create(presignedUpload.url()))
                        .header("Content-Type", "application/pdf")
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(fileContents))
                        .build(),
                HttpResponse.BodyHandlers.discarding());
        assertEquals(200, uploadResponse.statusCode());

        PresignedDownload presignedDownload = storageService.presignDownload(uploadKey).orElseThrow();
        assertTrue(presignedDownload.expiresAt().isAfter(Instant.now()));
        assertTrue(presignedDownload.expiresAt().isBefore(Instant.now().plusSeconds(301)));
        String downloadUrl = presignedDownload.url();
        HttpResponse<byte[]> downloadResponse = httpClient.send(
                HttpRequest.newBuilder(URI.create(downloadUrl)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, downloadResponse.statusCode());
        assertArrayEquals(fileContents, downloadResponse.body());

        storageService.delete(stored.getStoragePath());
        assertFalse(Files.exists(LOCAL_STORAGE_PATH));
    }

    private static String minioEndpoint() {
        return "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000);
    }
}
