-- UC-76: new material type for test data archives attached to an ASSIGNMENT.
ALTER TABLE materials DROP CONSTRAINT chk_materials_type;
ALTER TABLE materials
    ADD CONSTRAINT chk_materials_type
    CHECK (type IN ('NOTES', 'PRESENTATION', 'VIDEO_LINK', 'ASSIGNMENT', 'LITERATURE', 'ASSIGNMENT_TESTS'));
