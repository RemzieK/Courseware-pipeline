package bg.tu.unicloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Брой публикувани учебни материали за външна курсова оферта")
public class CourseMaterialCountResponse {
    private Long courseOfferingId;
    private long publishedMaterials;
    private Instant updatedAt;
}
