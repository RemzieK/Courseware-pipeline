package bg.tu.unicloud.controller;

import bg.tu.unicloud.dto.AssignmentIntegrationResponse;
import bg.tu.unicloud.dto.CourseMaterialCountResponse;
import bg.tu.unicloud.dto.PagedResponse;
import bg.tu.unicloud.dto.Team4ResubmitResponse;
import bg.tu.unicloud.exception.BadRequestException;
import bg.tu.unicloud.integration.Team4WebhookDispatcher;
import bg.tu.unicloud.service.IntegrationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

@RestController
@RequestMapping("/api/v1/integrations")
@RequiredArgsConstructor
@Tag(name = "Integrations", description = "Интеграционни точки за Екип 3 (AutoJudge) и Екип 4")
public class IntegrationController {

    private final IntegrationService integrationService;
    private final Team4WebhookDispatcher team4WebhookDispatcher;

    @GetMapping("/courses/materials/count")
    @Operation(
            summary = "Брой публикувани материали по външни курсoви оферти",
            description = "Изисква роля SERVICE или ADMIN.")
    public ResponseEntity<List<CourseMaterialCountResponse>> getCourseMaterialCounts(
            @RequestParam List<String> courseOfferingIds) {
        if (courseOfferingIds == null || courseOfferingIds.isEmpty()) {
            throw new BadRequestException("Параметърът courseOfferingIds е задължителен.");
        }

        List<Long> ids;
        try {
            ids = courseOfferingIds.stream()
                    .flatMap(value -> Arrays.stream(value.split(",")))
                    .map(String::trim)
                    .filter(value -> !value.isBlank())
                    .map(Long::parseLong)
                    .distinct()
                    .toList();
        } catch (NumberFormatException e) {
            throw new BadRequestException("courseOfferingIds трябва да съдържа само цели числа.");
        }

        if (ids.isEmpty()) {
            throw new BadRequestException("Параметърът courseOfferingIds не може да бъде празен.");
        }

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(integrationService.getCourseMaterialCounts(ids));
    }

    @GetMapping("/courses/{courseOfferingId}/materials/count")
    @Operation(
            summary = "Брой публикувани материали за курсова оферта",
            description = "Изисква роля SERVICE или ADMIN.")
    public ResponseEntity<CourseMaterialCountResponse> getCourseMaterialCount(
            @PathVariable Long courseOfferingId) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(integrationService.getCourseMaterialCount(courseOfferingId));
    }

    @GetMapping("/assignments")
    @Operation(
            summary = "Списък с условия на курсови задачи за Екип 3 (AutoJudge)",
            description = """
                    Изисква роля SERVICE или ADMIN (Bearer токен от AutoJudge).
                    Връща странициран списък с материали от тип ASSIGNMENT, опционално филтриран по courseOfferingId.
                    Всеки запис включва SHA-256 хеш за проверка на целостта (UC-05) и UC-76: масив
                    testMaterials с тестовите архиви (ASSIGNMENT_TESTS) за същата задача.
                    updatedSince (UC-76) връща само задачи с ново условие или нови тестове след този момент.
                    """)
    @ApiResponse(responseCode = "200", description = "Успешно извлечен списък с условия",
            content = @Content(schema = @Schema(implementation = PagedResponse.class)))
    @ApiResponse(responseCode = "401", description = "Липсващ или невалиден Bearer токен",
            content = @Content(schema = @Schema(implementation = bg.tu.unicloud.dto.ErrorResponse.class)))
    @ApiResponse(responseCode = "403", description = "Ролята на токена не е SERVICE или ADMIN",
            content = @Content(schema = @Schema(implementation = bg.tu.unicloud.dto.ErrorResponse.class)))
    public ResponseEntity<PagedResponse<AssignmentIntegrationResponse>> getAssignments(
            @RequestParam(required = false) Long courseOfferingId,
            @RequestParam(required = false) Instant updatedSince,
            @RequestParam(required = false, defaultValue = "0") Integer page,
            @RequestParam(required = false, defaultValue = "50") Integer size,
            @RequestParam(required = false) String sort) {

        PagedResponse<AssignmentIntegrationResponse> response = integrationService.getAssignments(
                courseOfferingId, updatedSince, page, size, sort
        );

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(response);
    }

    @PostMapping("/team4-events/dead-letters/resubmit")
    @Operation(
            summary = "Ръчно повторно пускане на dead-letter събития към Екип 4 (UC-75)",
            description = """
                    Изисква роля ADMIN. Връща всички събития в статус FAILED (без доставка след 24 ч.
                    повторни опити) обратно в PENDING, с нулиран брояч на опитите - за нов пълен цикъл
                    от 24 ч. Нищо не се изтрива; „повторно пускане“ по docs/API_CONTRACTS.md §5.4.
                    """)
    @ApiResponse(responseCode = "200", description = "Резубмитнатите събития",
            content = @Content(schema = @Schema(implementation = Team4ResubmitResponse.class)))
    public ResponseEntity<Team4ResubmitResponse> resubmitDeadLetters() {
        int count = team4WebhookDispatcher.resubmitDeadLetters();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(Team4ResubmitResponse.builder().resubmittedCount(count).build());
    }
}
