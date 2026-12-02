package bg.tu.unicloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

@Schema(description = "URL за директно качване в обектното хранилище")
public record PresignedUploadResponse(
        @Schema(description = "Ключът на обекта; подава се при потвърждение на качването")
        String objectKey,
        @Schema(description = "Кратковалиден подписан адрес за HTTP PUT")
        String uploadUrl,
        @Schema(description = "Моментът, в който подписаният адрес изтича")
        Instant expiresAt) {
}
