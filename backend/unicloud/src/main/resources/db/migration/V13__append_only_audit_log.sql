CREATE SEQUENCE IF NOT EXISTS audit_log_sequence_seq START WITH 1 INCREMENT BY 1;

CREATE TABLE audit_log (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    sequence_number BIGINT NOT NULL DEFAULT nextval('audit_log_sequence_seq'),
    occurred_at TIMESTAMPTZ(3) NOT NULL,
    actor_sub VARCHAR(255) NOT NULL,
    actor_role VARCHAR(30) NOT NULL,
    action VARCHAR(50) NOT NULL,
    entity_type VARCHAR(50) NOT NULL,
    entity_id VARCHAR(255) NOT NULL,
    details TEXT,
    file_hash VARCHAR(64),
    previous_hash VARCHAR(64) NOT NULL,
    entry_hash VARCHAR(64) NOT NULL,
    CONSTRAINT uk_audit_log_sequence UNIQUE (sequence_number),
    CONSTRAINT uk_audit_log_entry_hash UNIQUE (entry_hash),
    CONSTRAINT chk_audit_log_actor_role CHECK (
        actor_role IN ('STUDENT', 'TEACHER', 'ADMIN', 'DEAN', 'INSPECTOR', 'SERVICE', 'PROCESSOR', 'SYSTEM')
    ),
    CONSTRAINT chk_audit_log_file_hash CHECK (
        file_hash IS NULL OR file_hash ~ '^[0-9a-f]{64}$'
    ),
    CONSTRAINT chk_audit_log_previous_hash CHECK (
        previous_hash ~ '^[0-9a-f]{64}$'
    ),
    CONSTRAINT chk_audit_log_entry_hash CHECK (
        entry_hash ~ '^[0-9a-f]{64}$'
    )
);

CREATE INDEX idx_audit_log_occurred_at ON audit_log (occurred_at DESC);
CREATE INDEX idx_audit_log_actor ON audit_log (actor_sub, occurred_at DESC);
CREATE INDEX idx_audit_log_entity ON audit_log (entity_type, entity_id, occurred_at DESC);

CREATE OR REPLACE FUNCTION prevent_audit_log_mutation()
RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE' THEN
        RAISE EXCEPTION 'AUDIT_LOG_APPEND_ONLY: UPDATE is prohibited';
    END IF;
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'AUDIT_LOG_APPEND_ONLY: DELETE is prohibited';
    END IF;
    RETURN NULL;
END;
$$;

CREATE TRIGGER trg_audit_log_append_only
BEFORE UPDATE OR DELETE ON audit_log
FOR EACH ROW EXECUTE FUNCTION prevent_audit_log_mutation();
