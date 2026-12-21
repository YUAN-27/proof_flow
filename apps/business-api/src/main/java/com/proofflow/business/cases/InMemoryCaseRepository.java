package com.proofflow.business.cases;

import com.proofflow.business.cases.CaseService.AuditEntry;
import com.proofflow.business.cases.CaseService.CaseSnapshot;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "proofflow.cases.repository", havingValue = "memory", matchIfMissing = true)
class InMemoryCaseRepository implements CaseRepository {
    private final Map<CaseKey, CaseHistory> cases = new HashMap<>();

    @Override
    public synchronized boolean insert(CaseSnapshot snapshot, AuditEntry audit) {
        CaseKey key = new CaseKey(snapshot.tenantId(), snapshot.id());
        CaseHistory created = new CaseHistory(snapshot, List.of(audit));
        return cases.putIfAbsent(key, created) == null;
    }

    @Override
    public synchronized Optional<CaseSnapshot> find(String tenantId, UUID caseId) {
        CaseHistory history = cases.get(new CaseKey(tenantId, caseId));
        return history == null ? Optional.empty() : Optional.of(history.snapshot());
    }

    @Override
    public synchronized List<CaseSnapshot> list(String tenantId, CaseService.Status status, String query, int limit, int offset, boolean archived) {
        return cases.values().stream()
            .filter(history -> history.snapshot().tenantId().equals(tenantId))
            .filter(history -> (history.snapshot().archivedAt() != null) == archived)
            .filter(history -> status == null || history.snapshot().status() == status)
            .filter(history -> history.snapshot().title().toLowerCase(Locale.ROOT).contains(query)
                || history.snapshot().id().toString().contains(query))
            .sorted(Comparator.comparing((CaseHistory history) -> history.audit().getFirst().occurredAt())
                .thenComparing(history -> history.snapshot().id().toString()).reversed())
            .skip(offset).limit(limit).map(CaseHistory::snapshot).toList();
    }

    @Override
    public synchronized boolean setArchived(String tenantId, UUID caseId, long expectedVersion, Instant archivedAt) {
        CaseKey key = new CaseKey(tenantId, caseId);
        CaseHistory current = cases.get(key);
        if (current == null || current.snapshot().version() != expectedVersion) {
            return false;
        }
        CaseSnapshot s = current.snapshot();
        CaseSnapshot updated = new CaseSnapshot(s.id(), s.tenantId(), s.title(), s.status(), s.version(), s.description(), archivedAt);
        cases.put(key, new CaseHistory(updated, current.audit()));
        return true;
    }

    @Override
    public synchronized boolean updateIfVersionMatches(long expectedVersion, CaseSnapshot snapshot, AuditEntry audit) {
        Objects.requireNonNull(audit, "audit");
        CaseKey key = new CaseKey(snapshot.tenantId(), snapshot.id());
        CaseHistory current = cases.get(key);
        if (current == null || current.snapshot().version() != expectedVersion) {
            return false;
        }

        List<AuditEntry> history = new ArrayList<>(current.audit());
        history.add(audit);
        cases.put(key, new CaseHistory(snapshot, List.copyOf(history)));
        return true;
    }

    @Override
    public synchronized List<AuditEntry> auditTrail(String tenantId, UUID caseId) {
        CaseHistory history = cases.get(new CaseKey(tenantId, caseId));
        return history == null ? List.of() : history.audit();
    }

    private record CaseKey(String tenantId, UUID caseId) {}

    private record CaseHistory(CaseSnapshot snapshot, List<AuditEntry> audit) {}
}
