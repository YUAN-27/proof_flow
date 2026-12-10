CREATE TABLE investigation_runs (
    tenant_id VARCHAR(191) NOT NULL,
    case_id BINARY(16) NOT NULL,
    run_id BINARY(16) NOT NULL,
    evidence_set_version BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    error_code VARCHAR(24),
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (tenant_id, case_id, run_id),
    UNIQUE KEY uq_investigation_run_id (tenant_id, run_id),
    KEY ix_investigation_run_case_order (tenant_id, case_id, created_at, run_id),
    CONSTRAINT fk_investigation_run_case FOREIGN KEY (tenant_id, case_id)
        REFERENCES case_records (tenant_id, case_id) ON DELETE RESTRICT,
    CONSTRAINT chk_investigation_snapshot CHECK (evidence_set_version >= 0),
    CONSTRAINT chk_investigation_run_status CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED')),
    CONSTRAINT chk_investigation_run_error CHECK (
        (status = 'FAILED' AND error_code IS NOT NULL
            AND error_code IN ('TOOL_ERROR', 'VERIFICATION_FAILED', 'INTERNAL_ERROR'))
        OR (status <> 'FAILED' AND error_code IS NULL)
    )
) ENGINE = InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;

CREATE TABLE investigation_reports (
    tenant_id VARCHAR(191) NOT NULL,
    case_id BINARY(16) NOT NULL,
    run_id BINARY(16) NOT NULL,
    version BIGINT NOT NULL,
    report_json LONGTEXT NOT NULL,
    PRIMARY KEY (tenant_id, case_id, run_id, version),
    CONSTRAINT fk_investigation_report_run FOREIGN KEY (tenant_id, case_id, run_id)
        REFERENCES investigation_runs (tenant_id, case_id, run_id) ON DELETE RESTRICT,
    CONSTRAINT chk_investigation_report_version CHECK (version >= 1)
) ENGINE = InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
