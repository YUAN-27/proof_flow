package com.proofflow.business.evidence;

import com.proofflow.business.db.DatabaseOperations;
import com.proofflow.business.db.DatabaseService;
import com.proofflow.business.db.DbParams;
import com.proofflow.business.db.DbRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "proofflow.cases.repository", havingValue = "mysql")
public final class MySqlEvidenceVersionStore implements EvidenceVersionStore {
    private static final String SELECT_VERSION = """
        SELECT e.evidence_id, e.version, e.evidence_version_id, e.evidence_set_version,
               e.extracted_text, e.extracted_at, a.filename
        FROM evidence_text_versions e
        JOIN case_evidence a USING (tenant_id, case_id, evidence_id)
        WHERE e.tenant_id = :tenant AND e.case_id = :caseId
        """;

    private final DatabaseService database;

    public MySqlEvidenceVersionStore(DatabaseService database) {
        this.database = database;
    }

    @Override
    public long currentSetVersion(String tenantId, UUID caseId) {
        return currentSetVersion(database, caseKey(tenantId, caseId));
    }

    @Override
    public Version publish(String tenantId, UUID caseId, UUID evidenceId, UUID revisionId, String text, Instant now) {
        if (text.isBlank()) {
            throw new IllegalArgumentException("Extracted evidence text must be readable");
        }
        DbParams key = caseKey(tenantId, caseId);
        return database.inTransaction(transaction -> {
            transaction.queryOne("""
                SELECT case_id FROM case_records WHERE tenant_id = :tenant AND case_id = :caseId FOR UPDATE
                """, key, row -> row.uuidBytes("case_id"))
                .orElseThrow(() -> new IllegalArgumentException("Case does not exist in the tenant"));
            var existing = findRevision(transaction, key, revisionId);
            if (existing.isPresent()) {
                Version prior = existing.orElseThrow();
                if (!prior.reference().evidenceId().equals(evidenceId)) {
                    throw new IllegalArgumentException("Evidence revision already belongs to another attachment");
                }
                return prior;
            }

            long version = transaction.queryOne("""
                SELECT COALESCE(MAX(version), 0) AS latest
                FROM evidence_text_versions
                WHERE tenant_id = :tenant AND case_id = :caseId AND evidence_id = :evidenceId
                """, key.uuidBytes("evidenceId", evidenceId), row -> row.longValue("latest")).orElseThrow() + 1;
            long setVersion = currentSetVersion(transaction, key) + 1;
            transaction.insert("evidence_text_versions", DbParams.of("tenant_id", tenantId)
                .uuidBytes("case_id", caseId)
                .uuidBytes("evidence_id", evidenceId)
                .add("version", version)
                .uuidBytes("evidence_version_id", revisionId)
                .add("evidence_set_version", setVersion)
                .add("extracted_text", text)
                .utcMicros("extracted_at", now));
            return findRevision(transaction, key, revisionId).orElseThrow();
        });
    }

    @Override
    public Optional<Version> findRevision(String tenantId, UUID caseId, UUID revisionId) {
        return findRevision(database, caseKey(tenantId, caseId), revisionId);
    }

    @Override
    public Optional<Version> find(String tenantId, UUID caseId, UUID evidenceId, long version) {
        return database.queryOne(SELECT_VERSION + "AND e.evidence_id = :evidenceId AND e.version = :version",
            caseKey(tenantId, caseId).uuidBytes("evidenceId", evidenceId).add("version", version),
            MySqlEvidenceVersionStore::mapVersion);
    }

    @Override
    public Optional<Version> findLatest(String tenantId, UUID caseId, UUID evidenceId) {
        return database.queryOne(SELECT_VERSION
                + "AND e.evidence_id = :evidenceId ORDER BY e.version DESC LIMIT 1",
            caseKey(tenantId, caseId).uuidBytes("evidenceId", evidenceId),
            MySqlEvidenceVersionStore::mapVersion);
    }

    @Override
    public List<Reference> listAt(String tenantId, UUID caseId, long evidenceSetVersion) {
        return database.queryList("""
            SELECT e.evidence_id, e.version, e.evidence_version_id, e.evidence_set_version, a.filename
            FROM evidence_text_versions e
            JOIN case_evidence a USING (tenant_id, case_id, evidence_id)
            WHERE e.tenant_id = :tenant AND e.case_id = :caseId
              AND e.evidence_set_version <= :snapshot
              AND NOT EXISTS (
                SELECT 1 FROM evidence_text_versions next_revision
                WHERE next_revision.tenant_id = e.tenant_id AND next_revision.case_id = e.case_id
                  AND next_revision.evidence_id = e.evidence_id
                  AND next_revision.evidence_set_version > e.evidence_set_version
                  AND next_revision.evidence_set_version <= :snapshot
              )
            ORDER BY e.evidence_set_version
            """, caseKey(tenantId, caseId).add("snapshot", evidenceSetVersion), MySqlEvidenceVersionStore::mapReference);
    }

    private static long currentSetVersion(DatabaseOperations operations, DbParams key) {
        return operations.queryOne("""
            SELECT COALESCE(MAX(evidence_set_version), 0) AS latest
            FROM evidence_text_versions WHERE tenant_id = :tenant AND case_id = :caseId
            """, key, row -> row.longValue("latest")).orElseThrow();
    }

    private static Optional<Version> findRevision(DatabaseOperations operations, DbParams key, UUID revisionId) {
        return operations.queryOne(SELECT_VERSION + "AND evidence_version_id = :revisionId",
            key.uuidBytes("revisionId", revisionId), MySqlEvidenceVersionStore::mapVersion);
    }

    private static DbParams caseKey(String tenantId, UUID caseId) {
        return DbParams.of("tenant", tenantId).uuidBytes("caseId", caseId);
    }

    private static Reference mapReference(DbRow row) {
        return new Reference(row.uuidBytes("evidence_id"), row.longValue("version"),
            row.uuidBytes("evidence_version_id"), row.longValue("evidence_set_version"), row.string("filename"));
    }

    private static Version mapVersion(DbRow row) {
        return new Version(mapReference(row), row.string("extracted_text"), row.utcInstant("extracted_at"));
    }
}
