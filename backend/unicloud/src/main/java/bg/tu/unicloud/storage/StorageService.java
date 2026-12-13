package bg.tu.unicloud.storage;

import org.springframework.core.io.Resource;
import org.springframework.web.multipart.MultipartFile;

import java.util.Optional;

public interface StorageService {
    StoredFile store(MultipartFile file, String subDirectory);
    Resource loadAsResource(String storagePath);
    void delete(String storagePath);
    Optional<PresignedDownload> presignDownload(String storagePath);
    Optional<PresignedUpload> presignUpload(String storagePath, String mimeType);
    Optional<StoredFile> inspectUploaded(String storagePath, String fileName);
}
