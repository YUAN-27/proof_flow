package com.proofflow.business.evidence;

import com.proofflow.business.cases.CaseService.AuditEntry;
import com.proofflow.business.cases.CaseService.CaseSnapshot;
import com.proofflow.business.cases.CaseService.Operation;
import com.proofflow.business.cases.CaseService.Status;
import com.proofflow.business.cases.MySqlCaseRepository;
import com.proofflow.business.db.CloseableDatabaseService;
import com.proofflow.business.db.DatabaseAccessException;
import com.proofflow.business.db.DatabaseService;
import com.proofflow.business.db.DbParams;
import com.proofflow.business.db.TestDatabaseServices;
import com.proofflow.business.evidence.MySqlEvidenceMetadataRepository.Entry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

class MySqlEvidenceMetadataRepositoryUnitTest {
    private static final Instant NOW = Instant.parse("2026-11-26T00:00:00.123456789Z");
    private static final UUID FIRST = new UUID(0, 1);
    private static final UUID SECOND = new UUID(0, 2);

    private CloseableDatabaseService db;
    private MySqlCaseRepository cases;
    private MySqlEvidenceMetadataRepository evidence;

    @BeforeEach
    void setUp() {
        db = TestDatabaseServices.inMemoryMySqlMode();
        db.update("""
            CREATE TABLE case_records (
                tenant_id VARCHAR(191) NOT NULL,
                case_id BINARY(16) NOT NULL,
                title TEXT NOT NULL,
                status VARCHAR(16) NOT NULL,
                version BIGINT NOT NULL,
                description VARCHAR(2000) NULL,
                PRIMARY KEY (tenant_id, case_id)
            )
            """, DbParams.empty());
        db.update("""
            CREATE TABLE case_audit_entries (
                tenant_id VARCHAR(191) NOT NULL,
                case_id BINARY(16) NOT NULL,
                version BIGINT NOT NULL,
                actor_id VARCHAR(191) NOT NULL,
                operation VARCHAR(16) NOT NULL,
                occurred_at DATETIME(6) NOT NULL,
                previous_status VARCHAR(16),
                status VARCHAR(16) NOT NULL,
                PRIMARY KEY (tenant_id, case_id, version)
            )
            """, DbParams.empty());
        db.update("""
            CREATE TABLE case_evidence (
                tenant_id VARCHAR(191) NOT NULL,
                case_id BINARY(16) NOT NULL,
                evidence_id BINARY(16) NOT NULL,
                filename VARCHAR(255) NOT NULL,
                content_type VARCHAR(32) NOT NULL,
                size_bytes INT NOT NULL,
                uploaded_at DATETIME(6) NOT NULL,
                uploaded_by VARCHAR(191) NOT NULL,
                description VARCHAR(500) NOT NULL DEFAULT '',
                object_key VARBINARY(255) NOT NULL,
                PRIMARY KEY (tenant_id, case_id, evidence_id),
                UNIQUE KEY uq_case_evidence_object_key (object_key)
            )
            """, DbParams.empty());
        cases = new MySqlCaseRepository(db);
        evidence = new MySqlEvidenceMetadataRepository(db);
    }

    @AfterEach
    void tearDown() {
        if (db != null) {
            db.close();
        }
    }

    @Test
    void insertsListsInStableUploadOrderAndIsolatesTenants() {
        UUID caseId = UUID.randomUUID();
        UUID otherCase = UUID.randomUUID();
        createCase("tenant-a", caseId);
        createCase("tenant-b", caseId);
        createCase("tenant-a", otherCase);

        var first = entry(FIRST, caseId, "evidence/" + UUID.randomUUID());
        var second = entry(SECOND, caseId, "evidence/" + UUID.randomUUID());
        evidence.insert("tenant-a", second);
        evidence.insert("tenant-a", first);
        evidence.insert("tenant-b", entry(SECOND, caseId, "evidence/" + UUID.randomUUID()));
        evidence.insert("tenant-a", entry(SECOND, otherCase, "evidence/" + UUID.randomUUID()));

        assertThat(evidence.list("tenant-a", caseId)).extracting(Entry::id).containsExactly(FIRST, SECOND);
        assertThat(evidence.list("tenant-b", caseId)).extracting(Entry::id).containsExactly(SECOND);
        assertThat(evidence.find("tenant-b", caseId, FIRST)).isEmpty();
        assertThat(evidence.find("tenant-a", otherCase, FIRST)).isEmpty();
        assertThat(evidence.find("tenant-a", caseId, FIRST)).contains(new Entry(
            first.id(), first.caseId(), first.filename(), first.contentType(),
            first.sizeBytes(), NOW.truncatedTo(ChronoUnit.MICROS), first.uploadedBy(),
            first.description(), first.objectKey()
        ));
    }

    @Test
    void rejectsOversizedObjectKeysAndWrapsSqlFailures() {
        UUID caseId = UUID.randomUUID();
        var oversized = entry(FIRST, caseId, "k".repeat(256));
        assertThatThrownBy(() -> evidence.insert("tenant-a", oversized))
            .isInstanceOf(IllegalArgumentException.class);

        DatabaseService failing = mock(DatabaseService.class);
        var sqlError = new SQLException("insert failed", "23000", 1452);
        doThrow(new DatabaseAccessException("boom", sqlError)).when(failing).insert(anyString(), any());

        var failingRepo = new MySqlEvidenceMetadataRepository(failing);
        assertThatThrownBy(() -> failingRepo.insert("tenant-a", entry(FIRST, caseId, "evidence/ok")))
            .isInstanceOf(EvidenceStorageException.class)
            .hasCause(sqlError);
    }

    private void createCase(String tenant, UUID id) {
        var snapshot = new CaseSnapshot(id, tenant, "Evidence fixture", Status.OPEN, 1);
        var audit = new AuditEntry(tenant, "creator", id, Operation.CREATED, NOW, 1, null, Status.OPEN);
        assertThat(cases.insert(snapshot, audit)).isTrue();
    }

    private static Entry entry(UUID id, UUID caseId, String key) {
        return new Entry(id, caseId, "凭证.pdf", "application/pdf", 12, NOW, "操作者", "鼠标底部铭牌实拍", key);
    }
}
