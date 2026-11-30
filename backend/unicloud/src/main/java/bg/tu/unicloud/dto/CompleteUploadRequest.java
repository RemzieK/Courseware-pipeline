package bg.tu.unicloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
@Schema(description = "Данни за потвърждаване на директно качен файл")
public class CompleteUploadRequest {

    @NotBlank
    @Size(max = 1000)
    private String objectKey;

    @NotBlank
    @Size(max = 255)
    private String fileName;

    @NotBlank
    @Size(max = 100)
    private String mimeType;
}
