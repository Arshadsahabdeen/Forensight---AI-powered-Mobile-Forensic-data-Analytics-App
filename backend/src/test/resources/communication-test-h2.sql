-- Anomaly tables for existing H2-backed report tests. PostgreSQL integration tests apply the real Flyway migration.
CREATE TABLE IF NOT EXISTS communication_anomaly (
  id BIGSERIAL PRIMARY KEY,
  case_id BIGINT NOT NULL REFERENCES investigation_case(id),
  device_id BIGINT NOT NULL REFERENCES device(id),
  fingerprint VARCHAR(64) NOT NULL,
  type VARCHAR(100) NOT NULL,
  window_start TIMESTAMP WITH TIME ZONE NOT NULL,
  window_end TIMESTAMP WITH TIME ZONE NOT NULL CHECK (window_end > window_start),
  score DOUBLE PRECISION NOT NULL,
  observed_value DOUBLE PRECISION NOT NULL,
  expected_baseline DOUBLE PRECISION NOT NULL,
  explanation TEXT NOT NULL,
  method VARCHAR(100) NOT NULL,
  detected_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
  status VARCHAR(30) NOT NULL DEFAULT 'NEW'
    CHECK (status IN ('NEW','REVIEWED','RELEVANT','DISMISSED','NEEDS_INVESTIGATION')),
  notes TEXT,
  reviewed_at TIMESTAMP WITH TIME ZONE,
  reviewed_by VARCHAR(255),
  UNIQUE (case_id, fingerprint)
);

CREATE INDEX IF NOT EXISTS idx_communication_anomaly_case_window ON communication_anomaly (case_id, window_start DESC, id DESC);
CREATE INDEX IF NOT EXISTS idx_communication_anomaly_device ON communication_anomaly (device_id);

CREATE TABLE IF NOT EXISTS communication_anomaly_evidence (
  anomaly_id BIGINT NOT NULL REFERENCES communication_anomaly(id) ON DELETE CASCADE,
  evidence_id BIGINT NOT NULL REFERENCES evidence(id) ON DELETE CASCADE,
  PRIMARY KEY (anomaly_id, evidence_id)
);

CREATE INDEX IF NOT EXISTS idx_communication_anomaly_evidence_evidence ON communication_anomaly_evidence (evidence_id);


