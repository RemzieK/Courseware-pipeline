package bg.tu.unicloud.dto;

import bg.tu.unicloud.model.ProcessingStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Terminal result from the material processing function")
public class MaterialProcessingResultRequest {

    @NotNull
    @Positive
    @Schema(description = "Version number processed", example = "2")
    private Integer versionNumber;

    @NotNull
    @Schema(description = "Terminal processing outcome", allowableValues = {"PUBLISHED", "REJECTED"})
    private ProcessingStatus status;

    @Size(max = 1000000)
    @Schema(description = "Text extracted from the file", maxLength = 1000000)
    private String extractedText;

    @PositiveOrZero
    @Schema(description = "Page count for documents", example = "12")
    private Integer pageCount;

    @PositiveOrZero
    @Schema(description = "Duration in seconds for video", example = "245")
    private Integer durationSeconds;

    @Size(max = 500)
    @Schema(description = "Failure reason, required for REJECTED", maxLength = 500)
    private String error;
}