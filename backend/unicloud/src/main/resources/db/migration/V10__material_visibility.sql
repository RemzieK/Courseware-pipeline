ALTER TABLE materials
    ADD COLUMN visibility_status VARCHAR(20) NOT NULL DEFAULT 'PUBLISHED',
    ADD COLUMN publish_at TIMESTAMPTZ;

UPDATE materials
SET visibility_status = 'DRAFT'
WHERE is_hidden = TRUE;

ALTER TABLE materials
    ADD CONSTRAINT chk_materials_visibility_status
    CHECK (visibility_status IN ('DRAFT', 'SCHEDULED', 'PUBLISHED'));

ALTER TABLE materials
    ADD CONSTRAINT chk_materials_scheduled_publish_at
    CHECK (
        visibility_status != 'SCHEDULED'
        OR publish_at IS NOT NULL
    );

CREATE INDEX idx_materials_visibility_publish_at
    ON materials (visibility_status, publish_at, processing_status);
