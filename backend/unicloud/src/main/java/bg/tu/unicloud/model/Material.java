package bg.tu.unicloud.model;

import jakarta.persistence.*;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Represents a learning material (notes, presentation, video link, assignment, literature).
 */
@Entity
@Table(
        name = "materials",
        indexes = {
                @Index(name = "idx_materials_lesson_hidden", columnList = "lesson_id, is_hidden"),
                @Index(name = "idx_materials_type", columnList = "type")
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Material {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "lesson_id", nullable = false)
    private Lesson lesson;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "type", length = 30, nullable = false)
    private MaterialType type;

    @NotBlank
    @Size(max = 255)
    @Column(name = "title", length = 255, nullable = false)
    private String title;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    @Size(max = 1000)
    @Column(name = "video_url", length = 1000)
    private String videoUrl;

    @Builder.Default
    @Min(1)
    @Column(name = "current_version", nullable = false)
    private int currentVersion = 1;

    @Builder.Default
    @Column(name = "is_hidden", nullable = false)
    private boolean hidden = false;

    @Builder.Default
    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "visibility_status", length = 20, nullable = false)
    private MaterialVisibility visibilityStatus = MaterialVisibility.PUBLISHED;

    @Column(name = "publish_at")
    private Instant publishAt;

    /**
     * UC-74: materials with an uploaded file (PDF, video) go UPLOADED -> PROCESSING ->
     * PUBLISHED/REJECTED. Materials with nothing to process (video links, plain notes)
     * default straight to PUBLISHED, matching pre-UC-74 behaviour.
     */
    @Builder.Default
    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "processing_status", length = 20, nullable = false)
    private ProcessingStatus processingStatus = ProcessingStatus.PUBLISHED;

    @Column(name = "extracted_text", columnDefinition = "TEXT")
    private String extractedText;

    @Size(max = 500)
    @Column(name = "processing_error", length = 500)
    private String processingError;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @OneToMany(mappedBy = "material", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("versionNumber DESC")
    @Builder.Default
    private List<MaterialVersion> versions = new ArrayList<>();

    @ManyToMany(cascade = {CascadeType.PERSIST, CascadeType.MERGE}, fetch = FetchType.LAZY)
    @JoinTable(
            name = "material_tags",
            joinColumns = @JoinColumn(name = "material_id"),
            inverseJoinColumns = @JoinColumn(name = "tag_id")
    )
    @Builder.Default
    private Set<Tag> tags = new HashSet<>();

    @OneToMany(mappedBy = "material", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @Builder.Default
    private List<ReadMark> readMarks = new ArrayList<>();

    public void addVersion(MaterialVersion version) {
        versions.add(version);
        version.setMaterial(this);
    }

    public void addTag(Tag tag) {
        tags.add(tag);
        tag.getMaterials().add(this);
    }

    public void removeTag(Tag tag) {
        tags.remove(tag);
        tag.getMaterials().remove(this);
    }

    public boolean isEffectivelyPublished(Instant now) {
        if (visibilityStatus == MaterialVisibility.PUBLISHED) {
            return !hidden;
        }
        return visibilityStatus == MaterialVisibility.SCHEDULED
                && publishAt != null
                && !publishAt.isAfter(now);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        Material material = (Material) o;
        return id != null && id.equals(material.id);
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }
}

