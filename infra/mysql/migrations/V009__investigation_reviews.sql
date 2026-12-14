CREATE TABLE investigation_reviews (
    tenant_id VARCHAR(191) NOT NULL,
    case_id BINARY(16) NOT NULL,
    run_id BINARY(16) NOT NULL,
    report_version BIGINT NOT NULL,
    version BIGINT NOT NULL,
    status VARCHAR(24) NOT NULL,
    reviewed_by VARCHAR(191) NOT NULL,
    reviewed_at DATETIME(6) NOT NULL,
    note VARCHAR(2000),
    PRIMARY KEY (tenant_id, case_id, run_id, report_version),
    CONSTRAINT fk_investigation_review_report FOREIGN KEY (tenant_id, case_id, run_id, report_version)
        REFERENCES investigation_reports (tenant_id, case_id, run_id, version) ON DELETE RESTRICT,
    CONSTRAINT chk_investigation_review_status CHECK (status IN ('APPROVED', 'CHANGES_REQUESTED')),
    CONSTRAINT chk_investigation_review_version CHECK (version >= 2),
    CONSTRAINT chk_investigation_review_actor CHECK (CHAR_LENGTH(TRIM(reviewed_by)) > 0)
) ENGINE = InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
