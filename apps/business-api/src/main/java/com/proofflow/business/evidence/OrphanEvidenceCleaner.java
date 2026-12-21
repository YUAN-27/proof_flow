package com.proofflow.business.evidence;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Reconciles object storage against {@code case_evidence} metadata and cleans up
 * unreferenced orphan objects that are older than a configured grace period.
 *
 * <p>Uploads intentionally keep objects on SQL failure because a network drop can hide
 * a committed transaction. Waiting for {@code gracePeriod} and failing closed on any
 * database lookup error ensures committed evidence is never removed.
 */
final class OrphanEvidenceCleaner {
    static final String DEFAULT_PREFIX = "case-evidence/";
    static final Duration DEFAULT_GRACE_PERIOD = Duration.ofHours(24);
    static final int DEFAULT_MAX_DELETES = 200;
    private static final int BATCH_SIZE = 100;
    private static final Logger log = LoggerFactory.getLogger(OrphanEvidenceCleaner.class);

    private final EvidenceObjectStore objects;
    private final MySqlEvidenceMetadataRepository metadata;
    private final Clock clock;
    private final String prefix;
    private final Duration gracePeriod;
    private final int maxDeletesPerRun;
    private final boolean dryRun;

    OrphanEvidenceCleaner(EvidenceObjectStore objects,
                          MySqlEvidenceMetadataRepository metadata,
                          Clock clock,
                          String prefix,
                          Duration gracePeriod,
                          int maxDeletesPerRun,
                          boolean dryRun) {
        this.objects = Objects.requireNonNull(objects, "objects");
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.prefix = Objects.requireNonNull(prefix, "prefix");
        this.gracePeriod = Objects.requireNonNull(gracePeriod, "gracePeriod");
        if (gracePeriod.isZero() || gracePeriod.isNegative()) {
            throw new IllegalArgumentException("gracePeriod must be positive");
        }
        if (maxDeletesPerRun < 1) {
            throw new IllegalArgumentException("maxDeletesPerRun must be at least 1");
        }
        this.maxDeletesPerRun = maxDeletesPerRun;
        this.dryRun = dryRun;
    }

    CleanupReport runOnce() {
        Instant cutoff = clock.instant().minus(gracePeriod);
        List<EvidenceObjectStore.StoredObject> stored = objects.list(prefix);
        int scanned = stored.size();
        int skippedRecent = 0;
        var candidates = new ArrayList<String>();

        for (var item : stored) {
            if (item.lastModified() == null || !item.lastModified().isBefore(cutoff)) {
                skippedRecent++;
                continue;
            }
            candidates.add(item.key());
        }

        int orphansFound = 0;
        int deleted = 0;
        int deleteFailures = 0;
        boolean truncated = false;

        for (int start = 0; start < candidates.size(); start += BATCH_SIZE) {
            int end = Math.min(start + BATCH_SIZE, candidates.size());
            List<String> batch = candidates.subList(start, end);
            // Fail closed: any DB exception propagates and aborts deletion for this batch.
            var existing = metadata.findExistingObjectKeys(batch);
            for (String key : batch) {
                if (existing.contains(key)) {
                    continue;
                }
                orphansFound++;
                if (dryRun) {
                    continue;
                }
                if (deleted >= maxDeletesPerRun) {
                    truncated = true;
                    break;
                }
                try {
                    objects.delete(key);
                    deleted++;
                } catch (RuntimeException error) {
                    deleteFailures++;
                    log.warn("Failed to delete orphan evidence object key={}", key, error);
                }
            }
            if (truncated) {
                break;
            }
        }

        var report = new CleanupReport(scanned, skippedRecent, orphansFound, deleted, deleteFailures, dryRun, truncated);
        log.info("Orphan evidence cleanup completed: scanned={}, skippedRecent={}, orphansFound={}, deleted={}, "
                + "deleteFailures={}, dryRun={}, truncated={}",
            report.scanned(), report.skippedRecent(), report.orphansFound(), report.deleted(),
            report.deleteFailures(), report.dryRun(), report.truncated());
        return report;
    }

    record CleanupReport(int scanned, int skippedRecent, int orphansFound, int deleted,
                         int deleteFailures, boolean dryRun, boolean truncated) {}
}
