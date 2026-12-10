ALTER TABLE evidence_occurrence
    ADD COLUMN media_sha256 VARCHAR(64),
    ADD COLUMN media_hash_verified BOOLEAN NOT NULL DEFAULT FALSE;
