package com.proofflow.business.evidence;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public final class EvidenceExtractionService {
    private final EvidenceRepository attachments;
    private final EvidenceVersionStore versions;
    private final EvidenceTextExtractor extractor;

    EvidenceExtractionService(EvidenceRepository attachments, EvidenceVersionStore versions,
                              EvidenceTextExtractor extractor) {
        this.attachments = attachments;
        this.versions = versions;
        this.extractor = extractor;
    }

    public Optional<EvidenceVersionStore.Version> extract(String tenantId, UUID caseId, UUID evidenceId,
                                                         UUID revisionId, Instant now) {
        var existing = versions.findRevision(tenantId, caseId, revisionId);
        if (existing.isPresent()) {
            if (!existing.orElseThrow().reference().evidenceId().equals(evidenceId)) {
                throw new IllegalArgumentException("Evidence revision already belongs to another attachment");
            }
            return existing;
        }
        return attachments.find(tenantId, caseId, evidenceId)
            .flatMap(attachment -> extractor.extract(attachment.metadata().contentType(), attachment.content()))
            .filter(text -> !text.isBlank())
            .map(text -> versions.publish(tenantId, caseId, evidenceId, revisionId, text, now));
    }
}
