package com.proofflow.business.review;

import com.proofflow.business.db.DatabaseOperations;
import com.proofflow.business.db.DatabaseService;
import com.proofflow.business.db.DbParams;
import com.proofflow.business.db.DbRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "proofflow.cases.repository", havingValue = "mysql")
public final class MySqlReviewStore implements ReviewStore {
    private static final long INITIAL_VERSION = 1L;

    private final DatabaseService database;

    public MySqlReviewStore(DatabaseService database) {
        this.database = database;
    }

    @Override
    public Optional<Review> find(String tenantId, UUID caseId, UUID runId) {
        DbParams key = runKey(tenantId, caseId, runId);
        return currentReportVersion(database, key).map(version -> review(database, key, runId, version));
    }

    @Override
    public Review decide(String tenantId, UUID caseId, UUID runId, String actorId, Submission submission,
                         Instant now) {
        if (actorId.isBlank()) {
            throw new IllegalArgumentException("A review requires an authenticated actor");
        }
        DbParams key = runKey(tenantId, caseId, runId);
        return database.inTransaction(transaction -> {
            transaction.queryOne("""
                SELECT run_id FROM investigation_runs
                WHERE tenant_id = :tenant AND case_id = :caseId AND run_id = :runId FOR UPDATE
                """, key, row -> row.uuidBytes("run_id"))
                .orElseThrow(() -> new Rejected(Rejection.RUN_NOT_FOUND));

            long reportVersion = currentReportVersion(transaction, key)
                .orElseThrow(() -> new Rejected(Rejection.REPORT_NOT_READY));
            if (submission.reportVersion() != reportVersion) {
                throw new Rejected(Rejection.VERSION_CONFLICT);
            }
            Review review = review(transaction, key, runId, reportVersion);
            if (review.version() != submission.expectedVersion()) {
                throw new Rejected(Rejection.VERSION_CONFLICT);
            }
            if (review.status() != Status.PENDING) {
                throw new Rejected(Rejection.REVIEW_ALREADY_DECIDED);
            }

            transaction.insert("investigation_reviews", DbParams.of("tenant_id", tenantId)
                .uuidBytes("case_id", caseId).uuidBytes("run_id", runId)
                .add("report_version", reportVersion).add("version", INITIAL_VERSION + 1)
                .add("status", submission.decision().name()).add("reviewed_by", actorId)
                .utcMicros("reviewed_at", now).add("note", submission.note()));
            return review(transaction, key, runId, reportVersion);
        });
    }

    private static Optional<Long> currentReportVersion(DatabaseOperations operations, DbParams key) {
        return operations.queryOne("""
            SELECT version FROM investigation_reports
            WHERE tenant_id = :tenant AND case_id = :caseId AND run_id = :runId
            ORDER BY version DESC LIMIT 1
            """, key, row -> row.longValue("version"));
    }

    private static Review review(DatabaseOperations operations, DbParams key, UUID runId, long reportVersion) {
        return operations.queryOne("""
            SELECT run_id, report_version, version, status, reviewed_by, reviewed_at, note
            FROM investigation_reviews
            WHERE tenant_id = :tenant AND case_id = :caseId AND run_id = :runId AND report_version = :reportVersion
            """, key.add("reportVersion", reportVersion), MySqlReviewStore::mapReview)
            .orElseGet(() -> new Review(runId, reportVersion, INITIAL_VERSION, Status.PENDING, null, null, null));
    }

    private static DbParams runKey(String tenantId, UUID caseId, UUID runId) {
        return DbParams.of("tenant", tenantId).uuidBytes("caseId", caseId).uuidBytes("runId", runId);
    }

    private static Review mapReview(DbRow row) {
        return new Review(row.uuidBytes("run_id"), row.longValue("report_version"), row.longValue("version"),
            Status.valueOf(row.string("status")), row.string("reviewed_by"), row.utcInstant("reviewed_at"),
            row.nullableString("note"));
    }
}
