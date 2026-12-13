package bg.tu.unicloud.repository;

import bg.tu.unicloud.model.MaterialVersion;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface MaterialVersionRepository extends JpaRepository<MaterialVersion, UUID> {

    List<MaterialVersion> findByMaterialIdOrderByVersionNumberDesc(UUID materialId);

    Optional<MaterialVersion> findByMaterialIdAndVersionNumber(UUID materialId, int versionNumber);

    @org.springframework.data.jpa.repository.Query("""
            SELECT COALESCE(SUM(v.fileSizeBytes), 0)
            FROM MaterialVersion v
            JOIN v.material m
            JOIN m.lesson l
            JOIN l.module mod
            JOIN mod.course c
            WHERE c.id = :courseId
            """)
    long sumBytesByCourseId(@org.springframework.data.repository.query.Param("courseId") UUID courseId);

    @org.springframework.data.jpa.repository.Query("""
            SELECT COALESCE(SUM(v.fileSizeBytes), 0)
            FROM MaterialVersion v
            JOIN v.material m
            JOIN m.lesson l
            JOIN l.module mod
            JOIN mod.course c
            WHERE c.teacher.id = :teacherId
            """)
    long sumBytesByTeacherId(@org.springframework.data.repository.query.Param("teacherId") UUID teacherId);
}

