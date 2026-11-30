package bg.tu.unicloud.repository;

import bg.tu.unicloud.dto.MaterialReadSummaryDto;
import bg.tu.unicloud.model.ReadMark;
import bg.tu.unicloud.model.Role;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ReadMarkRepository extends JpaRepository<ReadMark, UUID> {

    Optional<ReadMark> findByUserIdAndMaterialId(UUID userId, UUID materialId);

    boolean existsByUserIdAndMaterialId(UUID userId, UUID materialId);

    List<ReadMark> findByUserId(UUID userId);

    @Query("SELECT rm FROM ReadMark rm " +
           "JOIN rm.material m " +
           "JOIN m.lesson l " +
           "JOIN l.module mod " +
           "JOIN mod.course c " +
           "WHERE rm.user.id = :userId AND c.id = :courseId")
    List<ReadMark> findByUserIdAndCourseId(@Param("userId") UUID userId, @Param("courseId") UUID courseId);

    @Query("SELECT COUNT(rm) FROM ReadMark rm " +
           "JOIN rm.material m " +
           "JOIN m.lesson l " +
           "JOIN l.module mod " +
           "JOIN mod.course c " +
           "WHERE rm.user.id = :userId AND c.id = :courseId")
    long countByUserIdAndCourseId(@Param("userId") UUID userId, @Param("courseId") UUID courseId);

    @Query("""
            SELECT new bg.tu.unicloud.dto.MaterialReadSummaryDto(
                m.id, m.title, COUNT(DISTINCT rm.user.id))
            FROM Material m
            JOIN m.lesson l
            JOIN l.module mod
            JOIN mod.course c
            LEFT JOIN m.readMarks rm ON rm.user.role = :studentRole
            WHERE c.id = :courseId
            GROUP BY m.id, m.title
            ORDER BY m.title, m.id
            """)
    List<MaterialReadSummaryDto> getMaterialReadSummariesByCourseId(
            @Param("courseId") UUID courseId,
            @Param("studentRole") Role studentRole);

    void deleteByUserIdAndMaterialId(UUID userId, UUID materialId);
}
