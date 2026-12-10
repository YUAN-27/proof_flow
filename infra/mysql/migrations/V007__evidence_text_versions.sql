CREATE TABLE evidence_text_versions (
    tenant_id VARCHAR(191) NOT NULL,
    case_id BINARY(16) NOT NULL,
    evidence_id BINARY(16) NOT NULL,
    version BIGINT NOT NULL,
    evidence_version_id BINARY(16) NOT NULL,
    evidence_set_version BIGINT NOT NULL,
    extracted_text LONGTEXT NOT NULL,
    extracted_at DATETIME(6) NOT NULL,
    PRIMARY KEY (tenant_id, case_id, evidence_id, version),
    UNIQUE KEY uq_evidence_text_revision (tenant_id, case_id, evidence_version_id),
    UNIQUE KEY uq_evidence_text_set_version (tenant_id, case_id, evidence_set_version),
    CONSTRAINT fk_evidence_text_attachment FOREIGN KEY (tenant_id, case_id, evidence_id)
        REFERENCES case_evidence (tenant_id, case_id, evidence_id) ON DELETE RESTRICT,
    CONSTRAINT chk_evidence_text_version CHECK (version >= 1 AND evidence_set_version >= 1),
    CONSTRAINT chk_evidence_text_body CHECK (CHAR_LENGTH(TRIM(extracted_text)) > 0)
) ENGINE = InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
