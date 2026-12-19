package com.proofflow.business.investigation;

import com.fasterxml.jackson.databind.JsonNode;
import com.proofflow.business.cases.CaseService;
import com.proofflow.business.db.DatabaseAccessException;
import com.proofflow.business.evidence.EvidenceVersionStore;
import com.proofflow.business.identity.ActorContext;
import com.proofflow.business.review.ReviewStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.net.URI;
import java.time.Instant;
import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "proofflow.cases.repository", havingValue = "mysql")
@RequestMapping("/api/v1/cases/{caseId}/investigation-runs")
public final class InvestigationController {
    private final CaseService cases;
    private final InvestigationStore runs;
    private final ReviewStore reviews;
    private final EvidenceVersionStore evidence;

    public InvestigationController(CaseService cases, InvestigationStore runs, ReviewStore reviews,
                                   EvidenceVersionStore evidence) {
        this.cases = cases;
        this.runs = runs;
        this.reviews = reviews;
        this.evidence = evidence;
    }

    @GetMapping
    InvestigationStore.Page list(@RequestAttribute(ActorContext.REQUEST_ATTRIBUTE) ActorContext actor,
                                 @PathVariable UUID caseId, @RequestParam(defaultValue = "25") int limit,
                                 @RequestParam(defaultValue = "0") int offset) {
        if (cases.find(actor, caseId).isEmpty()) {
            throw new HttpFailure(HttpStatus.NOT_FOUND, "CASE_NOT_FOUND");
        }
        return runs.list(actor.tenantId(), caseId, limit, offset);
    }

    @PostMapping
    ResponseEntity<InvestigationStore.Run> start(@RequestAttribute(ActorContext.REQUEST_ATTRIBUTE) ActorContext actor,
                                                 @PathVariable UUID caseId,
                                                 @RequestHeader("Idempotency-Key") UUID idempotencyKey) {
        var run = runs.start(actor.tenantId(), caseId, idempotencyKey, Instant.now())
            .orElseThrow(() -> new HttpFailure(HttpStatus.NOT_FOUND, "CASE_NOT_FOUND"));
        URI location = URI.create("/api/v1/cases/" + caseId + "/investigation-runs/" + run.id());
        return ResponseEntity.accepted().location(location).body(run);
    }

    @GetMapping("/{runId}")
    InvestigationStore.Run find(@RequestAttribute(ActorContext.REQUEST_ATTRIBUTE) ActorContext actor,
                                @PathVariable UUID caseId, @PathVariable UUID runId) {
        return requireRun(actor, caseId, runId);
    }

    @GetMapping("/{runId}/report")
    InvestigationStore.Report report(@RequestAttribute(ActorContext.REQUEST_ATTRIBUTE) ActorContext actor,
                                     @PathVariable UUID caseId, @PathVariable UUID runId) {
        requireRun(actor, caseId, runId);
        return runs.report(actor.tenantId(), caseId, runId)
            .orElseThrow(() -> new HttpFailure(HttpStatus.CONFLICT, "REPORT_NOT_READY"));
    }

    record CitationText(UUID caseId, UUID runId, long reportVersion, UUID evidenceId, long version,
                        String filename, Instant extractedAt, String text) {}

