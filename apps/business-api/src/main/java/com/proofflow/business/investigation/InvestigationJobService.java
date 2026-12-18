package com.proofflow.business.investigation;

import com.proofflow.business.db.DatabaseAccessException;
import com.proofflow.business.db.DatabaseService;
import com.proofflow.business.job.JobStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/** Couples the worker lease to the investigation state within a single database transaction. */
@Service
@ConditionalOnProperty(name = "proofflow.cases.repository", havingValue = "mysql")
public final class InvestigationJobService {
    public record Lease(UUID jobId, long jobVersion, Instant leaseUntil, UUID caseId, UUID runId,
                        long evidenceSetVersion) {}

    private final DatabaseService database;
    private final JobStore jobs;
    private final InvestigationStore runs;

    public InvestigationJobService(DatabaseService database, JobStore jobs, InvestigationStore runs) {
        this.database = database;
        this.jobs = jobs;
        this.runs = runs;
    }

    public Optional<Lease> claim(String tenantId, Instant now, Duration lease) {
        return database.inTransaction(transaction ->
            jobs.claim(tenantId, JobStore.Kind.INVESTIGATION, now, lease).map(job -> {
                UUID caseId = job.submission().caseId();
                UUID runId = job.submission().subjectId();
                var run = runs.find(tenantId, caseId, runId).orElseThrow(
                    () -> new DatabaseAccessException("Investigation job has no run", null));

                // Reclaiming an expired job keeps the original run and evidence snapshot.
                if (run.status() == InvestigationStore.Status.RUNNING) {
                    runs.clearProgress(tenantId, caseId, runId);
                } else if (run.status() != InvestigationStore.Status.QUEUED || !runs.markRunning(tenantId, caseId, runId)) {
                    throw new DatabaseAccessException("Investigation job cannot start its run", null);
                }
                return new Lease(job.id(), job.version(), job.leaseUntil(), caseId, runId, run.evidenceSetVersion());
            }));
    }

    public Optional<Lease> active(String tenantId, UUID jobId, long version, UUID runId, Instant now) {
        return jobs.find(tenantId, jobId)
            .filter(job -> job.state() == JobStore.State.RUNNING && job.version() == version
                && job.leaseUntil().isAfter(now) && job.submission().kind() == JobStore.Kind.INVESTIGATION
                && job.submission().subjectId().equals(runId))
            .flatMap(job -> runs.find(tenantId, job.submission().caseId(), runId)
                .filter(run -> run.status() == InvestigationStore.Status.RUNNING)
                .map(run -> new Lease(jobId, version, job.leaseUntil(), run.caseId(), runId, run.evidenceSetVersion())));
    }

    public boolean renew(String tenantId, UUID jobId, long version, UUID runId, Instant now, Duration lease) {
        return active(tenantId, jobId, version, runId, now).isPresent()
            && jobs.renew(tenantId, jobId, version, now, lease);
    }

    public boolean progress(String tenantId, UUID jobId, long version, UUID runId,
                            InvestigationStore.Trace trace, Instant now) {
        return runs.saveProgress(tenantId, jobId, version, runId, trace, now);
    }

    public boolean publish(String tenantId, UUID jobId, long jobVersion, InvestigationStore.Report report,
                           Instant now) {
        return complete(tenantId, jobId, jobVersion, report.runId(), JobStore.State.SUCCEEDED, now,
            caseId -> runs.publish(tenantId, caseId, report));
    }

    public boolean fail(String tenantId, UUID jobId, long jobVersion, UUID runId,
                        InvestigationStore.ErrorCode error, Instant now) {
        Objects.requireNonNull(error, "error");
        return complete(tenantId, jobId, jobVersion, runId, JobStore.State.FAILED, now,
            caseId -> runs.fail(tenantId, caseId, runId, error));
    }

    private boolean complete(String tenantId, UUID jobId, long jobVersion, UUID runId,
                             JobStore.State outcome, Instant now, Predicate<UUID> finishRun) {
        return database.inTransaction(transaction -> {
            var submission = jobs.find(tenantId, jobId).map(JobStore.Job::submission)
                .filter(item -> item.kind() == JobStore.Kind.INVESTIGATION && item.subjectId().equals(runId));
            // The conditional update checks the current version and expiry while taking the job lock.
            if (submission.isEmpty() || !jobs.complete(tenantId, jobId, jobVersion, outcome, now)) {
                return false;
            }
            if (!finishRun.test(submission.orElseThrow().caseId())) {
                transaction.markRollbackOnly();
                return false;
            }
            return true;
        });
    }
}
