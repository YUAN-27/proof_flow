package com.proofflow.business.investigation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.proofflow.business.db.CloseableDatabaseService;
import com.proofflow.business.db.DatabaseAccessException;
import com.proofflow.business.db.DbParams;
import com.proofflow.business.db.TestDatabaseServices;
import com.proofflow.business.evidence.EvidenceVersionStore;
import com.proofflow.business.evidence.MySqlEvidenceVersionStore;
import com.proofflow.business.investigation.InvestigationStore.Citation;
import com.proofflow.business.investigation.InvestigationStore.Claim;
import com.proofflow.business.investigation.InvestigationStore.Report;
import com.proofflow.business.investigation.InvestigationStore.Status;
import com.proofflow.business.job.JobStore;
import com.proofflow.business.job.MySqlJobStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class InvestigationStoreTest {
    private static final Instant NOW = Instant.parse("2026-12-10T00:00:00Z");
    private final String tenant = "investigation-" + UUID.randomUUID();
    private final UUID caseId = UUID.randomUUID();
    private final UUID evidenceId = UUID.randomUUID();
    private CloseableDatabaseService database;
    private JobStore jobs;
    private EvidenceVersionStore evidence;
    private InvestigationStore runs;

    @BeforeEach
    void setUp() throws Exception {
        database = TestDatabaseServices.repositoryTestDatabase();
        database.insert("case_records", DbParams.of("tenant_id", tenant).uuidBytes("case_id", caseId)
            .add("title", "Investigation fixture").add("status", "OPEN").add("version", 1L));
        database.insert("case_evidence", DbParams.of("tenant_id", tenant).uuidBytes("case_id", caseId)
            .uuidBytes("evidence_id", evidenceId).add("filename", "receipt.pdf").add("content_type", "application/pdf")
            .add("size_bytes", 3).utcMicros("uploaded_at", NOW).add("uploaded_by", "fixture-actor")
            .utf8Bytes("object_key", "case-evidence/" + evidenceId));
        jobs = new MySqlJobStore(database);
        evidence = new MySqlEvidenceVersionStore(database);
        runs = new MySqlInvestigationStore(database, jobs, evidence, new ObjectMapper());
    }

    @AfterEach
    void closeDatabase() {
        if (database != null) {
            database.close();
        }
    }

    @Test
    void retriesKeepThePinnedSnapshotAndEnqueueOnlyOneJob() {
        UUID key = UUID.randomUUID();
        var started = runs.start(tenant, caseId, key, NOW).orElseThrow();
        evidence.publish(tenant, caseId, evidenceId, UUID.randomUUID(), "SN123", NOW);
        assertThat(started.evidenceSetVersion()).isZero();
        assertThat(runs.start(tenant, caseId, key, NOW.plusSeconds(1))).contains(started);
        var job = jobs.claim(tenant, JobStore.Kind.INVESTIGATION, NOW, Duration.ofMinutes(1)).orElseThrow();
        assertThat(job.submission().subjectId()).isEqualTo(started.id());
        assertThat(jobs.claim(tenant, JobStore.Kind.INVESTIGATION, NOW, Duration.ofMinutes(1))).isEmpty();

        var newer = runs.start(tenant, caseId, UUID.randomUUID(), NOW.plusSeconds(2)).orElseThrow();
        assertThat(newer.evidenceSetVersion()).isEqualTo(1);
        assertThat(runs.list(tenant, caseId, 1, 0).items()).containsExactly(newer);
        assertThat(runs.list(tenant, caseId, 1, 0).hasMore()).isTrue();
        assertThat(runs.find("other-tenant", caseId, started.id())).isEmpty();
    }

    @Test
    void commitsReportWithTerminalStateAndRejectsCitationsOutsideTheSnapshot() {
        evidence.publish(tenant, caseId, evidenceId, UUID.randomUUID(), "SN123", NOW);
        var run = runs.start(tenant, caseId, UUID.randomUUID(), NOW).orElseThrow();
        assertThat(runs.markRunning(tenant, caseId, run.id())).isTrue();
        evidence.publish(tenant, caseId, evidenceId, UUID.randomUUID(), "SN987", NOW.plusSeconds(1));
        assertThatThrownBy(() -> runs.publish(tenant, caseId, report(run.id(), 2)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(runs.find(tenant, caseId, run.id()).orElseThrow().status()).isEqualTo(Status.RUNNING);
        assertThat(runs.report(tenant, caseId, run.id())).isEmpty();

        Report report = report(run.id(), 1);
        assertThat(runs.publish(tenant, caseId, report)).isTrue();
        assertThat(runs.publish(tenant, caseId, report)).isFalse();
        assertThat(runs.report(tenant, caseId, run.id())).contains(report);
        assertThat(runs.find(tenant, caseId, run.id()).orElseThrow().status()).isEqualTo(Status.SUCCEEDED);
    }

    @Test
    void rollsBackTheQueuedJobWhenWritingTheRunFails() {
        var invalidEvidence = mock(EvidenceVersionStore.class);
        when(invalidEvidence.currentSetVersion(tenant, caseId)).thenReturn(-1L);
        var invalidStore = new MySqlInvestigationStore(database, jobs, invalidEvidence, new ObjectMapper());

        assertThatThrownBy(() -> invalidStore.start(tenant, caseId, UUID.randomUUID(), NOW))
            .isInstanceOf(DatabaseAccessException.class);
        assertThat(jobs.claim(tenant, JobStore.Kind.INVESTIGATION, NOW, Duration.ofMinutes(1))).isEmpty();
        assertThat(runs.list(tenant, caseId, 25, 0).items()).isEmpty();
    }

    private Report report(UUID runId, long version) {
        return new Report(runId, 1, List.of(new Claim("Order lists SN123", List.of(new Citation(evidenceId, version)))),
            List.of(), List.of());
    }
}
