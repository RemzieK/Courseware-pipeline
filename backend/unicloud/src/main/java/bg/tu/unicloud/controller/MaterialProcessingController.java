package bg.tu.unicloud.controller;

import bg.tu.unicloud.dto.MaterialProcessingResultRequest;
import bg.tu.unicloud.service.MaterialService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/internal/material-processing")
@RequiredArgsConstructor
@Tag(name = "Internal material processing")
public class MaterialProcessingController {

    private final MaterialService materialService;

    @PostMapping("/{materialId}/result")
    @Operation(summary = "Record a terminal material processing result",
            description = "Processor-only callback. Results are bound to the current material version.")
    public ResponseEntity<Void> recordResult(
            @PathVariable UUID materialId,
            @Valid @RequestBody MaterialProcessingResultRequest request) {
        materialService.recordProcessingResult(materialId, request);
        return ResponseEntity.noContent().build();
    }
}