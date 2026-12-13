package bg.tu.unicloud.repository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import bg.tu.unicloud.model.Material;
import bg.tu.unicloud.model.MaterialType;
import bg.tu.unicloud.model.MaterialVisibility;
import bg.tu.unicloud.model.ProcessingStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface MaterialRepository extends JpaRepository<Material, UUID>, JpaSpecificationExecutor<Material> {

        List<Material> findByLessonIdAndHiddenFalse(UUID lessonId);

        List<Material> findByVisibilityStatusAndPublishAtLessThanEqual(
                        MaterialVisibility visibilityStatus, Instant publishAt);

        List<Material> findByLessonId(UUID lessonId);

        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("SELECT m FROM Material m WHERE m.id = :id")
        Optional<Material> findByIdForUpdate(@Param("id") UUID id);

        List<Material> findByType(MaterialType type);

        @Query("SELECT m FROM Material m " +
                        "JOIN m.lesson l " +
                        "JOIN l.module mod " +
                        "JOIN mod.course c " +
                        "WHERE c.code = :courseCode AND m.type = :type AND m.hidden = false")
        List<Material> findByCourseCodeAndType(@Param("courseCode") String courseCode,
                        @Param("type") MaterialType type);

        @Query("SELECT m FROM Material m " +
                        "LEFT JOIN FETCH m.versions v " +
                        "LEFT JOIN FETCH m.tags t " +
                        "WHERE m.id = :id")
        Optional<Material> findByIdWithDetails(@Param("id") UUID id);

        @Query("""
                        SELECT m FROM Material m
                        JOIN m.lesson l
                        JOIN l.module mod
                        JOIN mod.course c
                        WHERE (:courseOfferingId IS NULL OR c.externalCourseOfferingId = :courseOfferingId)
                          AND m.type = bg.tu.unicloud.model.MaterialType.ASSIGNMENT
                          AND (m.hidden = false
                               OR (m.visibilityStatus = bg.tu.unicloud.model.MaterialVisibility.SCHEDULED
                                   AND m.publishAt IS NOT NULL
                                   AND m.publishAt <= :now))
                          AND (m.visibilityStatus = bg.tu.unicloud.model.MaterialVisibility.PUBLISHED
                               OR (m.visibilityStatus = bg.tu.unicloud.model.MaterialVisibility.SCHEDULED
                                   AND m.publishAt IS NOT NULL
                                   AND m.publishAt <= :now))
                          AND m.processingStatus = bg.tu.unicloud.model.ProcessingStatus.PUBLISHED
                          AND (m.updatedAt >= :updatedSince
                               OR EXISTS (
                                    SELECT 1 FROM Material t
                                    WHERE t.lesson = l
                                      AND t.type = bg.tu.unicloud.model.MaterialType.ASSIGNMENT_TESTS
                                      AND t.updatedAt >= :updatedSince
                               ))
                        """)
        org.springframework.data.domain.Page<Material> findAssignmentsWithFilters(
                        @Param("courseOfferingId") Long courseOfferingId,
                        @Param("updatedSince") Instant updatedSince,
                        @Param("now") Instant now,
                        org.springframework.data.domain.Pageable pageable);

        /** UC-76: the (always-hidden) ASSIGNMENT_TESTS test data archives attached to the assignment's lesson. */
        List<Material> findByLessonIdAndTypeAndProcessingStatus(
                        UUID lessonId, MaterialType type, ProcessingStatus processingStatus);

        @Query("""
                        SELECT m FROM Material m
                        JOIN m.lesson l
                        JOIN l.module mod
                        JOIN mod.course c
                        WHERE (m.hidden = false
                               OR (m.visibilityStatus = bg.tu.unicloud.model.MaterialVisibility.SCHEDULED
                                   AND m.publishAt IS NOT NULL
                                   AND m.publishAt <= CURRENT_TIMESTAMP))
                          AND (m.visibilityStatus = bg.tu.unicloud.model.MaterialVisibility.PUBLISHED
                               OR (m.visibilityStatus = bg.tu.unicloud.model.MaterialVisibility.SCHEDULED
                                   AND m.publishAt IS NOT NULL
                                   AND m.publishAt <= CURRENT_TIMESTAMP))
                          AND (:q IS NULL OR LOWER(m.title) LIKE LOWER(CONCAT('%', :q, '%'))
                               OR LOWER(m.description) LIKE LOWER(CONCAT('%', :q, '%')))
                          AND (:discipline IS NULL OR LOWER(c.discipline) LIKE LOWER(CONCAT('%', :discipline, '%')))
                        """)
        org.springframework.data.domain.Page<Material> searchMaterials(
                        @Param("q") String q,
                        @Param("discipline") String discipline,
                        org.springframework.data.domain.Pageable pageable);

        @Query("""
                        SELECT COUNT(m) FROM Material m
                        JOIN m.lesson l
                        JOIN l.module mod
                        JOIN mod.course c
                        WHERE c.id = :courseId
                          AND (m.hidden = false
                               OR (m.visibilityStatus = bg.tu.unicloud.model.MaterialVisibility.SCHEDULED
                                   AND m.publishAt IS NOT NULL
                                   AND m.publishAt <= CURRENT_TIMESTAMP))
                          AND m.type != bg.tu.unicloud.model.MaterialType.ASSIGNMENT_TESTS
                          AND m.processingStatus = bg.tu.unicloud.model.ProcessingStatus.PUBLISHED
                          AND (m.visibilityStatus = bg.tu.unicloud.model.MaterialVisibility.PUBLISHED
                               OR (m.visibilityStatus = bg.tu.unicloud.model.MaterialVisibility.SCHEDULED
                                   AND m.publishAt IS NOT NULL
                                   AND m.publishAt <= CURRENT_TIMESTAMP))
                        """)
        long countVisibleMaterialsByCourseId(@Param("courseId") UUID courseId);

        @Query("""
                        SELECT c.externalCourseOfferingId, COUNT(m), MAX(m.updatedAt)
                        FROM Material m
                        JOIN m.lesson l
                        JOIN l.module mod
                        JOIN mod.course c
                        WHERE c.externalCourseOfferingId IN :courseOfferingIds
                          AND m.type != bg.tu.unicloud.model.MaterialType.ASSIGNMENT_TESTS
                          AND (m.hidden = false
                               OR (m.visibilityStatus = bg.tu.unicloud.model.MaterialVisibility.SCHEDULED
                                   AND m.publishAt IS NOT NULL
                                   AND m.publishAt <= CURRENT_TIMESTAMP))
                          AND (m.visibilityStatus = bg.tu.unicloud.model.MaterialVisibility.PUBLISHED
                               OR (m.visibilityStatus = bg.tu.unicloud.model.MaterialVisibility.SCHEDULED
                                   AND m.publishAt IS NOT NULL
                                   AND m.publishAt <= CURRENT_TIMESTAMP))
                          AND m.processingStatus = bg.tu.unicloud.model.ProcessingStatus.PUBLISHED
                        GROUP BY c.externalCourseOfferingId
                        """)
        List<Object[]> countPublishedMaterialsByCourseOfferingIds(
                        @Param("courseOfferingIds") List<Long> courseOfferingIds);
}
