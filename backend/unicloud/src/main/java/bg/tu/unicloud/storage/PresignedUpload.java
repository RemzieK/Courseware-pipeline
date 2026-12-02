package bg.tu.unicloud.storage;

import java.time.Instant;

public record PresignedUpload(String url, Instant expiresAt) {
}
