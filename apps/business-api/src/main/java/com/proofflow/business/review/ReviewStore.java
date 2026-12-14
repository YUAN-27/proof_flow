package com.proofflow.business.review;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface ReviewStore {
    enum Decision {
        APPROVED, CHANGES_REQUESTED
    }

    enum Status {
        PENDING, APPROVED, CHANGES_REQUESTED
    }

    enum Rejection {
        RUN_NOT_FOUND, REPORT_NOT_READY, VERSION_CONFLICT, REVIEW_ALREADY_DECIDED
    }

    final class Rejected extends RuntimeException {
        private final Rejection reason;

        public Rejected(Rejection reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Rejection reason() {
            return reason;
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Review(UUID runId, long reportVersion, long version, Status status,
                  String reviewedBy, Instant reviewedAt, String note) {}

    record Submission(long reportVersion, long expectedVersion, Decision decision, String note) {
        public Submission {
            if (reportVersion < 1 || expectedVersion < 1 || decision == null) {
                throw new IllegalArgumentException("Review requires both positive versions and a decision");
            }
            if (note != null && (note.isBlank() || note.codePointCount(0, note.length()) > 2000)) {
                throw new IllegalArgumentException("Review note must contain between 1 and 2000 characters");
            }
        }
    }

    Optional<Review> find(String tenantId, UUID caseId, UUID runId);

    Review decide(String tenantId, UUID caseId, UUID runId, String actorId, Submission submission, Instant now);
}
