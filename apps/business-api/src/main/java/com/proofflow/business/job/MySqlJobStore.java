package com.proofflow.business.job;

import com.proofflow.business.db.DatabaseAccessException;
import com.proofflow.business.db.DatabaseOperations;
import com.proofflow.business.db.DatabaseService;
import com.proofflow.business.db.DbParams;
import com.proofflow.business.db.DbRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "proofflow.cases.repository", havingValue = "mysql")
public final class MySqlJobStore implements JobStore {
    private static final String SELECT_JOB = """
        SELECT tenant_id, job_id, case_id, kind, subject_id, idempotency_key,
               state, version, created_at, lease_until
        FROM background_jobs
        """;

    private final DatabaseService database;

    public MySqlJobStore(DatabaseService database) {
        this.database = database;
    }

    @Override
    public Job enqueue(Submission submission, Instant now) {
        return database.inTransaction(transaction -> {
            transaction.insertIgnoreDuplicate("background_jobs", DbParams
                .of("tenant_id", submission.tenantId())
                .uuidBytes("job_id", UUID.randomUUID())
                .uuidBytes("case_id", submission.caseId())
                .add("kind", submission.kind().name())
                .uuidBytes("subject_id", submission.subjectId())
                .uuidBytes("idempotency_key", submission.idempotencyKey())
                .add("state", State.QUEUED.name())
                .add("version", 1L)
                .utcMicros("created_at", now));
            return transaction.queryOne(SELECT_JOB + """
                WHERE tenant_id = :tenant AND case_id = :caseId
                  AND kind = :kind AND idempotency_key = :requestKey
                FOR UPDATE
                """, DbParams.of("tenant", submission.tenantId())
                .uuidBytes("caseId", submission.caseId())
                .add("kind", submission.kind().name())
                .uuidBytes("requestKey", submission.idempotencyKey()), MySqlJobStore::mapJob)
                .orElseThrow(() -> new DatabaseAccessException("Job disappeared after enqueue", null));
        });
    }

    @Override
    public Optional<Job> find(String tenantId, UUID id) {
        return find(database, tenantId, id);
    }

    @Override
    public Optional<Job> claim(String tenantId, Kind kind, Instant now, Duration lease) {
        Instant expiry = deadline(now, lease);
        return database.inTransaction(transaction -> {
            var candidate = transaction.queryOne("""
                SELECT job_id FROM background_jobs
                WHERE tenant_id = :tenant AND kind = :kind
                  AND (state = 'QUEUED' OR (state = 'RUNNING' AND lease_until <= :now))
                ORDER BY created_at, job_id
                LIMIT 1 FOR UPDATE SKIP LOCKED
                """, DbParams.of("tenant", tenantId).add("kind", kind.name()).utcMicros("now", now),
                row -> row.uuidBytes("job_id"));
            if (candidate.isEmpty()) {
                return Optional.empty();
            }
            UUID id = candidate.orElseThrow();
            transaction.update("""
                UPDATE background_jobs
                SET state = 'RUNNING', version = version + 1, lease_until = :leaseUntil
                WHERE tenant_id = :tenant AND job_id = :jobId
                """, jobKey(tenantId, id).utcMicros("leaseUntil", expiry));
            return find(transaction, tenantId, id);
        });
    }

    private static Instant deadline(Instant now, Duration lease) {
        Instant expiry = now.plus(lease).truncatedTo(ChronoUnit.MICROS);
        if (!expiry.isAfter(now.truncatedTo(ChronoUnit.MICROS))) {
            throw new IllegalArgumentException("Job lease must advance by at least one microsecond");
        }
        return expiry;
    }

    @Override
    public boolean renew(String tenantId, UUID id, long expectedVersion, Instant now, Duration lease) {
        Instant expiry = deadline(now, lease);
        // A delayed heartbeat must not move the deadline backwards. Only a new claim changes the version.
        return database.inTransaction(transaction -> {
            int updated = transaction.update("""
                UPDATE background_jobs SET lease_until = :expiry
                WHERE tenant_id = :tenant AND job_id = :jobId
                  AND state = 'RUNNING' AND version = :expectedVersion
                  AND lease_until > :now AND lease_until < :expiry
                """, jobKey(tenantId, id).add("expectedVersion", expectedVersion)
                .utcMicros("now", now).utcMicros("expiry", expiry));
            return updated == 1 || find(transaction, tenantId, id)
                .filter(job -> job.state() == State.RUNNING && job.version() == expectedVersion
                    && !job.leaseUntil().isBefore(expiry))
                .isPresent();
        });
    }

    @Override
    public boolean complete(String tenantId, UUID id, long expectedVersion, State outcome, Instant now) {
        if (outcome != State.SUCCEEDED && outcome != State.FAILED) {
            throw new IllegalArgumentException("Job outcome must be terminal");
        }
        return database.update("""
            UPDATE background_jobs
            SET state = :outcome, version = version + 1, lease_until = NULL
            WHERE tenant_id = :tenant AND job_id = :jobId
              AND state = 'RUNNING' AND version = :expectedVersion AND lease_until > :now
            """, jobKey(tenantId, id).add("outcome", outcome.name())
            .add("expectedVersion", expectedVersion).utcMicros("now", now)) == 1;
    }

    private static Optional<Job> find(DatabaseOperations operations, String tenantId, UUID id) {
        return operations.queryOne(SELECT_JOB + "WHERE tenant_id = :tenant AND job_id = :jobId",
            jobKey(tenantId, id), MySqlJobStore::mapJob);
    }

    private static DbParams jobKey(String tenantId, UUID id) {
        return DbParams.of("tenant", tenantId).uuidBytes("jobId", id);
    }

    private static Job mapJob(DbRow row) {
        var submission = new Submission(row.string("tenant_id"), row.uuidBytes("case_id"),
            Kind.valueOf(row.string("kind")), row.uuidBytes("subject_id"), row.uuidBytes("idempotency_key"));
        State state = State.valueOf(row.string("state"));
        return new Job(row.uuidBytes("job_id"), submission, state, row.longValue("version"),
            row.utcInstant("created_at"), state == State.RUNNING ? row.utcInstant("lease_until") : null);
    }
}
