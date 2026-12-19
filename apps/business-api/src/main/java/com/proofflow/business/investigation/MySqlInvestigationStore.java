package com.proofflow.business.investigation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.proofflow.business.db.DatabaseAccessException;
import com.proofflow.business.db.DatabaseOperations;
import com.proofflow.business.db.DatabaseService;
import com.proofflow.business.db.DbParams;
import com.proofflow.business.db.DbRow;
import com.proofflow.business.evidence.EvidenceVersionStore;
import com.proofflow.business.evidence.OcrJobs;
import com.proofflow.business.job.JobStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Component
@ConditionalOnProperty(name = "proofflow.cases.repository", havingValue = "mysql")
public final class MySqlInvestigationStore implements InvestigationStore {
    private static final String SELECT_RUN = """
        SELECT run_id, case_id, evidence_set_version, status, error_code, created_at
        FROM investigation_runs WHERE tenant_id = :tenant AND case_id = :caseId
        """;

    private final DatabaseService database;
    private final JobStore jobs;
    private final EvidenceVersionStore evidence;
    private final ObjectMapper mapper;

    public MySqlInvestigationStore(DatabaseService database, JobStore jobs, EvidenceVersionStore evidence,
                                   ObjectMapper mapper) {
        this.database = database;
        this.jobs = jobs;
        this.evidence = evidence;
        this.mapper = mapper;
    }

    @Override
    public Optional<Run> start(String tenantId, UUID caseId, UUID idempotencyKey, Instant now) {
        return database.inTransaction(transaction -> {
            DbParams key = caseKey(tenantId, caseId);
            if (transaction.queryOne("""
                SELECT case_id FROM case_records WHERE tenant_id = :tenant AND case_id = :caseId FOR UPDATE
                """, key, row -> row.uuidBytes("case_id")).isEmpty()) {
                return Optional.empty();
            }

            UUID proposedRunId = UUID.randomUUID();
            var job = jobs.enqueue(new JobStore.Submission(tenantId, caseId, JobStore.Kind.INVESTIGATION,
                proposedRunId, idempotencyKey), now);
            UUID runId = job.submission().subjectId();
            if (runId.equals(proposedRunId)) {
                if (OcrJobs.pending(transaction, tenantId, caseId)) throw new ExtractionPending();
                transaction.insert("investigation_runs", DbParams.of("tenant_id", tenantId)
                    .uuidBytes("case_id", caseId).uuidBytes("run_id", runId)
                    .add("evidence_set_version", evidence.currentSetVersion(tenantId, caseId))
                    .add("status", Status.QUEUED.name()).utcMicros("created_at", now));
            }
            return Optional.of(find(transaction, key, runId).orElseThrow(
                () -> new DatabaseAccessException("Investigation job has no run", null)));
        });
    }

    @Override
    public Page list(String tenantId, UUID caseId, int limit, int offset) {
        if (limit < 1 || limit > 100 || offset < 0 || offset > 1_000_000) {
            throw new IllegalArgumentException("Invalid investigation pagination");
        }
        var rows = database.queryList(SELECT_RUN + """
            ORDER BY created_at DESC, run_id DESC LIMIT :limit OFFSET :offset
            """, caseKey(tenantId, caseId).add("limit", limit + 1).add("offset", offset),
            MySqlInvestigationStore::mapRun);
        boolean hasMore = rows.size() > limit;
        return new Page(List.copyOf(rows.subList(0, Math.min(rows.size(), limit))), hasMore);
    }

    @Override
    public Optional<Run> find(String tenantId, UUID caseId, UUID runId) {
        return find(database, caseKey(tenantId, caseId), runId);
    }

    @Override
    public Optional<Report> report(String tenantId, UUID caseId, UUID runId) {
        return database.queryOne("""
            SELECT report_json FROM investigation_reports
            WHERE tenant_id = :tenant AND case_id = :caseId AND run_id = :runId
            ORDER BY version DESC LIMIT 1
            """, runKey(tenantId, caseId, runId), row -> decodeReport(row.string("report_json")));
    }

