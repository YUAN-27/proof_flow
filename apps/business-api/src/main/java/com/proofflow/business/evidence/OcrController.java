package com.proofflow.business.evidence;

import com.fasterxml.jackson.databind.JsonNode;
import com.proofflow.business.cases.CaseService;
import com.proofflow.business.db.DatabaseAccessException;
import com.proofflow.business.identity.ActorContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "proofflow.evidence.persistence", havingValue = "true")
final class OcrController {
    private static final String JOBS = "/internal/v1/ocr-jobs";
    private final OcrJobs queue;
    private final EvidenceRepository evidence;
    private final EvidenceVersionStore versions;
    private final CaseService cases;
    private final String tenant;

    OcrController(OcrJobs queue, EvidenceRepository evidence, EvidenceVersionStore versions, CaseService cases,
                  @Value("${PROOFFLOW_WORKER_TENANT:}") String tenant) {
        this.queue = queue;
        this.evidence = evidence;
        this.versions = versions;
        this.cases = cases;
        this.tenant = tenant.strip();
    }

    private String workerTenant() {
        if (tenant.isEmpty()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        return tenant;
    }

    @PostMapping(JOBS + "/claim")
    ResponseEntity<OcrJobs.Lease> claim() {
        return queue.claim(workerTenant()).map(ResponseEntity::ok)
            .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping(JOBS + "/{jobId}/content")
    ResponseEntity<byte[]> content(@PathVariable UUID jobId, @RequestHeader("X-Job-Version") long version) {
        var claim = queue.active(workerTenant(), jobId, version)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT));
        var attachment = evidence.find(tenant, claim.caseId(), claim.subjectId())
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .header("X-Evidence-Version-Id", jobId.toString())
            .contentType(MediaType.parseMediaType(attachment.metadata().contentType()))
            .body(attachment.content());
    }

    @PostMapping(JOBS + "/{jobId}/complete")
    ResponseEntity<Void> complete(@PathVariable UUID jobId, @RequestBody JsonNode body) {
        String tenantId = workerTenant();
        var version = body.path("jobVersion");
        var text = body.path("text");
        if (!body.isObject() || body.size() != 3 || !version.isIntegralNumber() || !version.canConvertToLong()
                || version.longValue() < 1 || !matchesUuid(jobId, body.path("evidenceVersionId").textValue())
                || !(text.isNull() || (text.isTextual() && !text.textValue().isBlank()
                    && text.textValue().getBytes(StandardCharsets.UTF_8).length <= 512_000))) {
            return ResponseEntity.badRequest().build();
        }
        boolean accepted = queue.complete(tenantId, jobId, version.longValue(), text.textValue());
        return ResponseEntity.status(accepted ? HttpStatus.NO_CONTENT : HttpStatus.CONFLICT).build();
    }

    @ExceptionHandler({DatabaseAccessException.class, EvidenceStorageException.class})
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    void storageUnavailable() {}

    private static boolean matchesUuid(UUID expected, String candidate) {
        if (candidate == null) {
            return false;
        }
        try {
            return expected.equals(UUID.fromString(candidate));
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    record ExtractionView(UUID caseId, UUID evidenceId, long version, String filename,
                          Instant extractedAt, String text) {}

    @GetMapping("/api/v1/cases/{caseId}/evidence-extractions")
    List<OcrJobs.Status> statuses(@RequestAttribute(ActorContext.REQUEST_ATTRIBUTE) ActorContext actor,
                                  @PathVariable UUID caseId) {
        if (cases.find(actor, caseId).isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return queue.statuses(actor.tenantId(), caseId);
    }

    @GetMapping("/api/v1/cases/{caseId}/evidence/{evidenceId}/extraction")
    ResponseEntity<ExtractionView> extraction(@RequestAttribute(ActorContext.REQUEST_ATTRIBUTE) ActorContext actor,
                                              @PathVariable UUID caseId, @PathVariable UUID evidenceId) {
        if (cases.find(actor, caseId).isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var version = versions.findLatest(actor.tenantId(), caseId, evidenceId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ExtractionView(
            caseId, evidenceId, version.reference().version(), version.reference().filename(),
            version.extractedAt(), version.text()));
    }
}
