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
    void traceMustMatchThePinnedSnapshotAndCoverEveryCitation() {
        evidence.publish(tenant, caseId, evidenceId, UUID.randomUUID(), "SN123", NOW);
        var run = runs.start(tenant, caseId, UUID.randomUUID(), NOW).orElseThrow();
        runs.markRunning(tenant, caseId, run.id());
        var read = new Citation(evidenceId, 1);
        var claims = List.of(new Claim("订单", List.of(read)));
        var empty = new InvestigationStore.Trace("RULES", 1, 1, 1, List.of());
        assertThatThrownBy(() -> new Report(run.id(), 1, claims, List.of(), List.of(), empty))
            .isInstanceOf(IllegalArgumentException.class);
        for (var trace : List.of(
                new InvestigationStore.Trace("RULES", 1, 1, 1, List.of(new Citation(UUID.randomUUID(), 1))),
                new InvestigationStore.Trace("RULES", 1, 2, 1, List.of(read)),
                new InvestigationStore.Trace("RULES", 1, 1, 2, List.of(read)))) {
            var invalid = new Report(run.id(), 1, List.of(), List.of(), List.of(), trace);
            assertThatThrownBy(() -> runs.publish(tenant, caseId, invalid)).isInstanceOf(IllegalArgumentException.class);
        }
        var trace = new InvestigationStore.Trace("RULES", 1, 1, 1, List.of(read));
        var report = new Report(run.id(), 1, claims, List.of(), List.of(), trace);
        assertThat(runs.publish(tenant, caseId, report)).isTrue();
        assertThat(runs.report(tenant, caseId, run.id())).contains(report);
        assertThat(runs.report("other-tenant", caseId, run.id())).isEmpty();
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

    @Test
    void progressIsMonotonicWithinOneLeaseAndClearedOnReclaimAndCompletion() {
        evidence.publish(tenant, caseId, evidenceId, UUID.randomUUID(), "receipt", NOW);
        var run = runs.start(tenant, caseId, UUID.randomUUID(), NOW).orElseThrow();
        var service = new InvestigationJobService(database, jobs, runs);
        var duration = Duration.ofMinutes(1);
        var first = service.claim(tenant, NOW, duration).orElseThrow();
        var job = first.jobId();
        long version = first.jobVersion();
        var empty = new InvestigationStore.Trace("MODEL", 1, 1, 1, List.of());
        var read = new InvestigationStore.Trace("MODEL", 1, 1, 1, List.of(new Citation(evidenceId, 1)));
        var invalid = new InvestigationStore.Trace("MODEL", 1, 1, 1, List.of(new Citation(evidenceId, 2)));
        assertThat(service.progress("other", job, version, run.id(), empty, NOW)).isFalse();
        assertThat(service.progress(tenant, job, version, UUID.randomUUID(), empty, NOW)).isFalse();
        assertThatThrownBy(() -> service.progress(tenant, job, version, run.id(), invalid, NOW))
            .isInstanceOf(IllegalArgumentException.class);
        for (var progress : List.of(empty, read, read, empty)) {
            assertThat(service.progress(tenant, job, version, run.id(), progress, NOW)).isTrue();
        }
        assertThat(runs.list(tenant, caseId, 1, 0).items().getFirst().progress()).isEqualTo(read);
        var expiry = first.leaseUntil();
        assertThat(service.progress(tenant, job, version, run.id(), read, expiry)).isFalse();
        var next = service.claim(tenant, expiry, duration).orElseThrow();
        assertThat(runs.find(tenant, caseId, run.id()).orElseThrow().progress()).isNull();
        assertThat(service.progress(tenant, job, next.jobVersion(), run.id(), empty, expiry)).isTrue();
        assertThat(service.progress(tenant, job, version, run.id(), read, expiry)).isFalse();
        assertThat(runs.find(tenant, caseId, run.id()).orElseThrow().progress()).isEqualTo(empty);
        assertThat(service.publish(tenant, job, next.jobVersion(), report(run.id(), 1), expiry)).isTrue();
        assertThat(runs.find(tenant, caseId, run.id()).orElseThrow().progress()).isNull();
    }

    @Test
    void reclaimedInvestigationRejectsThePreviousWorkerAndPublishesOnlyOnce() {
        evidence.publish(tenant, caseId, evidenceId, UUID.randomUUID(), "SN123", NOW);
        var run = runs.start(tenant, caseId, UUID.randomUUID(), NOW).orElseThrow();
        var service = new InvestigationJobService(database, jobs, runs);
        Duration lease = Duration.ofMinutes(1);
        var first = service.claim(tenant, NOW, lease).orElseThrow();
        assertThat(first.runId()).isEqualTo(run.id());
        assertThat(runs.find(tenant, caseId, run.id()).orElseThrow().status()).isEqualTo(Status.RUNNING);
        assertThat(service.claim(tenant, NOW, lease)).isEmpty();

        evidence.publish(tenant, caseId, evidenceId, UUID.randomUUID(), "SN987", NOW.plusSeconds(1));
        Instant expiry = first.leaseUntil();
        var original = report(run.id(), 1);
        assertThat(service.publish(tenant, first.jobId(), first.jobVersion(), original, expiry)).isFalse();
        var next = service.claim(tenant, expiry, lease).orElseThrow();
        assertThat(next.jobId()).isEqualTo(first.jobId());
        assertThat(next.jobVersion()).isGreaterThan(first.jobVersion());
        assertThat(next.evidenceSetVersion()).isEqualTo(run.evidenceSetVersion());
        assertThat(service.fail(tenant, first.jobId(), first.jobVersion(), run.id(),
            InvestigationStore.ErrorCode.TOOL_ERROR, expiry)).isFalse();

        assertThatThrownBy(() -> service.publish(tenant, next.jobId(), next.jobVersion(), report(run.id(), 2), expiry))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(jobs.find(tenant, next.jobId()).orElseThrow().state()).isEqualTo(JobStore.State.RUNNING);
        assertThat(service.publish(tenant, next.jobId(), next.jobVersion(), original, expiry)).isTrue();
        assertThat(service.publish(tenant, next.jobId(), next.jobVersion(), original, expiry)).isFalse();
        assertThat(jobs.find(tenant, next.jobId()).orElseThrow().state()).isEqualTo(JobStore.State.SUCCEEDED);
        assertThat(runs.report(tenant, caseId, run.id())).contains(original);
        assertThat(runs.find(tenant, caseId, run.id()).orElseThrow().status()).isEqualTo(Status.SUCCEEDED);
    }

    @Test
    void onlyTheBoundInvestigationCanFailAndAnUnchangedRunRollsBackCompletion() {
        var service = new InvestigationJobService(database, jobs, runs);
        var run = runs.start(tenant, caseId, UUID.randomUUID(), NOW).orElseThrow();
        var lease = service.claim(tenant, NOW, Duration.ofMinutes(1)).orElseThrow();
        var error = InvestigationStore.ErrorCode.TOOL_ERROR;
        assertThat(service.fail("other-tenant", lease.jobId(), lease.jobVersion(), run.id(), error, NOW)).isFalse();
        assertThat(service.fail(tenant, lease.jobId(), lease.jobVersion(), UUID.randomUUID(), error, NOW)).isFalse();

        var rejected = new InvestigationJobService(database, jobs, mock(InvestigationStore.class));
        assertThat(rejected.fail(tenant, lease.jobId(), lease.jobVersion(), run.id(), error, NOW)).isFalse();
        assertThat(jobs.find(tenant, lease.jobId()).orElseThrow().state()).isEqualTo(JobStore.State.RUNNING);
        assertThat(service.fail(tenant, lease.jobId(), lease.jobVersion(), run.id(), error, NOW)).isTrue();
        assertThat(jobs.find(tenant, lease.jobId()).orElseThrow().state()).isEqualTo(JobStore.State.FAILED);
        var failed = runs.find(tenant, caseId, run.id()).orElseThrow();
        assertThat(failed.status()).isEqualTo(Status.FAILED);
        assertThat(failed.errorCode()).isEqualTo(error);
    }

    @Test
    void heartbeatExtendsOnlyTheBoundClaimAndNeverRevivesExpiredWork() {
        var service = new InvestigationJobService(database, jobs, runs);
        var run = runs.start(tenant, caseId, UUID.randomUUID(), NOW).orElseThrow();
        Duration ttl = Duration.ofMinutes(2);
        var first = service.claim(tenant, NOW, ttl).orElseThrow();
        UUID job = first.jobId();
        long version = first.jobVersion();
        Instant tick = NOW.plusSeconds(40);
        assertThat(service.renew("other", job, version, run.id(), tick, ttl)).isFalse();
        assertThat(service.renew(tenant, job, version, UUID.randomUUID(), tick, ttl)).isFalse();
        assertThat(service.renew(tenant, job, version + 1, run.id(), tick, ttl)).isFalse();
        assertThat(service.renew(tenant, job, version, run.id(), tick, ttl)).isTrue();
        assertThat(service.renew(tenant, job, version, run.id(), tick.minusSeconds(5), ttl)).isTrue();

        assertThat(service.claim(tenant, first.leaseUntil(), ttl)).isEmpty();
        var active = service.active(tenant, job, version, run.id(), first.leaseUntil()).orElseThrow();
        assertThat(active.leaseUntil()).isEqualTo(tick.plus(ttl));
        Instant expired = active.leaseUntil();
        assertThat(service.renew(tenant, job, version, run.id(), expired, ttl)).isFalse();
        var next = service.claim(tenant, expired, ttl).orElseThrow();
        assertThat(next.jobVersion()).isGreaterThan(version);
        assertThat(jobs.renew(tenant, job, version, expired.plusSeconds(1), ttl)).isFalse();
        assertThat(service.renew(tenant, job, next.jobVersion(), run.id(), expired.plusSeconds(1), ttl)).isTrue();
        assertThat(service.fail(tenant, job, next.jobVersion(), run.id(),
            InvestigationStore.ErrorCode.TOOL_ERROR, expired.plus(ttl))).isTrue();
        assertThat(jobs.renew(tenant, job, next.jobVersion(), expired.plus(ttl), ttl)).isFalse();
    }

    @Test
    void claimingAnOrphanJobRollsBackItsLease() {
        var orphan = jobs.enqueue(new JobStore.Submission(tenant, caseId, JobStore.Kind.INVESTIGATION,
            UUID.randomUUID(), UUID.randomUUID()), NOW);
        var service = new InvestigationJobService(database, jobs, runs);
        assertThatThrownBy(() -> service.claim(tenant, NOW, Duration.ofMinutes(1)))
            .isInstanceOf(DatabaseAccessException.class);
        assertThat(jobs.find(tenant, orphan.id())).contains(orphan);
    }

    private Report report(UUID runId, long version) {
        return new Report(runId, 1, List.of(new Claim("Order lists SN123", List.of(new Citation(evidenceId, version)))),
            List.of(), List.of());
    }
}
