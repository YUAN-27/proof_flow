package com.proofflow.business.job;

import com.proofflow.business.db.CloseableDatabaseService;
import com.proofflow.business.db.TestDatabaseServices;
import com.proofflow.business.db.DbParams;
import com.proofflow.business.job.JobStore.Kind;
import com.proofflow.business.job.JobStore.State;
import com.proofflow.business.job.JobStore.Submission;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class MySqlJobStoreTest {
    private static final Instant NOW = Instant.parse("2026-12-10T00:00:00Z");
    private static final Duration LEASE = Duration.ofSeconds(30);

    private final String tenant = "job-" + UUID.randomUUID();
    private final UUID caseId = UUID.randomUUID();
    private CloseableDatabaseService database;
    private JobStore jobs;

    @BeforeEach
    void setUp() throws Exception {
        database = TestDatabaseServices.repositoryTestDatabase();
        database.insert("case_records", DbParams.of("tenant_id", tenant).uuidBytes("case_id", caseId)
            .add("title", "Job fixture").add("status", "OPEN").add("version", 1L));
        jobs = new MySqlJobStore(database);
    }

    @AfterEach
    void closeDatabase() {
        if (database != null) {
            database.close();
        }
    }

    @Test
    void retriesReturnTheOriginalJobAndKeepTenantScope() {
        UUID key = UUID.randomUUID();
        var original = new Submission(tenant, caseId, Kind.INVESTIGATION, UUID.randomUUID(), key);
        var retry = new Submission(tenant, caseId, Kind.INVESTIGATION, UUID.randomUUID(), key);

        var first = jobs.enqueue(original, NOW);

        assertThat(jobs.enqueue(retry, NOW.plusSeconds(1))).isEqualTo(first);
        assertThat(first.submission()).isEqualTo(original);
        assertThat(first.state()).isEqualTo(State.QUEUED);
        assertThat(jobs.find("unrelated-tenant", first.id())).isEmpty();
        assertThat(jobs.claim(tenant, Kind.EXTRACT_EVIDENCE, NOW, LEASE)).isEmpty();
    }

    @Test
    void cannotCompleteWithAnExpiredOrSupersededLease() {
        var job = jobs.enqueue(new Submission(tenant, caseId, Kind.INVESTIGATION,
            UUID.randomUUID(), UUID.randomUUID()), NOW);
        var firstClaim = jobs.claim(tenant, Kind.INVESTIGATION, NOW, LEASE).orElseThrow();
        assertThat(firstClaim.id()).isEqualTo(job.id());
        assertThat(jobs.claim(tenant, Kind.INVESTIGATION, NOW.plusSeconds(1), LEASE)).isEmpty();

        Instant expired = NOW.plus(LEASE);
        assertThat(jobs.complete(tenant, firstClaim.id(), firstClaim.version(), State.SUCCEEDED, expired)).isFalse();
        var nextClaim = jobs.claim(tenant, Kind.INVESTIGATION, expired, LEASE).orElseThrow();
        assertThat(nextClaim.id()).isEqualTo(firstClaim.id());
        assertThat(nextClaim.version()).isEqualTo(firstClaim.version() + 1);
        assertThat(jobs.complete(tenant, nextClaim.id(), firstClaim.version(), State.SUCCEEDED, expired)).isFalse();
        assertThat(jobs.complete(tenant, nextClaim.id(), nextClaim.version(), State.SUCCEEDED, expired)).isTrue();
        assertThat(jobs.find(tenant, nextClaim.id()).orElseThrow().state()).isEqualTo(State.SUCCEEDED);
    }

    @Test
    void overlappingHeartbeatsKeepTheLaterDeadlineAndTheSameVersion() throws Exception {
        jobs.enqueue(new Submission(tenant, caseId, Kind.INVESTIGATION,
            UUID.randomUUID(), UUID.randomUUID()), NOW);
        var job = jobs.claim(tenant, Kind.INVESTIGATION, NOW, LEASE).orElseThrow();
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var earlier = workers.submit(() -> {
                start.await();
                return jobs.renew(tenant, job.id(), job.version(), NOW.plusSeconds(5), LEASE);
            });
            var later = workers.submit(() -> {
                start.await();
                return jobs.renew(tenant, job.id(), job.version(), NOW.plusSeconds(10), LEASE);
            });
            start.countDown();
            assertThat(earlier.get(5, TimeUnit.SECONDS)).isTrue();
            assertThat(later.get(5, TimeUnit.SECONDS)).isTrue();
        }
        var renewed = jobs.find(tenant, job.id()).orElseThrow();
        assertThat(renewed.version()).isEqualTo(job.version());
        assertThat(renewed.leaseUntil()).isEqualTo(NOW.plusSeconds(10).plus(LEASE));
    }

    @Test
    void concurrentClaimsAssignOneLeaseToAJob() throws Exception {
        jobs.enqueue(new Submission(tenant, caseId, Kind.EXTRACT_EVIDENCE,
            UUID.randomUUID(), UUID.randomUUID()), NOW);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var one = workers.submit(() -> {
                start.await();
                return jobs.claim(tenant, Kind.EXTRACT_EVIDENCE, NOW, LEASE);
            });
            var two = workers.submit(() -> {
                start.await();
                return jobs.claim(tenant, Kind.EXTRACT_EVIDENCE, NOW, LEASE);
            });
            start.countDown();

            assertThat(one.get(5, TimeUnit.SECONDS).isPresent())
                .isNotEqualTo(two.get(5, TimeUnit.SECONDS).isPresent());
        }
    }
}
