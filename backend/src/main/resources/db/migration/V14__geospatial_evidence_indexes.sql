-- The original evidence table remains the source of geospatial observations.
CREATE INDEX idx_evidence_geo_device_time
  ON evidence (device_id, (CASE WHEN location_timestamp_status IS NULL THEN event_time ELSE location_event_time END), id)
  WHERE latitude BETWEEN -90 AND 90 AND longitude BETWEEN -180 AND 180;

CREATE INDEX idx_evidence_geo_device_type_time
  ON evidence (device_id, lower(artifact_type), (CASE WHEN location_timestamp_status IS NULL THEN event_time ELSE location_event_time END), id)
  WHERE latitude BETWEEN -90 AND 90 AND longitude BETWEEN -180 AND 180;
