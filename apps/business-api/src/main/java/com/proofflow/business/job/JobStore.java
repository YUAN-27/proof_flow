package com.proofflow.business.job;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface JobStore {
    enum Kind {
        INVESTIGATION, EXTRACT_EVIDENCE
    }

    enum State {
        QUEUED, RUNNING, SUCCEEDED, FAILED
    }

    record Submission(String tenantId, UUID caseId, Kind kind, UUID subjectId, UUID idempotencyKey) {}

    record Job(UUID id, Submission submission, State state, long version, Instant createdAt,
               Instant leaseUntil) {}

    /** Returns the original job when a submission key is retried within the same case and kind. */
    Job enqueue(Submission submission, Instant now);

    Optional<Job> find(String tenantId, UUID id);

    /** Claims queued work or reclaims an expired lease. Every claim advances the job version. */
    Optional<Job> claim(String tenantId, Kind kind, Instant now, Duration lease);

    /** Extend a live claim without changing its fencing version or shortening an existing deadline. */
    boolean renew(String tenantId, UUID id, long expectedVersion, Instant now, Duration lease);

    /** Completes the current unexpired lease and returns false if the claim has become stale. */
    boolean complete(String tenantId, UUID id, long expectedVersion, State outcome, Instant now);
}
