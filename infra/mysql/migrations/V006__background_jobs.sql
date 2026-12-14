CREATE TABLE background_jobs (
    tenant_id VARCHAR(191) NOT NULL,
    job_id BINARY(16) NOT NULL,
    case_id BINARY(16) NOT NULL,
    kind VARCHAR(24) NOT NULL,
    subject_id BINARY(16) NOT NULL,
    idempotency_key BINARY(16) NOT NULL,
    state VARCHAR(16) NOT NULL,
    version BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    lease_until DATETIME(6),
    PRIMARY KEY (tenant_id, job_id),
    UNIQUE KEY uq_background_job_request (tenant_id, case_id, kind, idempotency_key),
    KEY ix_background_job_claim (tenant_id, kind, state, created_at, job_id),
    CONSTRAINT fk_background_job_case FOREIGN KEY (tenant_id, case_id)
        REFERENCES case_records (tenant_id, case_id) ON DELETE RESTRICT,
    CONSTRAINT chk_background_job_kind CHECK (kind IN ('INVESTIGATION', 'EXTRACT_EVIDENCE')),
    CONSTRAINT chk_background_job_state CHECK (state IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED')),
    CONSTRAINT chk_background_job_version CHECK (version >= 1),
    CONSTRAINT chk_background_job_lease CHECK ((state = 'RUNNING') = (lease_until IS NOT NULL))
) ENGINE = InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
