package bg.tu.unicloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

@Schema(description = "Краткотраен подписан адрес за изтегляне")
public record PresignedDownloadResponse(
        @Schema(description = "Подписан адрес за HTTP GET")
        String downloadUrl,
        @Schema(description = "Моментът, в който подписаният адрес изтича")
        Instant expiresAt,
        @Schema(description = "Име на файла")
        String fileName
) {
}
