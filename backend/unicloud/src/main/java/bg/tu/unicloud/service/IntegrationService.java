package bg.tu.unicloud.service;

import bg.tu.unicloud.dto.AssignmentIntegrationResponse;
import bg.tu.unicloud.dto.CourseMaterialCountResponse;
import bg.tu.unicloud.dto.PagedResponse;
import bg.tu.unicloud.dto.TestMaterialResponse;
import bg.tu.unicloud.model.Course;
import bg.tu.unicloud.model.Material;
import bg.tu.unicloud.model.MaterialType;
import bg.tu.unicloud.model.MaterialVersion;
import bg.tu.unicloud.model.ProcessingStatus;
import bg.tu.unicloud.repository.MaterialRepository;
import bg.tu.unicloud.util.PaginationUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class IntegrationService {

    private final MaterialRepository materialRepository;

    private static final Set<String> ALLOWED_SORT_FIELDS = Set.of("id", "updatedAt", "createdAt");

    @Transactional(readOnly = true)
    public PagedResponse<AssignmentIntegrationResponse> getAssignments(
            Long courseOfferingId, Instant updatedSince, Integer page, Integer size, String sort) {
        Pageable pageable = PaginationUtils.createPageable(
                page, size, sort, ALLOWED_SORT_FIELDS, "updatedAt", Sort.Direction.DESC
        );

        // Postgres can't infer the bind type for a bare ":updatedSince IS NULL" check (pgjdbc
        // parameter type inference quirk), so "no filter" is modelled as "since the epoch"
        // instead of passing a literal null down to the query.
        Instant effectiveUpdatedSince = updatedSince != null ? updatedSince : Instant.EPOCH;
        Page<Material> materials = materialRepository.findAssignmentsWithFilters(
                        courseOfferingId, effectiveUpdatedSince, Instant.now(), pageable);

        List<AssignmentIntegrationResponse> dtos = materials.getContent().stream()
                .map(this::mapToIntegrationResponse)
                .toList();

        return PagedResponse.<AssignmentIntegrationResponse>builder()
                .content(dtos)
                .page(materials.getNumber())
                .size(materials.getSize())
                .totalElements(materials.getTotalElements())
                .build();
    }

    @Transactional(readOnly = true)
    public List<CourseMaterialCountResponse> getCourseMaterialCounts(List<Long> courseOfferingIds) {
        Map<Long, CourseMaterialCountResponse> countsByCourseOfferingId = new HashMap<>();
        materialRepository.countPublishedMaterialsByCourseOfferingIds(courseOfferingIds).forEach(row -> {
            Long courseOfferingId = (Long) row[0];
            countsByCourseOfferingId.put(courseOfferingId, CourseMaterialCountResponse.builder()
                    .courseOfferingId(courseOfferingId)
                    .publishedMaterials(((Number) row[1]).longValue())
                    .updatedAt(row[2] != null ? (Instant) row[2] : null)
                    .build());
        });

        return courseOfferingIds.stream()
                .distinct()
                .map(courseOfferingId -> countsByCourseOfferingId.getOrDefault(courseOfferingId,
                        CourseMaterialCountResponse.builder()
                                .courseOfferingId(courseOfferingId)
                                .publishedMaterials(0)
                                .updatedAt(null)
                                .build()))
                .toList();
    }

    @Transactional(readOnly = true)
    public CourseMaterialCountResponse getCourseMaterialCount(Long courseOfferingId) {
        return getCourseMaterialCounts(List.of(courseOfferingId)).stream()
                .findFirst()
                .orElseGet(() -> CourseMaterialCountResponse.builder()
                        .courseOfferingId(courseOfferingId)
                        .publishedMaterials(0)
                        .updatedAt(null)
                        .build());
    }

    private AssignmentIntegrationResponse mapToIntegrationResponse(Material m) {
        Course course = m.getLesson() != null && m.getLesson().getModule() != null
                ? m.getLesson().getModule().getCourse() : null;

        String fileUrl = null;
        String sha256 = null;

        if (m.getVersions() != null && !m.getVersions().isEmpty()) {
            MaterialVersion latest = m.getVersions().get(0);
            fileUrl = "/api/v1/materials/" + m.getId() + "/file?version=" + latest.getVersionNumber();
            sha256 = latest.getFileHash();
        }

        // UC-76: test data archives (ASSIGNMENT_TESTS) live in the same lesson as the assignment
        // statement they belong to - there's no separate link table for this.
        List<TestMaterialResponse> testMaterials = m.getLesson() != null
                ? materialRepository.findByLessonIdAndTypeAndProcessingStatus(
                        m.getLesson().getId(), MaterialType.ASSIGNMENT_TESTS, ProcessingStatus.PUBLISHED).stream()
                        .map(this::mapToTestMaterialResponse)
                        .toList()
                : List.of();

        return AssignmentIntegrationResponse.builder()
                .materialId(m.getId())
                .courseOfferingId(course != null ? course.getExternalCourseOfferingId() : null)
                .title(m.getTitle())
                .version(m.getCurrentVersion())
                .fileUrl(fileUrl)
                .sha256(sha256)
                .updatedAt(m.getUpdatedAt())
                .testMaterials(testMaterials)
                .build();
    }

    private TestMaterialResponse mapToTestMaterialResponse(Material t) {
        String fileUrl = null;
        String sha256 = null;

        if (t.getVersions() != null && !t.getVersions().isEmpty()) {
            MaterialVersion latest = t.getVersions().get(0);
            fileUrl = "/api/v1/materials/" + t.getId() + "/file?version=" + latest.getVersionNumber();
            sha256 = latest.getFileHash();
        }

        return TestMaterialResponse.builder()
                .materialId(t.getId())
                .title(t.getTitle())
                .version(t.getCurrentVersion())
                .fileUrl(fileUrl)
                .sha256(sha256)
                .build();
    }
}
