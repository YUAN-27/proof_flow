package com.proofflow.business.evidence;

import com.proofflow.business.db.CloseableDatabaseService;
import com.proofflow.business.db.DbParams;
import com.proofflow.business.db.TestDatabaseServices;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class EvidenceVersionStoreTest {
    private static final Instant NOW = Instant.parse("2026-12-10T00:00:00Z");
    private static final byte[] CONTENT = {1, 2, 3};
    private final String tenant = "evidence-text-" + UUID.randomUUID();
    private final UUID caseId = UUID.randomUUID();
    private final UUID evidenceId = UUID.randomUUID();
    private CloseableDatabaseService database;
    private EvidenceVersionStore versions;

    @BeforeEach
    void setUp() throws Exception {
        database = TestDatabaseServices.repositoryTestDatabase();
        database.insert("case_records", DbParams.of("tenant_id", tenant).uuidBytes("case_id", caseId)
            .add("title", "Evidence version fixture").add("status", "OPEN").add("version", 1L));
        insertAttachment(evidenceId);
        versions = new MySqlEvidenceVersionStore(database);
    }

    @AfterEach
    void closeDatabase() {
        if (database != null) {
            database.close();
        }
    }

    @Test
    void publishesImmutableRevisionsAndReadsThePinnedSnapshot() {
        UUID another = UUID.randomUUID();
        insertAttachment(another);
        assertThat(versions.currentSetVersion(tenant, caseId)).isZero();
        assertThat(versions.listAt(tenant, caseId, 0)).isEmpty();

        var original = versions.publish(tenant, caseId, evidenceId, UUID.randomUUID(), "SN123", NOW);
        var separate = versions.publish(tenant, caseId, another, UUID.randomUUID(), "Signed receipt", NOW);
        var correction = versions.publish(tenant, caseId, evidenceId, UUID.randomUUID(), "SN987", NOW);
        assertThat(correction.reference().version()).isEqualTo(2);
        assertThat(correction.reference().evidenceSetVersion()).isEqualTo(3);
        assertThat(versions.currentSetVersion(tenant, caseId)).isEqualTo(3);
        assertThat(versions.listAt(tenant, caseId, 2)).containsExactly(original.reference(), separate.reference());
        assertThat(versions.listAt(tenant, caseId, 3)).containsExactly(separate.reference(), correction.reference());
        assertThat(versions.find(tenant, caseId, evidenceId, 1)).contains(original);
        assertThat(versions.find("another-tenant", caseId, evidenceId, 1)).isEmpty();
    }

    @Test
    void storesReadableTextOnceAndLeavesUnsupportedAttachmentsWithoutARevision() {
        var attachments = new InMemoryEvidenceRepository();
        var metadata = new EvidenceRepository.Metadata(evidenceId, caseId, "receipt.pdf", "application/pdf",
            CONTENT.length, NOW, "fixture-actor");
        attachments.insert(tenant, metadata, CONTENT);
        UUID request = UUID.randomUUID();
        var unsupported = new EvidenceExtractionService(attachments, versions, (type, bytes) -> Optional.empty());
        assertThat(unsupported.extract(tenant, caseId, evidenceId, request, NOW)).isEmpty();
        assertThat(versions.currentSetVersion(tenant, caseId)).isZero();

        var attempts = new AtomicInteger();
        var service = new EvidenceExtractionService(attachments, versions, (type, bytes) -> {
            assertThat(type).isEqualTo("application/pdf");
            assertThat(bytes).containsExactly(CONTENT);
            attempts.incrementAndGet();
            return Optional.of("Readable serial SN123");
        });
        var first = service.extract(tenant, caseId, evidenceId, request, NOW).orElseThrow();
        assertThat(service.extract(tenant, caseId, evidenceId, request, NOW.plusSeconds(1))).contains(first);
        assertThat(first.text()).isEqualTo("Readable serial SN123");
        assertThat(attempts.get()).isOne();
    }

    private void insertAttachment(UUID id) {
        database.insert("case_evidence", DbParams.of("tenant_id", tenant).uuidBytes("case_id", caseId)
            .uuidBytes("evidence_id", id).add("filename", "receipt.pdf").add("content_type", "application/pdf")
            .add("size_bytes", CONTENT.length).utcMicros("uploaded_at", NOW).add("uploaded_by", "fixture-actor")
            .utf8Bytes("object_key", "case-evidence/" + id));
    }
}
