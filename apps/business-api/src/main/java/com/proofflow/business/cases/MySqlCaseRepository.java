package com.proofflow.business.cases;

import com.proofflow.business.cases.CaseService.AuditEntry;
import com.proofflow.business.cases.CaseService.CaseSnapshot;
import com.proofflow.business.cases.CaseService.Operation;
import com.proofflow.business.cases.CaseService.Status;
import com.proofflow.business.db.DatabaseAccessException;
import com.proofflow.business.db.DatabaseService;
import com.proofflow.business.db.DbParams;
import com.proofflow.business.db.DbRow;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** DatabaseService-backed adapter for the MySQL case schema. */
public final class MySqlCaseRepository implements CaseRepository {
    private static final int MAX_ID_CHARACTERS = 191;
    private static final int MAX_TITLE_BYTES = 65_535;

    private final DatabaseService db;

    public MySqlCaseRepository(DatabaseService db) {
        this.db = Objects.requireNonNull(db, "db");
    }

    @Override
    public boolean insert(CaseSnapshot snapshot, AuditEntry audit) {
        validateWrite(snapshot, audit);
        try {
            return db.inTransaction(tx -> {
                boolean inserted = tx.insertIgnoreDuplicate("case_records", DbParams.of("tenant_id", snapshot.tenantId())
                    .uuidBytes("case_id", snapshot.id())
                    .add("title", snapshot.title())
                    .add("status", snapshot.status().name())
                    .add("version", snapshot.version())
                    .add("description", snapshot.description()));
                if (!inserted) {
                    return false;
                }
                tx.insert("case_audit_entries", auditColumns(audit));
                return true;
            });
        } catch (DatabaseAccessException error) {
            throw new IllegalStateException("Could not write the case snapshot and audit", causeOf(error));
        }
    }

    @Override
    public Optional<CaseSnapshot> find(String tenantId, UUID caseId) {
        validateId(tenantId, "tenantId");
        try {
            return db.queryOne("""
                SELECT title, status, version, description, archived_at
                FROM case_records
                WHERE tenant_id = :tenantId AND case_id = :caseId
                """,
                DbParams.of("tenantId", tenantId).uuidBytes("caseId", caseId),
                row -> readSnapshot(caseId, tenantId, row));
        } catch (DatabaseAccessException error) {
            throw new IllegalStateException("Could not read the case snapshot", causeOf(error));
        }
    }

    @Override
    public List<CaseSnapshot> list(String tenantId, Status status, String query, int limit, int offset, boolean archived) {
        validateId(tenantId, "tenantId");
        try {
            String archivedFilter = archived ? "c.archived_at IS NOT NULL" : "c.archived_at IS NULL";
            return db.queryList("""
                SELECT c.case_id, c.title, c.status, c.version, c.description, c.archived_at
                FROM case_records c
                JOIN case_audit_entries a ON a.tenant_id = c.tenant_id AND a.case_id = c.case_id AND a.version = 1
                WHERE c.tenant_id = :tenantId
                  AND %s
                  AND (:status IS NULL OR c.status = :status)
                  AND (LOCATE(:query, LOWER(c.title)) > 0 OR LOCATE(:query, BIN_TO_UUID(c.case_id)) > 0)
                ORDER BY a.occurred_at DESC, c.case_id DESC
                LIMIT :limit OFFSET :offset
                """.formatted(archivedFilter),
                DbParams.of("tenantId", tenantId)
                    .add("status", status == null ? null : status.name())
                    .add("query", query)
                    .add("limit", limit)
                    .add("offset", offset),
                row -> readSnapshot(row.uuidBytes("case_id"), tenantId, row));
        } catch (DatabaseAccessException error) {
            throw new IllegalStateException("Could not list cases", causeOf(error));
        }
    }

    @Override
    public boolean setArchived(String tenantId, UUID caseId, long expectedVersion, Instant archivedAt) {
        validateId(tenantId, "tenantId");
        try {
            DbParams params = DbParams.of("tenantId", tenantId)
                .uuidBytes("caseId", caseId)
                .add("expectedVersion", expectedVersion);
            if (archivedAt == null) {
                return db.update("""
                    UPDATE case_records SET archived_at = NULL
                    WHERE tenant_id = :tenantId AND case_id = :caseId AND version = :expectedVersion
                    """, params) == 1;
            }
            return db.update("""
                UPDATE case_records SET archived_at = :archivedAt
                WHERE tenant_id = :tenantId AND case_id = :caseId AND version = :expectedVersion
                """, params.utcMicros("archivedAt", archivedAt)) == 1;
        } catch (DatabaseAccessException error) {
            throw new IllegalStateException("Could not update case archive state", causeOf(error));
        }
    }

