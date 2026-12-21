package com.proofflow.business.cases;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.proofflow.business.cases.CaseService.CaseSnapshot;
import com.proofflow.business.cases.CaseService.Status;
import com.proofflow.business.cases.CaseService.UpdateRejected;
import com.proofflow.business.identity.ActorContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping(CaseController.PATH)
class CaseController {
    static final String PATH = "/api/v1/cases";
    private final CaseService cases;

    CaseController(CaseService cases) {
        this.cases = cases;
    }

    @PostMapping
    ResponseEntity<CaseResponse> create(
        @RequestAttribute(ActorContext.REQUEST_ATTRIBUTE) ActorContext actor, @RequestBody JsonNode body
    ) {
        JsonNode title = body.path("title");
        if (!title.isTextual() || title.textValue().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "title must be a nonblank string");
        }
        JsonNode descriptionNode = body.path("description");
        String description = descriptionNode.textValue();
        if (!descriptionNode.isNull() && !descriptionNode.isMissingNode()
            && (description == null || description.codePointCount(0, description.length()) > 2000)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "description must be a string of at most 2000 characters");
        }
        CaseSnapshot created = cases.create(actor, title.textValue(), description);
        return ResponseEntity.created(URI.create(PATH + "/" + created.id())).body(CaseResponse.from(created));
    }

    @GetMapping("/{caseId}")
    CaseResponse find(
        @RequestAttribute(ActorContext.REQUEST_ATTRIBUTE) ActorContext actor, @PathVariable UUID caseId
    ) {
        return cases.find(actor, caseId).map(CaseResponse::from)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @GetMapping
    CasePage list(@RequestAttribute(ActorContext.REQUEST_ATTRIBUTE) ActorContext actor,
                  @RequestParam(required = false) Status status, @RequestParam(defaultValue = "") String q,
                  @RequestParam(defaultValue = "false") boolean archived,
                  @RequestParam(defaultValue = "25") int limit, @RequestParam(defaultValue = "0") int offset) {
        if (limit < 1 || limit > 100 || offset < 0 || offset > 1_000_000 || q.length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid queue filters or pagination");
        }
        var matches = cases.list(actor, status, q.strip().toLowerCase(Locale.ROOT), limit + 1, offset, archived);
        return new CasePage(matches.stream().limit(limit).map(CaseResponse::from).toList(), matches.size() > limit);
    }

    @GetMapping("/{caseId}/audit")
    List<AuditResponse> audit(@RequestAttribute(ActorContext.REQUEST_ATTRIBUTE) ActorContext actor, @PathVariable UUID caseId) {
        var audit = cases.auditTrail(actor, caseId);
        if (audit.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return audit.stream().map(event -> new AuditResponse(event.actorId(), event.operation(), event.occurredAt(),
            event.version(), event.previousStatus(), event.status())).toList();
    }

    @PatchMapping("/{caseId}/status")
    CaseResponse updateStatus(
        @RequestAttribute(ActorContext.REQUEST_ATTRIBUTE) ActorContext actor,
        @PathVariable UUID caseId,
        @RequestBody JsonNode body
    ) {
        JsonNode version = body.path("expectedVersion");
        if (!version.isIntegralNumber() || !version.canConvertToLong() || version.longValue() < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "expectedVersion must be a positive integer");
        }
        JsonNode status = body.path("status");
        if (!status.isTextual()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status must be a string");
        }
        Status next;
        try {
            next = Status.valueOf(status.textValue());
        } catch (IllegalArgumentException invalidStatus) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown case status");
        }
        return CaseResponse.from(cases.updateStatus(actor, caseId, version.longValue(), next));
    }

    @PatchMapping("/{caseId}/archive")
    CaseResponse updateArchived(
        @RequestAttribute(ActorContext.REQUEST_ATTRIBUTE) ActorContext actor,
        @PathVariable UUID caseId,
        @RequestBody JsonNode body
    ) {
        JsonNode version = body.path("expectedVersion");
        if (!version.isIntegralNumber() || !version.canConvertToLong() || version.longValue() < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "expectedVersion must be a positive integer");
        }
        JsonNode archived = body.path("archived");
        if (!archived.isBoolean()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "archived must be a boolean");
        }
        return CaseResponse.from(cases.setArchived(actor, caseId, version.longValue(), archived.booleanValue()));
    }

    @ExceptionHandler(UpdateRejected.class)
    ProblemDetail rejectedUpdate(UpdateRejected rejected) {
        HttpStatus status = rejected.reason() == CaseService.UpdateFailure.NOT_FOUND
            ? HttpStatus.NOT_FOUND : HttpStatus.CONFLICT;
        ProblemDetail problem = ProblemDetail.forStatus(status);
        problem.setProperty("code", rejected.reason().name());
        return problem;
    }

    record CaseResponse(UUID id, String title, Status status, long version,
                        @JsonInclude(JsonInclude.Include.NON_NULL) String description,
                        @JsonInclude(JsonInclude.Include.NON_NULL) Instant archivedAt) {
        static CaseResponse from(CaseSnapshot snapshot) {
            return new CaseResponse(snapshot.id(), snapshot.title(), snapshot.status(), snapshot.version(),
                snapshot.description(), snapshot.archivedAt());
        }
    }

    record CasePage(List<CaseResponse> items, boolean hasMore) {}

    record AuditResponse(String actorId, CaseService.Operation operation, Instant occurredAt, long version,
                         Status previousStatus, Status status) {}
}
