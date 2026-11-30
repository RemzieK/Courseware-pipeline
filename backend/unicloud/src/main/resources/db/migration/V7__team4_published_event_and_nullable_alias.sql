-- UC-75: material.published is a content event (no student involved), so user_alias must be
-- nullable for it. Also widen the event_type check to allow the new type.
ALTER TABLE integration_events
    ALTER COLUMN user_alias DROP NOT NULL;

ALTER TABLE integration_events
    DROP CONSTRAINT chk_integration_events_type;

ALTER TABLE integration_events
    ADD CONSTRAINT chk_integration_events_type
        CHECK (event_type IN ('material.viewed', 'material.read', 'material.unread', 'material.uploaded', 'material.published'));
