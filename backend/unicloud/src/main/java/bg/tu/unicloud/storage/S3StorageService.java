package bg.tu.unicloud.storage;

import bg.tu.unicloud.exception.BadRequestException;
import bg.tu.unicloud.exception.ResourceNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@ConditionalOnProperty(name = "storage.provider", havingValue = "s3", matchIfMissing = true)
public class S3StorageService implements StorageService {

    private final S3Client s3Client;
    private final S3Presigner presigner;
    private final FileValidationService fileValidationService;
    private final String bucket;
    private final Duration urlTtl;

    public S3StorageService(
            S3Client s3Client,
            S3Presigner presigner,
            FileValidationService fileValidationService,
            @Value("${storage.s3.bucket:unicloud}") String bucket,
            @Value("${storage.s3.presigned-url-ttl-seconds:300}") long urlTtlSeconds) {
        if (urlTtlSeconds < 1 || urlTtlSeconds > 300) {
            throw new IllegalArgumentException("S3 presigned URL TTL must be between 1 and 300 seconds.");
        }
        this.s3Client = s3Client;
        this.presigner = presigner;
        this.fileValidationService = fileValidationService;
        this.bucket = bucket;
        this.urlTtl = Duration.ofSeconds(urlTtlSeconds);
    }

    @Override
    public StoredFile store(MultipartFile file, String subDirectory) {
        if (file == null || file.isEmpty()) {
            throw new BadRequestException("Файлът за качване не може да бъде празен.");
        }

        String originalFilename = file.getOriginalFilename() == null
                ? "file"
                : Paths.get(file.getOriginalFilename().replace('\\', '/')).getFileName().toString();
        String sanitizedFilename = originalFilename.replaceAll("[^a-zA-Z0-9._-]", "_");
        String key = buildObjectKey(subDirectory, UUID.randomUUID() + "_" + sanitizedFilename);
        String mimeType = fileValidationService.resolveMimeType(originalFilename);

        try {
            String sha256 = calculateSha256(file);
            PutObjectRequest request = PutObjectRequest.builder()
                    .bucket(bucket)
                    .key(key)
                    .contentType(mimeType)
                    .metadata(java.util.Map.of("sha256", sha256))
                    .build();
            try (InputStream input = file.getInputStream()) {
                s3Client.putObject(request, RequestBody.fromInputStream(input, file.getSize()));
            }
            log.info("Stored object: key={}, size={} bytes, hash={}", key, file.getSize(), sha256);
            return StoredFile.builder()
                    .storagePath(key)
                    .fileName(originalFilename)
                    .mimeType(mimeType)
                    .fileSizeBytes(file.getSize())
                    .fileHash(sha256)
                    .build();
        } catch (IOException e) {
            throw new IllegalStateException("Неуспешно качване на файла в обектното хранилище.", e);
        }
    }

    @Override
    public Resource loadAsResource(String storagePath) {
        String key = requireObjectKey(storagePath);
        return new AbstractResource() {
            @Override
            public String getDescription() {
                return "S3 object '" + key + "'";
            }

            @Override
            public InputStream getInputStream() {
                return s3Client.getObject(GetObjectRequest.builder().bucket(bucket).key(key).build());
            }
        };
    }

    @Override
    public void delete(String storagePath) {
        String key = requireObjectKey(storagePath);
        s3Client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
    }

    @Override
    public Optional<PresignedDownload> presignDownload(String storagePath) {
        String key = requireObjectKey(storagePath);
        var request = GetObjectRequest.builder().bucket(bucket).key(key).build();
        var presignRequest = GetObjectPresignRequest.builder()
                .signatureDuration(urlTtl)
                .getObjectRequest(request)
                .build();
        return Optional.of(new PresignedDownload(
                presigner.presignGetObject(presignRequest).url().toString(),
                Instant.now().plus(urlTtl)));
    }

    @Override
    public Optional<PresignedUpload> presignUpload(String storagePath, String mimeType) {
        String key = requireObjectKey(storagePath);
        PutObjectRequest putObjectRequest = PutObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .contentType(mimeType)
                .build();
        var presignRequest = PutObjectPresignRequest.builder()
                .signatureDuration(urlTtl)
                .putObjectRequest(putObjectRequest)
                .build();
        var signedRequest = presigner.presignPutObject(presignRequest);
        return Optional.of(new PresignedUpload(signedRequest.url().toString(), Instant.now().plus(urlTtl)));
    }

    @Override
    public Optional<StoredFile> inspectUploaded(String storagePath, String fileName) {
        String key = requireObjectKey(storagePath);
        var metadata = s3Client.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build());
        String sha256;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = s3Client.getObject(
                    GetObjectRequest.builder().bucket(bucket).key(key).build())) {
                byte[] buffer = new byte[8192];
                int bytesRead;
                while ((bytesRead = input.read(buffer)) != -1) {
                    digest.update(buffer, 0, bytesRead);
                }
            }
            sha256 = HexFormat.of().formatHex(digest.digest());
        } catch (IOException e) {
            throw new IllegalStateException("Неуспешна проверка на качения обект.", e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 алгоритъмът не е наличен.", e);
        }
        return Optional.of(StoredFile.builder()
                .storagePath(key)
                .fileName(fileName)
                .mimeType(metadata.contentType())
                .fileSizeBytes(metadata.contentLength())
                .fileHash(sha256)
                .build());
    }

    private static String buildObjectKey(String subDirectory, String filename) {
        String normalized = subDirectory == null ? "" : subDirectory.replace('\\', '/');
        if (normalized.startsWith("/") || java.util.Arrays.stream(normalized.split("/"))
                .anyMatch(segment -> segment.equals("..") || segment.equals("."))) {
            throw new BadRequestException("Невалиден път за обект в хранилището.");
        }
        return normalized.isBlank() ? filename : normalized.replaceAll("/+$", "") + "/" + filename;
    }

    private static String requireObjectKey(String storagePath) {
        if (storagePath == null || storagePath.isBlank() || storagePath.startsWith("/")
                || java.util.Arrays.stream(storagePath.replace('\\', '/').split("/"))
                        .anyMatch(segment -> segment.equals("..") || segment.equals("."))) {
            throw new ResourceNotFoundException("Невалиден ключ на обект в хранилището.");
        }
        return storagePath;
    }

    private static String calculateSha256(MultipartFile file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = file.getInputStream()) {
                byte[] buffer = new byte[8192];
                int bytesRead;
                while ((bytesRead = input.read(buffer)) != -1) {
                    digest.update(buffer, 0, bytesRead);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 алгоритъмът не е наличен.", e);
        }
    }
}
