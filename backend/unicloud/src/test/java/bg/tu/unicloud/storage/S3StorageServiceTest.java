package bg.tu.unicloud.storage;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

class S3StorageServiceTest {

    @Test
    void rejectsPresignedDownloadTtlAboveFiveMinutes() {
        S3Client s3Client = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        FileValidationService fileValidationService = mock(FileValidationService.class);

        assertThrows(IllegalArgumentException.class,
                () -> new S3StorageService(s3Client, presigner, fileValidationService, "unicloud", 301));
    }

    @Test
    void acceptsFiveMinutePresignedDownloadTtl() {
        S3Client s3Client = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        FileValidationService fileValidationService = mock(FileValidationService.class);

        assertDoesNotThrow(
                () -> new S3StorageService(s3Client, presigner, fileValidationService, "unicloud", 300));
    }
}
