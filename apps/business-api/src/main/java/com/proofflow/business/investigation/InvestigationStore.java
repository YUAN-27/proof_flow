package com.proofflow.business.investigation;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public interface InvestigationStore {
    final class ExtractionPending extends RuntimeException {}

    enum Status {
        QUEUED, RUNNING, SUCCEEDED, FAILED
    }

    enum ErrorCode {
        TOOL_ERROR, VERIFICATION_FAILED, INTERNAL_ERROR
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Run(UUID id, UUID caseId, long evidenceSetVersion, Status status, Instant createdAt,
               ErrorCode errorCode, Trace progress) {}

    record Page(List<Run> items, boolean hasMore) {}

    record Citation(UUID evidenceId, long version) {
        public Citation {
            Objects.requireNonNull(evidenceId, "evidenceId");
            if (version < 1) {
                throw new IllegalArgumentException("Citation version must be positive");
            }
        }
    }

    record Claim(String text, List<Citation> citations) {
        public Claim {
            citations = List.copyOf(citations);
            if (text.isBlank() || citations.isEmpty() || new HashSet<>(citations).size() != citations.size()) {
                throw new IllegalArgumentException("A claim requires text and distinct evidence citations");
            }
        }
    }

    record Gap(String id, String description) {}

    record RequestEvidenceAction(String type, String gapId, String description) {
        public RequestEvidenceAction {
            if (!"request_evidence".equals(type) || description.isBlank()) {
                throw new IllegalArgumentException("Invalid request evidence action");
            }
        }
    }

    record Trace(String planner, long caseVersion, long evidenceSetVersion, int evidenceCount,
                 List<Citation> reads) {
        public Trace {
            reads = List.copyOf(reads);
            if (!("RULES".equals(planner) || "MODEL".equals(planner)) || caseVersion < 1
                || evidenceSetVersion < 0 || evidenceCount < reads.size() || reads.size() > 6
                || reads.stream().map(Citation::evidenceId).distinct().count() != reads.size()) {
                throw new IllegalArgumentException("Invalid investigation trace");
            }
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Report(UUID runId, long version, List<Claim> claims, List<Gap> gaps,
                  List<RequestEvidenceAction> actions, Trace trace) {
        public Report(UUID runId, long version, List<Claim> claims, List<Gap> gaps,
                      List<RequestEvidenceAction> actions) {
            this(runId, version, claims, gaps, actions, null);
        }

        public Report {
            Objects.requireNonNull(runId, "runId");
            if (version < 1) {
                throw new IllegalArgumentException("Report version must be positive");
            }
            claims = List.copyOf(claims);
            gaps = List.copyOf(gaps);
            actions = List.copyOf(actions);
            if (trace != null && claims.stream().anyMatch(claim -> !trace.reads().containsAll(claim.citations()))) {
                throw new IllegalArgumentException("Report cites unread evidence");
            }
            var gapIds = new HashSet<String>();
            for (Gap gap : gaps) {
                if (gap.id().isBlank() || gap.description().isBlank() || !gapIds.add(gap.id())) {
                    throw new IllegalArgumentException("A report requires unique, nonblank gap IDs and descriptions");
                }
            }
            if (actions.stream().anyMatch(action -> !gapIds.contains(action.gapId()))) {
                throw new IllegalArgumentException("Every action must reference a gap in the report");
            }
        }
    }

    Optional<Run> start(String tenantId, UUID caseId, UUID idempotencyKey, Instant now);

    Page list(String tenantId, UUID caseId, int limit, int offset);

    Optional<Run> find(String tenantId, UUID caseId, UUID runId);

    Optional<Report> report(String tenantId, UUID caseId, UUID runId);

    boolean markRunning(String tenantId, UUID caseId, UUID runId);

    void clearProgress(String tenantId, UUID caseId, UUID runId);

    boolean saveProgress(String tenantId, UUID jobId, long jobVersion, UUID runId, Trace progress, Instant now);

    boolean publish(String tenantId, UUID caseId, Report report);

    boolean fail(String tenantId, UUID caseId, UUID runId, ErrorCode error);
}
