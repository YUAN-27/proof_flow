package com.proofflow.business.evidence;

import com.fasterxml.jackson.databind.JsonNode;
import com.proofflow.business.cases.CaseService;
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
import java.util.List;
import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "proofflow.evidence.persistence", havingValue = "true")
final class OcrController {
    private static final String JOBS = "/internal/v1/ocr-jobs";
    private final OcrJobs queue;
    private final EvidenceRepository evidence;
    private final CaseService cases;
    private final String tenant;

    OcrController(OcrJobs queue, EvidenceRepository evidence, CaseService cases,
                  @Value("${PROOFFLOW_WORKER_TENANT:}") String tenant) {
        this.queue = queue;
        this.evidence = evidence;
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
        var version = body.path("jobVersion");
        var text = body.path("text");
        if (!body.isObject() || body.size() != 3 || !version.isIntegralNumber() || !version.canConvertToLong()
                || version.longValue() < 1 || !jobId.toString().equals(body.path("evidenceVersionId").textValue())
                || !(text.isNull() || (text.isTextual() && !text.textValue().isBlank()
                    && text.textValue().getBytes(StandardCharsets.UTF_8).length <= 512_000))) {
            return ResponseEntity.badRequest().build();
        }
        boolean accepted = queue.complete(workerTenant(), jobId, version.longValue(), text.textValue());
        return ResponseEntity.status(accepted ? HttpStatus.NO_CONTENT : HttpStatus.CONFLICT).build();
    }

    @GetMapping("/api/v1/cases/{caseId}/evidence-extractions")
    List<OcrJobs.Status> statuses(@RequestAttribute(ActorContext.REQUEST_ATTRIBUTE) ActorContext actor,
                                  @PathVariable UUID caseId) {
        if (cases.find(actor, caseId).isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return queue.statuses(actor.tenantId(), caseId);
    }
}
