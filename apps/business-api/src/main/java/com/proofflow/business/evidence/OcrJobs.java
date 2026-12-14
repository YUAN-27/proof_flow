package com.proofflow.business.evidence;

import com.proofflow.business.db.DatabaseAccessException;
import com.proofflow.business.db.DatabaseOperations;
import com.proofflow.business.db.DatabaseService;
import com.proofflow.business.db.DbParams;
import com.proofflow.business.investigation.InvestigationStore;
import com.proofflow.business.job.JobStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@ConditionalOnProperty(name = "proofflow.evidence.persistence", havingValue = "true")
public final class OcrJobs {
    private static final JobStore.Kind KIND = JobStore.Kind.EXTRACT_EVIDENCE;
    private final DatabaseService db;
    private final JobStore jobs;
    private final EvidenceVersionStore versions;
    private final InvestigationStore runs;

    OcrJobs(DatabaseService db, JobStore jobs, EvidenceVersionStore versions, InvestigationStore runs) {
        this.db = db;
        this.jobs = jobs;
        this.versions = versions;
        this.runs = runs;
    }

    record Lease(UUID jobId, long jobVersion, UUID evidenceVersionId) {}
    record Status(UUID evidenceId, JobStore.State state) {}

    Optional<Lease> claim(String tenant) {
        return jobs.claim(tenant, KIND, Instant.now(), Duration.ofMinutes(2))
            .map(job -> new Lease(job.id(), job.version(), job.id()));
    }

    Optional<JobStore.Submission> active(String tenant, UUID jobId, long version) {
        return jobs.find(tenant, jobId)
            .filter(job -> job.state() == JobStore.State.RUNNING && job.version() == version
                && job.submission().kind() == KIND && job.leaseUntil().isAfter(Instant.now()))
            .map(JobStore.Job::submission);
    }

    List<Status> statuses(String tenant, UUID caseId) {
        return db.queryList("""
            SELECT subject_id, state FROM background_jobs
            WHERE tenant_id = :tenant AND case_id = :case AND kind = 'EXTRACT_EVIDENCE'
            ORDER BY created_at, job_id
            """, key(tenant, caseId), row ->
                new Status(row.uuidBytes("subject_id"), JobStore.State.valueOf(row.string("state"))));
    }

    public static boolean pending(DatabaseOperations db, String tenant, UUID caseId) {
        return db.queryOne("""
            SELECT job_id FROM background_jobs
            WHERE tenant_id = :tenant AND case_id = :case AND kind = 'EXTRACT_EVIDENCE'
              AND state IN ('QUEUED', 'RUNNING') LIMIT 1
            """, key(tenant, caseId), row -> row.uuidBytes("job_id")).isPresent();
    }

    boolean complete(String tenant, UUID jobId, long version, String text) {
        var bound = active(tenant, jobId, version);
        if (bound.isEmpty()) return false;
        UUID caseId = bound.get().caseId();
        var key = key(tenant, caseId);
        return db.inTransaction(tx -> {
            // Serialize concurrent completions before the first consistent read of the snapshot.
            tx.queryOne("""
                SELECT case_id FROM case_records WHERE tenant_id = :tenant AND case_id = :case FOR UPDATE
                """, key, row -> row.uuidBytes("case_id")).orElseThrow();
            var now = Instant.now();
            var outcome = text == null ? JobStore.State.FAILED : JobStore.State.SUCCEEDED;
            if (!jobs.complete(tenant, jobId, version, outcome, now)) return false;
            if (text != null) {
                versions.publish(tenant, caseId, bound.get().subjectId(), jobId, text, now);
            }
            if (pending(tx, tenant, caseId)) return true;

            long snapshot = versions.currentSetVersion(tenant, caseId);
            if (snapshot > 0 && tx.queryOne("""
                SELECT run_id FROM investigation_runs
                WHERE tenant_id = :tenant AND case_id = :case AND evidence_set_version = :snapshot LIMIT 1
                """, key.add("snapshot", snapshot), row -> row.uuidBytes("run_id")).isEmpty()) {
                runs.start(tenant, caseId, jobId, now).orElseThrow(
                    () -> new DatabaseAccessException("Could not queue investigation", null));
            }
            return true;
        });
    }

    private static DbParams key(String tenant, UUID caseId) {
        return DbParams.of("tenant", tenant).uuidBytes("case", caseId);
    }
}
