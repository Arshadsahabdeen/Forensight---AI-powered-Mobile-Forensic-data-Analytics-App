ALTER TABLE evidence
    ADD COLUMN location_source VARCHAR(120),
    ADD COLUMN location_event_time TIMESTAMP,
    ADD COLUMN location_timestamp_status VARCHAR(20),
    ADD COLUMN location_original_timestamp VARCHAR(120),
    ADD COLUMN location_original_timezone VARCHAR(40),
    ADD COLUMN location_accuracy_meters DOUBLE PRECISION CHECK (location_accuracy_meters >= 0 AND location_accuracy_meters < 'Infinity'::DOUBLE PRECISION),
    ADD COLUMN application_source VARCHAR(120),
    ADD COLUMN communication_direction VARCHAR(40),
    ADD COLUMN call_duration_seconds BIGINT CHECK (call_duration_seconds >= 0),
    ADD COLUMN communication_group VARCHAR(255);
