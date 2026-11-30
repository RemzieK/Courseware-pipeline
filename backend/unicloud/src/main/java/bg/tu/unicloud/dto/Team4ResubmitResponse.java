package bg.tu.unicloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Резултат от ръчно повторно пускане на dead-letter събития към Екип 4 (UC-75)")
public class Team4ResubmitResponse {

    @Schema(description = "Брой събития, върнати от FAILED обратно в PENDING за нов опит", example = "2")
    private int resubmittedCount;
}
