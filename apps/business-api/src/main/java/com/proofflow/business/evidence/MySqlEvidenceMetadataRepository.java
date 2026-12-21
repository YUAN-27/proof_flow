package com.proofflow.business.evidence;

import com.proofflow.business.db.DatabaseAccessException;
import com.proofflow.business.db.DatabaseService;
import com.proofflow.business.db.DbParams;
import com.proofflow.business.db.DbRow;
import com.proofflow.business.job.JobStore;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Stores metadata for objects that have already been written to object storage. */
final class MySqlEvidenceMetadataRepository {
    private static final String SELECT_FOR_CASE = """
        SELECT evidence_id, filename, content_type, size_bytes, uploaded_at, uploaded_by, description, object_key
        FROM case_evidence
        WHERE tenant_id = :tenantId AND case_id = :caseId
        """;

    private final DatabaseService db;
    private final JobStore jobs;

    MySqlEvidenceMetadataRepository(DatabaseService db) {
        this(db, null);
    }

    MySqlEvidenceMetadataRepository(DatabaseService db, JobStore jobs) {
        this.jobs = jobs;
        this.db = Objects.requireNonNull(db, "db");
    }

    void insert(String tenantId, Entry entry) {
        byte[] objectKey = entry.objectKey().getBytes(StandardCharsets.UTF_8);
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(entry.objectKey()) || objectKey.length > 255) {
            throw new IllegalArgumentException("Evidence object key must fit in 255 UTF-8 bytes");
        }
        try {
            var params = DbParams.of("tenant_id", tenantId)
                .uuidBytes("case_id", entry.caseId())
                .uuidBytes("evidence_id", entry.id())
                .add("filename", entry.filename())
                .add("content_type", entry.contentType())
                .add("size_bytes", entry.sizeBytes())
                .utcMicros("uploaded_at", entry.uploadedAt())
                .add("uploaded_by", entry.uploadedBy())
                .add("description", entry.description())
                .utf8Bytes("object_key", entry.objectKey());
            if (jobs == null) {
                db.insert("case_evidence", params);
                return;
            }
            db.inTransaction(tx -> {
                tx.insert("case_evidence", params);
                return jobs.enqueue(new JobStore.Submission(tenantId, entry.caseId(), JobStore.Kind.EXTRACT_EVIDENCE,
                    entry.id(), entry.id()), entry.uploadedAt());
            });
        } catch (DatabaseAccessException error) {
            throw new EvidenceStorageException("Could not insert case evidence metadata", causeOf(error));
        }
    }

    List<Entry> list(String tenantId, UUID caseId) {
        try {
            return db.queryList(
                SELECT_FOR_CASE + " ORDER BY uploaded_at, evidence_id",
                DbParams.of("tenantId", tenantId).uuidBytes("caseId", caseId),
                row -> readEntry(caseId, row)
            );
        } catch (DatabaseAccessException error) {
            throw new EvidenceStorageException("Could not list case evidence metadata", causeOf(error));
        }
    }

    Optional<Entry> find(String tenantId, UUID caseId, UUID evidenceId) {
        try {
            return db.queryOne(
                SELECT_FOR_CASE + " AND evidence_id = :evidenceId",
                DbParams.of("tenantId", tenantId).uuidBytes("caseId", caseId).uuidBytes("evidenceId", evidenceId),
                row -> readEntry(caseId, row)
            );
        } catch (DatabaseAccessException error) {
            throw new EvidenceStorageException("Could not read case evidence metadata", causeOf(error));
        }
    }

    /** Returns the subset of object keys that are currently referenced by case_evidence rows. */
    Set<String> findExistingObjectKeys(Collection<String> objectKeys) {
        if (objectKeys == null || objectKeys.isEmpty()) {
            return Set.of();
        }
        var placeholders = new StringBuilder();
        var params = DbParams.empty();
        int index = 0;
        for (String key : objectKeys) {
            if (index > 0) {
                placeholders.append(", ");
            }
            String name = "k" + index++;
            placeholders.append(':').append(name);
            params = params.utf8Bytes(name, key);
        }
        try {
            var rows = db.queryList(
                "SELECT object_key FROM case_evidence WHERE object_key IN (" + placeholders + ")",
                params,
                row -> row.utf8String("object_key")
            );
            return new HashSet<>(rows);
        } catch (DatabaseAccessException error) {
            throw new EvidenceStorageException("Could not verify existing evidence object keys", causeOf(error));
        }
    }

    private static Throwable causeOf(DatabaseAccessException error) {
        return error.getCause() != null ? error.getCause() : error;
    }

    private static Entry readEntry(UUID caseId, DbRow row) {
        return new Entry(
            row.uuidBytes("evidence_id"),
            caseId,
            row.string("filename"),
            row.string("content_type"),
            row.longValue("size_bytes"),
            row.utcInstant("uploaded_at"),
            row.string("uploaded_by"),
            row.string("description"),
            row.utf8String("object_key")
        );
    }

    record Entry(UUID id, UUID caseId, String filename, String contentType, long sizeBytes, Instant uploadedAt,
                 String uploadedBy, String description, String objectKey) {
        Entry {
            description = description == null ? "" : description;
        }

        Entry(UUID id, UUID caseId, String filename, String contentType, long sizeBytes, Instant uploadedAt,
              String uploadedBy, String objectKey) {
            this(id, caseId, filename, contentType, sizeBytes, uploadedAt, uploadedBy, "", objectKey);
        }
    }
}
