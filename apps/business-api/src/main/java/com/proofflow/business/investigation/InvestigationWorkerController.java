package com.proofflow.business.investigation;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.proofflow.business.cases.CaseRepository;
import com.proofflow.business.cases.CaseService;
import com.proofflow.business.db.DatabaseAccessException;
import com.proofflow.business.evidence.EvidenceVersionStore;
import com.proofflow.business.investigation.InvestigationJobService.Lease;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/internal/v1")
@ConditionalOnProperty(name = "proofflow.cases.repository", havingValue = "mysql")
final class InvestigationWorkerController {
    private static final Duration LEASE = Duration.ofMinutes(2);
    private final InvestigationJobService jobs;
    private final CaseRepository cases;
    private final EvidenceVersionStore evidence;
    private final String tenant;

    InvestigationWorkerController(InvestigationJobService jobs, CaseRepository cases, EvidenceVersionStore evidence,
                                  @Value("${PROOFFLOW_WORKER_TENANT:}") String tenant) {
        this.jobs = jobs;
        this.cases = cases;
        this.evidence = evidence;
        this.tenant = tenant.strip();
    }

    private String tenant() {
        if (tenant.isEmpty()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        return tenant;
    }

    @PostMapping("/investigation-jobs/claim")
    ResponseEntity<Lease> claim() {
        return jobs.claim(tenant(), Instant.now(), LEASE)
            .map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }

    record Renewal(long jobVersion, UUID runId) {}

    @PostMapping("/investigation-jobs/{jobId}/renew")
    ResponseEntity<Void> renew(@PathVariable UUID jobId, @RequestBody Renewal body) {
        String workerTenant = tenant();
        if (body.jobVersion() < 1 || body.runId() == null) {
            return ResponseEntity.badRequest().build();
        }
        boolean renewed = jobs.renew(workerTenant, jobId, body.jobVersion(), body.runId(), Instant.now(), LEASE);
        return ResponseEntity.status(renewed ? HttpStatus.NO_CONTENT : HttpStatus.CONFLICT).build();
    }

    record Progress(long jobVersion, UUID runId, InvestigationStore.Trace trace) {}

    @PostMapping("/investigation-jobs/{jobId}/progress")
    ResponseEntity<Void> progress(@PathVariable UUID jobId, @RequestBody Progress body) {
        String workerTenant = tenant();
        if (body.jobVersion() < 1 || body.runId() == null || body.trace() == null) {
            return ResponseEntity.badRequest().build();
        }
        boolean accepted = jobs.progress(workerTenant, jobId, body.jobVersion(), body.runId(), body.trace(), Instant.now());
        return ResponseEntity.status(accepted ? HttpStatus.NO_CONTENT : HttpStatus.CONFLICT).build();
    }

    record Completion(long jobVersion, UUID runId, InvestigationStore.Report report,
                      InvestigationStore.ErrorCode errorCode) {}

    @PostMapping("/investigation-jobs/{jobId}/complete")
    ResponseEntity<Void> complete(@PathVariable UUID jobId, @RequestBody Completion body) {
        String workerTenant = tenant();
        var report = body.report();
        if (body.jobVersion() < 1 || body.runId() == null || (report == null) == (body.errorCode() == null)
                || (report != null && !report.runId().equals(body.runId()))) {
            return ResponseEntity.badRequest().build();
        }
        boolean accepted = report == null
            ? jobs.fail(workerTenant, jobId, body.jobVersion(), body.runId(), body.errorCode(), Instant.now())
            : jobs.publish(workerTenant, jobId, body.jobVersion(), report, Instant.now());
        return ResponseEntity.status(accepted ? HttpStatus.NO_CONTENT : HttpStatus.CONFLICT).build();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    void invalidReport() {}

    @ExceptionHandler(DatabaseAccessException.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    void storageUnavailable() {}

    private Lease active(UUID runId, UUID jobId, long version) {
        return jobs.active(tenant(), jobId, version, runId, Instant.now())
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT));
    }

    record CaseView(UUID id, String title, CaseService.Status status, long version,
                    @JsonInclude(JsonInclude.Include.NON_NULL) String description) {}
    record CaseResult(@JsonProperty("case") CaseView snapshot, long evidenceSetVersion) {}
    record Item(UUID evidenceId, long version, UUID evidenceVersionId, String filename) {
        static Item from(EvidenceVersionStore.Reference ref) {
            return new Item(ref.evidenceId(), ref.version(), ref.revisionId(), ref.filename());
        }
    }
    record Listing(long evidenceSetVersion, List<Item> items) {}
    record Reading(Item evidence, String text) {}

    @GetMapping("/investigation-runs/{runId}/case")
    CaseResult getCase(@PathVariable UUID runId, @RequestHeader("X-Job-Id") UUID jobId,
                       @RequestHeader("X-Job-Version") long version) {
        var lease = active(runId, jobId, version);
        var c = cases.find(tenant, lease.caseId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return new CaseResult(new CaseView(c.id(), c.title(), c.status(), c.version(), c.description()),
            lease.evidenceSetVersion());
    }

    @GetMapping("/investigation-runs/{runId}/evidence")
    Listing list(@PathVariable UUID runId, @RequestHeader("X-Job-Id") UUID jobId,
                 @RequestHeader("X-Job-Version") long version) {
        var lease = active(runId, jobId, version);
        var refs = evidence.listAt(tenant, lease.caseId(), lease.evidenceSetVersion());
        return new Listing(lease.evidenceSetVersion(), refs.stream().map(Item::from).toList());
    }

    @GetMapping("/investigation-runs/{runId}/evidence/{evidenceId}/versions/{revision}")
    Reading read(@PathVariable UUID runId, @PathVariable UUID evidenceId, @PathVariable long revision,
                 @RequestHeader("X-Job-Id") UUID jobId, @RequestHeader("X-Job-Version") long version) {
        if (revision < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        var lease = active(runId, jobId, version);
        return evidence.listAt(tenant, lease.caseId(), lease.evidenceSetVersion()).stream()
            .filter(ref -> ref.evidenceId().equals(evidenceId) && ref.version() == revision)
            .findFirst().flatMap(ref -> evidence.findRevision(tenant, lease.caseId(), ref.revisionId()))
            .map(value -> new Reading(Item.from(value.reference()), value.text()))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
}
