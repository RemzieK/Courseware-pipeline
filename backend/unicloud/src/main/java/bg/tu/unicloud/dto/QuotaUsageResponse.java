package bg.tu.unicloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Използвана квота за курс или преподавател")
public class QuotaUsageResponse {

    private String scope;
    private UUID scopeId;
    private long usedBytes;
    private long limitBytes;
    private long remainingBytes;
}
