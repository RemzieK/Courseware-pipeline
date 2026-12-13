-- UC-105: outbox for "new or changed assignment" notifications to Team 3 (AutoJudge).
-- Written in the SAME transaction as the teacher's publish action (docs/ADR-002-resilience.md
-- section 3/4): the teacher's request never waits on Team 3, and a down Team 3 never loses a
-- notification - it just stays PENDING here until the background dispatcher delivers it.
CREATE TABLE team3_notification_events (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    material_id UUID NOT NULL,
    course_offering_id BIGINT,
    material_version INT NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    delivered_at TIMESTAMPTZ,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    last_error TEXT,
    CONSTRAINT chk_team3_notification_events_status
        CHECK (status IN ('PENDING', 'DELIVERED'))
);

CREATE INDEX idx_team3_notification_events_status
    ON team3_notification_events (status, occurred_at);
