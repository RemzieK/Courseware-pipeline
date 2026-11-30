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
@Schema(description = "UC-76: тестов архив (входни/очаквани изходни данни) за курсова задача, предоставян на Екип 3 (AutoJudge)")
public class TestMaterialResponse {

    @Schema(description = "Идентификатор на материала (тестовия архив)", example = "d7a26b3e-9c0b-4ef8-bb6d-6bb9bd380a44")
    private UUID materialId;

    @Schema(description = "Заглавие на тестовия архив", example = "Тестове – задача 1")
    private String title;

    @Schema(description = "Номер на текущата версия на файла", example = "1")
    private int version;

    @Schema(description = "URL за изтегляне на архива", example = "https://storage.example.com/files/task1-tests-v1.zip")
    private String fileUrl;

    @Schema(description = "SHA-256 хеш на файла", example = "4be1c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
    private String sha256;
}
