-- UC-74: file processing lifecycle for materials (text/metadata extraction).
ALTER TABLE materials
    ADD COLUMN processing_status VARCHAR(20) NOT NULL DEFAULT 'PUBLISHED',
    ADD COLUMN extracted_text TEXT,
    ADD COLUMN processing_error VARCHAR(500);

ALTER TABLE materials
    ADD CONSTRAINT chk_materials_processing_status
    CHECK (processing_status IN ('UPLOADED', 'PROCESSING', 'PUBLISHED', 'REJECTED'));

CREATE INDEX idx_materials_lesson_hidden_status ON materials (lesson_id, is_hidden, processing_status);

ALTER TABLE material_versions
    ADD COLUMN page_count INTEGER,
    ADD COLUMN duration_seconds INTEGER;
