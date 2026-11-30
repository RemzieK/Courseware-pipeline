package bg.tu.unicloud.dto;

import java.util.UUID;

public record MaterialReadSummaryDto(
        UUID materialId,
        String title,
        long studentCount
) {
}
