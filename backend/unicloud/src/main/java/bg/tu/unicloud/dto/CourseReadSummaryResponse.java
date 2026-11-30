package bg.tu.unicloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.UUID;

@Schema(description = "Обобщени бройки студенти, прочели материалите в курс; без данни за отделни студенти")
public record CourseReadSummaryResponse(
        UUID courseId,
        String courseCode,
        List<MaterialReadSummaryDto> materials
) {
}
