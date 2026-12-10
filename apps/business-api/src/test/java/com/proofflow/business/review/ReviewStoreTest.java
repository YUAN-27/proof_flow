package com.proofflow.business.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.proofflow.business.db.CloseableDatabaseService;
import com.proofflow.business.db.DbParams;
import com.proofflow.business.db.TestDatabaseServices;
import com.proofflow.business.evidence.MySqlEvidenceVersionStore;
import com.proofflow.business.investigation.InvestigationStore;
import com.proofflow.business.investigation.MySqlInvestigationStore;
import com.proofflow.business.job.MySqlJobStore;
import com.proofflow.business.review.ReviewStore.Decision;
import com.proofflow.business.review.ReviewStore.Rejected;
import com.proofflow.business.review.ReviewStore.Rejection;
import com.proofflow.business.review.ReviewStore.Status;
import com.proofflow.business.review.ReviewStore.Submission;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReviewStoreTest {
    private static final Instant NOW = Instant.parse("2026-12-10T00:00:00Z");
    private final String tenant = "review-" + UUID.randomUUID();
    private final UUID caseId = UUID.randomUUID();
    private CloseableDatabaseService database;
    private InvestigationStore runs;
    private ReviewStore reviews;

    @BeforeEach
    void setUp() throws Exception {
        database = TestDatabaseServices.repositoryTestDatabase();
        database.insert("case_records", DbParams.of("tenant_id", tenant).uuidBytes("case_id", caseId)
            .add("title", "Review fixture").add("status", "OPEN").add("version", 1L));
        runs = new MySqlInvestigationStore(database, new MySqlJobStore(database),
            new MySqlEvidenceVersionStore(database), new ObjectMapper());
        reviews = new MySqlReviewStore(database);
    }

    @AfterEach
    void closeDatabase() {
        if (database != null) {
            database.close();
        }
    }

    @Test
    void recordsActorAndValidatesBothVersions() {
        UUID runId = publishReport();
        var pending = reviews.find(tenant, caseId, runId).orElseThrow();
        assertThat(pending.status()).isEqualTo(Status.PENDING);
        assertThat(pending.version()).isEqualTo(1);
        assertThatThrownBy(() -> decide(runId, 2, 1, Decision.APPROVED))
            .isInstanceOfSatisfying(Rejected.class, rejected -> assertThat(rejected.reason())
                .isEqualTo(Rejection.VERSION_CONFLICT));

        var decided = reviews.decide(tenant, caseId, runId, "reviewer-1",
            new Submission(1, 1, Decision.APPROVED, "Checked the report"), NOW);
        assertThat(decided.version()).isEqualTo(2);
        assertThat(decided.reviewedBy()).isEqualTo("reviewer-1");
        assertThat(decided.reviewedAt()).isEqualTo(NOW);
        assertThat(decided.note()).isEqualTo("Checked the report");
        assertThat(reviews.find(tenant, caseId, runId)).contains(decided);
        assertThat(reviews.find("different-tenant", caseId, runId)).isEmpty();
        assertThatThrownBy(() -> decide(runId, 1, 2, Decision.CHANGES_REQUESTED))
            .isInstanceOfSatisfying(Rejected.class, rejected -> assertThat(rejected.reason())
                .isEqualTo(Rejection.REVIEW_ALREADY_DECIDED));
    }

    @Test
    void requiresAReportAndTheMatchingCase() {
        UUID runId = runs.start(tenant, caseId, UUID.randomUUID(), NOW).orElseThrow().id();
        assertThat(reviews.find(tenant, caseId, runId)).isEmpty();
        assertThatThrownBy(() -> decide(runId, 1, 1, Decision.APPROVED))
            .isInstanceOfSatisfying(Rejected.class, rejected -> assertThat(rejected.reason())
                .isEqualTo(Rejection.REPORT_NOT_READY));
        assertThatThrownBy(() -> reviews.decide(tenant, UUID.randomUUID(), runId, "reviewer-1",
            new Submission(1, 1, Decision.APPROVED, null), NOW))
            .isInstanceOfSatisfying(Rejected.class, rejected -> assertThat(rejected.reason())
                .isEqualTo(Rejection.RUN_NOT_FOUND));
    }

    @Test
    void concurrentDecisionsKeepExactlyOneAuditRecord() throws Exception {
        UUID runId = publishReport();
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var approval = workers.submit(() -> {
                start.await();
                return tryDecide(runId, Decision.APPROVED);
            });
            var changes = workers.submit(() -> {
                start.await();
                return tryDecide(runId, Decision.CHANGES_REQUESTED);
            });
            start.countDown();
            assertThat(approval.get(5, TimeUnit.SECONDS)).isNotEqualTo(changes.get(5, TimeUnit.SECONDS));
        }
        assertThat(reviews.find(tenant, caseId, runId).orElseThrow().version()).isEqualTo(2);
    }

    private boolean tryDecide(UUID runId, Decision decision) {
        try {
            decide(runId, 1, 1, decision);
            return true;
        } catch (Rejected rejected) {
            assertThat(rejected.reason()).isEqualTo(Rejection.VERSION_CONFLICT);
            return false;
        }
    }

    private void decide(UUID runId, long reportVersion, long expectedVersion, Decision decision) {
        reviews.decide(tenant, caseId, runId, "reviewer-1",
            new Submission(reportVersion, expectedVersion, decision, null), NOW);
    }

    private UUID publishReport() {
        UUID runId = runs.start(tenant, caseId, UUID.randomUUID(), NOW).orElseThrow().id();
        assertThat(runs.markRunning(tenant, caseId, runId)).isTrue();
        assertThat(runs.publish(tenant, caseId,
            new InvestigationStore.Report(runId, 1, List.of(), List.of(), List.of()))).isTrue();
        return runId;
    }
}
