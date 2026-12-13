package bg.tu.unicloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
@Schema(description = "Метаданни за заявка за директно качване в обектното хранилище")
public class PresignedUploadRequest {

    @NotBlank
    @Size(max = 255)
    private String fileName;

    @NotBlank
    @Size(max = 100)
    private String mimeType;

    @Positive(message = "Размерът на файла трябва да бъде положително число.")
    @Schema(description = "Размер на файла в байтове", example = "204800", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long fileSizeBytes;
}