    @GetMapping("/{runId}/report/citations/{evidenceId}/versions/{version}")
    ResponseEntity<CitationText> citation(@RequestAttribute(ActorContext.REQUEST_ATTRIBUTE) ActorContext actor,
            @PathVariable UUID caseId, @PathVariable UUID runId, @PathVariable UUID evidenceId,
            @PathVariable long version, @RequestParam(defaultValue = "0") long reportVersion) {
        if (reportVersion < 1 || version < 1) throw new IllegalArgumentException("Invalid version");
        var report = report(actor, caseId, runId);
        if (report.version() != reportVersion) {
            throw new HttpFailure(HttpStatus.CONFLICT, "VERSION_CONFLICT");
        }
        // Publication already validated the frozen snapshot. A read alone is not a citation.
        var reference = new InvestigationStore.Citation(evidenceId, version);
        if (report.claims().stream().noneMatch(claim -> claim.citations().contains(reference))) {
            throw new HttpFailure(HttpStatus.NOT_FOUND, "CITATION_NOT_FOUND");
        }
        var source = evidence.find(actor.tenantId(), caseId, evidenceId, version)
            .orElseThrow(() -> new HttpFailure(HttpStatus.NOT_FOUND, "CITATION_NOT_FOUND"));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new CitationText(
            caseId, runId, reportVersion, evidenceId, version, source.reference().filename(),
            source.extractedAt(), source.text()));
    }

    @GetMapping("/{runId}/review")
    ReviewStore.Review review(@RequestAttribute(ActorContext.REQUEST_ATTRIBUTE) ActorContext actor,
                              @PathVariable UUID caseId, @PathVariable UUID runId) {
        requireRun(actor, caseId, runId);
        return reviews.find(actor.tenantId(), caseId, runId)
            .orElseThrow(() -> new HttpFailure(HttpStatus.CONFLICT, "REPORT_NOT_READY"));
    }

    @PutMapping("/{runId}/review")
    ReviewStore.Review decide(@RequestAttribute(ActorContext.REQUEST_ATTRIBUTE) ActorContext actor,
                              @PathVariable UUID caseId, @PathVariable UUID runId, @RequestBody JsonNode body) {
        JsonNode reportVersion = body.path("reportVersion");
        JsonNode expectedVersion = body.path("expectedVersion");
        JsonNode decision = body.path("decision");
        JsonNode note = body.path("note");
        if (!body.isObject() || body.size() != (note.isMissingNode() ? 3 : 4)
            || !reportVersion.isIntegralNumber() || !reportVersion.canConvertToLong()
            || !expectedVersion.isIntegralNumber() || !expectedVersion.canConvertToLong()
            || !decision.isTextual() || (!note.isMissingNode() && !note.isTextual())) {
            throw new IllegalArgumentException("Invalid review submission");
        }
        var submission = new ReviewStore.Submission(reportVersion.longValue(), expectedVersion.longValue(),
            ReviewStore.Decision.valueOf(decision.textValue()), note.textValue());
        return reviews.decide(actor.tenantId(), caseId, runId, actor.actorId(), submission, Instant.now());
    }

    private InvestigationStore.Run requireRun(ActorContext actor, UUID caseId, UUID runId) {
        return runs.find(actor.tenantId(), caseId, runId)
            .orElseThrow(() -> new HttpFailure(HttpStatus.NOT_FOUND, "RUN_NOT_FOUND"));
    }

    @ExceptionHandler(HttpFailure.class)
    ProblemDetail expectedFailure(HttpFailure failure) {
        return problem(failure.status, failure.getMessage());
    }

    @ExceptionHandler(ReviewStore.Rejected.class)
    ProblemDetail rejectedReview(ReviewStore.Rejected failure) {
        var status = failure.reason() == ReviewStore.Rejection.RUN_NOT_FOUND
            ? HttpStatus.NOT_FOUND : HttpStatus.CONFLICT;
        return problem(status, failure.reason().name());
    }

    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class,
        MethodArgumentTypeMismatchException.class, MissingRequestHeaderException.class})
    ProblemDetail invalidRequest() {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
    }

    @ExceptionHandler(InvestigationStore.ExtractionPending.class)
    ProblemDetail extractionPending() {
        return problem(HttpStatus.CONFLICT, "EXTRACTION_PENDING");
    }

    @ExceptionHandler(DatabaseAccessException.class)
    ProblemDetail unavailable() {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "STORAGE_UNAVAILABLE");
    }

    private static ProblemDetail problem(HttpStatus status, String code) {
        var result = ProblemDetail.forStatus(status);
        result.setProperty("code", code);
        return result;
    }

    private static final class HttpFailure extends RuntimeException {
        private final HttpStatus status;

        HttpFailure(HttpStatus status, String code) {
            super(code);
            this.status = status;
        }
    }
}
