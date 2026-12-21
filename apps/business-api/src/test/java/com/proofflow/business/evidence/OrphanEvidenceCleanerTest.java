package com.proofflow.business.evidence;

import com.proofflow.business.evidence.EvidenceObjectStore.StoredObject;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrphanEvidenceCleanerTest {
    private static final Instant NOW = Instant.parse("2026-12-21T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Duration GRACE = Duration.ofHours(24);

    private final EvidenceObjectStore objects = mock(EvidenceObjectStore.class);
    private final MySqlEvidenceMetadataRepository metadata = mock(MySqlEvidenceMetadataRepository.class);

    @Test
    void deletesOnlyUnreferencedObjectsOlderThanGracePeriod() {
        var oldOrphan = new StoredObject("case-evidence/orphan-1", NOW.minus(Duration.ofHours(25)));
        var oldReferenced = new StoredObject("case-evidence/live-1", NOW.minus(Duration.ofDays(3)));
        var recentUnreferenced = new StoredObject("case-evidence/fresh-1", NOW.minus(Duration.ofHours(2)));
        var missingTimestamp = new StoredObject("case-evidence/unknown-1", null);

        when(objects.list("case-evidence/")).thenReturn(List.of(
            oldOrphan, oldReferenced, recentUnreferenced, missingTimestamp));
        when(metadata.findExistingObjectKeys(List.of("case-evidence/orphan-1", "case-evidence/live-1")))
            .thenReturn(Set.of("case-evidence/live-1"));

        var cleaner = new OrphanEvidenceCleaner(objects, metadata, CLOCK, "case-evidence/", GRACE, 100, false);
        var report = cleaner.runOnce();

        assertThat(report).isEqualTo(new OrphanEvidenceCleaner.CleanupReport(4, 2, 1, 1, 0, false, false));
        verify(objects).delete("case-evidence/orphan-1");
        verify(objects, never()).delete("case-evidence/live-1");
        verify(objects, never()).delete("case-evidence/fresh-1");
        verify(objects, never()).delete("case-evidence/unknown-1");
    }

    @Test
    void dryRunCountsOrphansWithoutDeleting() {
        var oldOrphan = new StoredObject("case-evidence/orphan-1", NOW.minus(Duration.ofHours(48)));
        when(objects.list("case-evidence/")).thenReturn(List.of(oldOrphan));
        when(metadata.findExistingObjectKeys(List.of("case-evidence/orphan-1"))).thenReturn(Set.of());

        var cleaner = new OrphanEvidenceCleaner(objects, metadata, CLOCK, "case-evidence/", GRACE, 100, true);
        var report = cleaner.runOnce();

        assertThat(report).isEqualTo(new OrphanEvidenceCleaner.CleanupReport(1, 0, 1, 0, 0, true, false));
        verify(objects, never()).delete(anyString());
    }

    @Test
    void capsDeletesPerRunAndMarksTruncated() {
        var o1 = new StoredObject("case-evidence/o1", NOW.minus(Duration.ofHours(30)));
        var o2 = new StoredObject("case-evidence/o2", NOW.minus(Duration.ofHours(30)));
        when(objects.list("case-evidence/")).thenReturn(List.of(o1, o2));
        when(metadata.findExistingObjectKeys(any())).thenReturn(Set.of());

        var cleaner = new OrphanEvidenceCleaner(objects, metadata, CLOCK, "case-evidence/", GRACE, 1, false);
        var report = cleaner.runOnce();

        assertThat(report.deleted()).isEqualTo(1);
        assertThat(report.truncated()).isTrue();
        verify(objects).delete("case-evidence/o1");
        verify(objects, never()).delete("case-evidence/o2");
    }

    @Test
    void failsClosedWhenMetadataLookupFails() {
        var oldOrphan = new StoredObject("case-evidence/o1", NOW.minus(Duration.ofHours(30)));
        when(objects.list("case-evidence/")).thenReturn(List.of(oldOrphan));
        when(metadata.findExistingObjectKeys(any()))
            .thenThrow(new EvidenceStorageException("db down", null));

        var cleaner = new OrphanEvidenceCleaner(objects, metadata, CLOCK, "case-evidence/", GRACE, 100, false);

        assertThatThrownBy(cleaner::runOnce).isInstanceOf(EvidenceStorageException.class);
        verify(objects, never()).delete(anyString());
    }

    @Test
    void recordsDeleteFailuresAndContinuesCleaningOtherOrphans() {
        var o1 = new StoredObject("case-evidence/o1", NOW.minus(Duration.ofHours(30)));
        var o2 = new StoredObject("case-evidence/o2", NOW.minus(Duration.ofHours(30)));
        when(objects.list("case-evidence/")).thenReturn(List.of(o1, o2));
        when(metadata.findExistingObjectKeys(any())).thenReturn(Set.of());
        doThrow(new EvidenceStorageException("storage busy", null)).when(objects).delete("case-evidence/o1");

        var cleaner = new OrphanEvidenceCleaner(objects, metadata, CLOCK, "case-evidence/", GRACE, 100, false);
        var report = cleaner.runOnce();

        assertThat(report.orphansFound()).isEqualTo(2);
        assertThat(report.deleted()).isEqualTo(1);
        assertThat(report.deleteFailures()).isEqualTo(1);
        verify(objects).delete("case-evidence/o2");
    }

    @Test
    void rejectsInvalidGracePeriodOrMaxDeletes() {
        assertThatThrownBy(() -> new OrphanEvidenceCleaner(objects, metadata, CLOCK,
            "case-evidence/", Duration.ZERO, 10, true))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OrphanEvidenceCleaner(objects, metadata, CLOCK,
            "case-evidence/", GRACE, 0, true))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