    @Override
    public boolean updateIfVersionMatches(long expectedVersion, CaseSnapshot snapshot, AuditEntry audit) {
        validateWrite(snapshot, audit);
        try {
            return db.inTransaction(tx -> {
                int updated = tx.update("""
                    UPDATE case_records
                    SET title = :title, status = :status, version = :version, description = :description
                    WHERE tenant_id = :tenantId AND case_id = :caseId AND version = :expectedVersion
                    """,
                    DbParams.of("title", snapshot.title())
                        .add("status", snapshot.status().name())
                        .add("version", snapshot.version())
                        .add("description", snapshot.description())
                        .add("tenantId", snapshot.tenantId())
                        .uuidBytes("caseId", snapshot.id())
                        .add("expectedVersion", expectedVersion));
                if (updated != 1) {
                    return false;
                }
                tx.insert("case_audit_entries", auditColumns(audit));
                return true;
            });
        } catch (DatabaseAccessException error) {
            throw new IllegalStateException("Could not write the case snapshot and audit", causeOf(error));
        }
    }

    @Override
    public List<AuditEntry> auditTrail(String tenantId, UUID caseId) {
        validateId(tenantId, "tenantId");
        try {
            return db.queryList("""
                SELECT actor_id, operation, occurred_at, version, previous_status, status
                FROM case_audit_entries
                WHERE tenant_id = :tenantId AND case_id = :caseId
                ORDER BY version
                """,
                DbParams.of("tenantId", tenantId).uuidBytes("caseId", caseId),
                row -> {
                    String previous = row.nullableString("previous_status");
                    return new AuditEntry(
                        tenantId,
                        row.string("actor_id"),
                        caseId,
                        Operation.valueOf(row.string("operation")),
                        row.utcInstant("occurred_at"),
                        row.longValue("version"),
                        previous == null ? null : Status.valueOf(previous),
                        Status.valueOf(row.string("status"))
                    );
                });
        } catch (DatabaseAccessException error) {
            throw new IllegalStateException("Could not read the case audit trail", causeOf(error));
        }
    }

    private static CaseSnapshot readSnapshot(UUID caseId, String tenantId, DbRow row) {
        return new CaseSnapshot(
            caseId,
            tenantId,
            row.string("title"),
            Status.valueOf(row.string("status")),
            row.longValue("version"),
            row.nullableString("description"),
            row.nullableUtcInstant("archived_at")
        );
    }

    private static DbParams auditColumns(AuditEntry audit) {
        return DbParams.of("tenant_id", audit.tenantId())
            .uuidBytes("case_id", audit.caseId())
            .add("version", audit.version())
            .add("actor_id", audit.actorId())
            .add("operation", audit.operation().name())
            .utcMicros("occurred_at", audit.occurredAt())
            .add("previous_status", audit.previousStatus() == null ? null : audit.previousStatus().name())
            .add("status", audit.status().name());
    }

    private static Throwable causeOf(DatabaseAccessException error) {
        return error.getCause() != null ? error.getCause() : error;
    }

    private static void validateWrite(CaseSnapshot snapshot, AuditEntry audit) {
        Objects.requireNonNull(audit, "audit");
        validateId(snapshot.tenantId(), "tenantId");
        validateId(audit.actorId(), "actorId");
        if (!snapshot.tenantId().equals(audit.tenantId()) || !snapshot.id().equals(audit.caseId())
            || snapshot.version() != audit.version() || snapshot.status() != audit.status()) {
            throw new IllegalArgumentException("Audit must match the case tenant, ID, version, and status");
        }
        String title = snapshot.title();
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(title)
            || title.getBytes(StandardCharsets.UTF_8).length > MAX_TITLE_BYTES) {
            throw new IllegalArgumentException("title must fit in a MySQL UTF-8 TEXT column");
        }
    }

    private static void validateId(String value, String field) {
        Objects.requireNonNull(value, field);
        if (value.codePointCount(0, value.length()) > MAX_ID_CHARACTERS
            || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
            throw new IllegalArgumentException(field + " must fit in a MySQL UTF-8 VARCHAR(191) column");
        }
    }
}