    @Override
    public boolean markRunning(String tenantId, UUID caseId, UUID runId) {
        return updateState(database, runKey(tenantId, caseId, runId), Status.QUEUED, Status.RUNNING, null);
    }

    @Override
    public boolean publish(String tenantId, UUID caseId, Report report) {
        return database.inTransaction(transaction -> {
            DbParams caseKey = caseKey(tenantId, caseId);
            var run = find(transaction, caseKey, report.runId());
            if (run.isEmpty() || run.orElseThrow().status() != Status.RUNNING) {
                return false;
            }
            var snapshot = evidence.listAt(tenantId, caseId, run.orElseThrow().evidenceSetVersion()).stream()
                .map(reference -> new Citation(reference.evidenceId(), reference.version()))
                .collect(Collectors.toUnmodifiableSet());
            var trace = report.trace();
            if (trace != null && (trace.evidenceSetVersion() != run.orElseThrow().evidenceSetVersion()
                    || trace.evidenceCount() != snapshot.size() || !snapshot.containsAll(trace.reads()))) {
                throw new IllegalArgumentException("Investigation trace does not match the pinned snapshot");
            }
            if (report.claims().stream().flatMap(claim -> claim.citations().stream())
                .anyMatch(citation -> !snapshot.contains(citation))) {
                throw new IllegalArgumentException("Report citation is outside the run's evidence snapshot");
            }
            if (!updateState(transaction, caseKey.uuidBytes("runId", report.runId()),
                Status.RUNNING, Status.SUCCEEDED, null)) {
                return false;
            }
            transaction.insert("investigation_reports", DbParams.of("tenant_id", tenantId)
                .uuidBytes("case_id", caseId).uuidBytes("run_id", report.runId())
                .add("version", report.version()).add("report_json", encodeReport(report)));
            return true;
        });
    }

    @Override
    public boolean fail(String tenantId, UUID caseId, UUID runId, ErrorCode error) {
        return updateState(database, runKey(tenantId, caseId, runId), Status.RUNNING, Status.FAILED, error.name());
    }

    private static boolean updateState(DatabaseOperations operations, DbParams key, Status from, Status to,
                                       String error) {
        return operations.update("""
            UPDATE investigation_runs SET status = :status, error_code = :errorCode
            WHERE tenant_id = :tenant AND case_id = :caseId AND run_id = :runId AND status = :previous
            """, key.add("status", to.name()).add("errorCode", error).add("previous", from.name())) == 1;
    }

    private static Optional<Run> find(DatabaseOperations operations, DbParams key, UUID runId) {
        return operations.queryOne(SELECT_RUN + "AND run_id = :runId", key.uuidBytes("runId", runId),
            MySqlInvestigationStore::mapRun);
    }

    private static DbParams caseKey(String tenantId, UUID caseId) {
        return DbParams.of("tenant", tenantId).uuidBytes("caseId", caseId);
    }

    private static DbParams runKey(String tenantId, UUID caseId, UUID runId) {
        return caseKey(tenantId, caseId).uuidBytes("runId", runId);
    }

    private static Run mapRun(DbRow row) {
        String error = row.nullableString("error_code");
        return new Run(row.uuidBytes("run_id"), row.uuidBytes("case_id"), row.longValue("evidence_set_version"),
            Status.valueOf(row.string("status")), row.utcInstant("created_at"),
            error == null ? null : ErrorCode.valueOf(error));
    }

    private String encodeReport(Report report) {
        try {
            return mapper.writeValueAsString(report);
        } catch (JsonProcessingException error) {
            throw new DatabaseAccessException("Could not encode investigation report", error);
        }
    }

    private Report decodeReport(String json) {
        try {
            return mapper.readValue(json, Report.class);
        } catch (JsonProcessingException error) {
            throw new DatabaseAccessException("Could not read investigation report", error);
        }
    }
}
