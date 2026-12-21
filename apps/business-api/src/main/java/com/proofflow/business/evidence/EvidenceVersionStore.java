package com.proofflow.business.evidence;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EvidenceVersionStore {
    record Reference(UUID evidenceId, long version, UUID revisionId, long evidenceSetVersion, String filename) {}

    record Version(Reference reference, String text, Instant extractedAt) {}

    long currentSetVersion(String tenantId, UUID caseId);

    Version publish(String tenantId, UUID caseId, UUID evidenceId, UUID revisionId, String text, Instant now);

    Optional<Version> findRevision(String tenantId, UUID caseId, UUID revisionId);

    Optional<Version> find(String tenantId, UUID caseId, UUID evidenceId, long version);

    Optional<Version> findLatest(String tenantId, UUID caseId, UUID evidenceId);

    /** Selects one revision per attachment at the requested evidence-set snapshot. */
    List<Reference> listAt(String tenantId, UUID caseId, long evidenceSetVersion);
}
