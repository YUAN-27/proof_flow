package com.proofflow.business.evidence;

import java.util.Optional;

@FunctionalInterface
public interface EvidenceTextExtractor {
    /** Returns readable extracted text, or empty when the attachment yields no readable text. */
    Optional<String> extract(String contentType, byte[] content);
}
