-- Communication is a projection over the canonical evidence rows, so older imports remain available.
CREATE INDEX idx_evidence_communication_device_time
  ON evidence (device_id, event_time DESC NULLS LAST, id DESC)
  WHERE upper(replace(replace(artifact_type, ' ', '_'), '-', '_')) IN
    ('CALL','CALLS','CALL_LOG','SMS','MMS','EMAIL','E_MAIL','CHAT','MESSAGE','MESSAGES','MESSAGING_APP','WHATSAPP','TELEGRAM');

CREATE TABLE communication_anomaly (
  id BIGSERIAL PRIMARY KEY,
  case_id BIGINT NOT NULL REFERENCES investigation_case(id),
  device_id BIGINT NOT NULL REFERENCES device(id),
  fingerprint VARCHAR(64) NOT NULL,
  type VARCHAR(100) NOT NULL,
  window_start TIMESTAMPTZ NOT NULL,
  window_end TIMESTAMPTZ NOT NULL CHECK (window_end > window_start),
  score DOUBLE PRECISION NOT NULL,
  observed_value DOUBLE PRECISION NOT NULL,
  expected_baseline DOUBLE PRECISION NOT NULL,
  explanation TEXT NOT NULL,
  method VARCHAR(100) NOT NULL,
  detected_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
  status VARCHAR(30) NOT NULL DEFAULT 'NEW'
    CHECK (status IN ('NEW','REVIEWED','RELEVANT','DISMISSED','NEEDS_INVESTIGATION')),
  notes TEXT,
  reviewed_at TIMESTAMPTZ,
  reviewed_by VARCHAR(255),
  UNIQUE (case_id, fingerprint)
);

CREATE INDEX idx_communication_anomaly_case_window ON communication_anomaly (case_id, window_start DESC, id DESC);
CREATE INDEX idx_communication_anomaly_device ON communication_anomaly (device_id);

CREATE TABLE communication_anomaly_evidence (
  anomaly_id BIGINT NOT NULL REFERENCES communication_anomaly(id) ON DELETE CASCADE,
  evidence_id BIGINT NOT NULL REFERENCES evidence(id) ON DELETE CASCADE,
  PRIMARY KEY (anomaly_id, evidence_id)
);

CREATE INDEX idx_communication_anomaly_evidence_evidence ON communication_anomaly_evidence (evidence_id);

CREATE TABLE communication_anomaly_review (
  id BIGSERIAL PRIMARY KEY,
  anomaly_id BIGINT NOT NULL REFERENCES communication_anomaly(id) ON DELETE CASCADE,
  previous_status VARCHAR(30) NOT NULL,
  status VARCHAR(30) NOT NULL,
  notes TEXT,
  reviewed_by VARCHAR(255) NOT NULL,
  reviewed_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_communication_anomaly_review_anomaly ON communication_anomaly_review (anomaly_id, id);

