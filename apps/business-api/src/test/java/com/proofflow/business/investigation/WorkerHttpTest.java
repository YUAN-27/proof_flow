package com.proofflow.business.investigation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.proofflow.business.cases.InvestigationWorkerSecurity;
import com.proofflow.business.cases.MySqlCaseRepository;
import com.proofflow.business.db.CloseableDatabaseService;
import com.proofflow.business.db.DbParams;
import com.proofflow.business.db.TestDatabaseServices;
import com.proofflow.business.evidence.MySqlEvidenceVersionStore;
import com.proofflow.business.job.MySqlJobStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = WorkerHttpTest.Server.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"proofflow.cases.repository=mysql", "server.address=127.0.0.1"})
class WorkerHttpTest {
    private static final String TENANT = UUID.randomUUID().toString();
    private static final String TOKEN = UUID.randomUUID().toString();

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({InvestigationWorkerSecurity.class, InvestigationWorkerController.class, InvestigationJobService.class,
        MySqlCaseRepository.class, MySqlEvidenceVersionStore.class, MySqlInvestigationStore.class, MySqlJobStore.class})
    static class Server {
        @Bean
        CloseableDatabaseService database() throws IOException {
            return TestDatabaseServices.repositoryTestDatabase();
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("PROOFFLOW_WORKER_TOKEN", () -> TOKEN);
        registry.add("PROOFFLOW_WORKER_TENANT", () -> TENANT);
    }

    @LocalServerPort int port;
    @Autowired CloseableDatabaseService database;
    @Autowired InvestigationStore runs;
    @Autowired MySqlEvidenceVersionStore evidence;
    @Autowired ObjectMapper mapper;

    private String url() {
        return "http://127.0.0.1:" + port;
    }

    private UUID enqueue() {
        var id = UUID.randomUUID();
        database.insert("case_records", DbParams.of("tenant_id", TENANT).uuidBytes("case_id", id)
            .add("title", "核对序列号").add("status", "OPEN").add("version", 1L));
        return id;
    }

    @Test
    void onlyCurrentWorkerCanReadAndComplete() throws Exception {
        var id = enqueue();
        var run = runs.start(TENANT, id, UUID.randomUUID(), Instant.now()).orElseThrow();
        var client = HttpClient.newHttpClient();
        var handler = HttpResponse.BodyHandlers.ofString();
        var claim = HttpRequest.newBuilder(URI.create(url() + "/internal/v1/investigation-jobs/claim"))
            .POST(HttpRequest.BodyPublishers.noBody());
        assertThat(client.send(claim.build(), handler).statusCode()).isEqualTo(401);
        var lease = mapper.readValue(client.send(claim.header("Authorization", "Bearer " + TOKEN).build(), handler)
            .body(), InvestigationJobService.Lease.class);
        assertThat(lease.runId()).isEqualTo(run.id());
        assertThat(client.send(claim.build(), handler).statusCode()).isEqualTo(204);
        var renewal = new InvestigationWorkerController.Renewal(lease.jobVersion(), run.id());
        var renew = HttpRequest.newBuilder(URI.create(url() + "/internal/v1/investigation-jobs/"
                + lease.jobId() + "/renew")).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(renewal)));
        assertThat(client.send(renew.build(), handler).statusCode()).isEqualTo(401);
        renew.header("Authorization", "Bearer " + TOKEN);
        assertThat(client.send(renew.build(), handler).statusCode()).isEqualTo(204);
        var read = HttpRequest.newBuilder(URI.create(url() + "/internal/v1/investigation-runs/" + run.id() + "/case"))
            .header("Authorization", "Bearer " + TOKEN).header("X-Job-Id", lease.jobId().toString())
            .header("X-Job-Version", String.valueOf(lease.jobVersion())).build();
        var caseResponse = client.send(read, handler);
        assertThat(caseResponse.statusCode()).isEqualTo(200);
        assertThat(caseResponse.body()).doesNotContain("\"description\"");
        var invalidRevision = HttpRequest.newBuilder(URI.create(url() + "/internal/v1/investigation-runs/"
                + run.id() + "/evidence/" + UUID.randomUUID() + "/versions/0"))
            .header("Authorization", "Bearer " + TOKEN).header("X-Job-Id", lease.jobId().toString())
            .header("X-Job-Version", String.valueOf(lease.jobVersion())).build();
        assertThat(client.send(invalidRevision, handler).statusCode()).isEqualTo(400);
        var unmappedInternal = HttpRequest.newBuilder(URI.create(url() + "/internal/v1/unmapped")).build();
        assertThat(client.send(unmappedInternal, handler).statusCode()).isEqualTo(401);
        var trace = new InvestigationStore.Trace("RULES", 1, 0, 0, List.of());
        var progress = new InvestigationWorkerController.Progress(lease.jobVersion(), run.id(), trace);
        var update = HttpRequest.newBuilder(URI.create(url() + "/internal/v1/investigation-jobs/"
            + lease.jobId() + "/progress")).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(progress)));
        assertThat(client.send(update.build(), handler).statusCode()).isEqualTo(401);
        update.header("Authorization", "Bearer " + TOKEN);
        assertThat(client.send(update.build(), handler).statusCode()).isEqualTo(204);
        assertThat(runs.find(TENANT, id, run.id()).orElseThrow().progress()).isEqualTo(trace);
        var failure = new InvestigationWorkerController.Completion(lease.jobVersion(), run.id(), null,
            InvestigationStore.ErrorCode.TOOL_ERROR);
        var complete = HttpRequest.newBuilder(URI.create(url() + "/internal/v1/investigation-jobs/"
                + lease.jobId() + "/complete")).header("Authorization", "Bearer " + TOKEN)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(failure))).build();
        assertThat(client.send(complete, handler).statusCode()).isEqualTo(204);
        assertThat(client.send(complete, handler).statusCode()).isEqualTo(409);
        assertThat(client.send(update.build(), handler).statusCode()).isEqualTo(409);
        assertThat(runs.find(TENANT, id, run.id()).orElseThrow().progress()).isNull();
        assertThat(client.send(renew.build(), handler).statusCode()).isEqualTo(409);
        assertThat(client.send(read, handler).statusCode()).isEqualTo(409);
        assertThat(runs.find(TENANT, id, run.id()).orElseThrow().status()).isEqualTo(InvestigationStore.Status.FAILED);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PROOFFLOW_TEST_AGENT_DIR", matches = ".+")
    void pythonWorkerPublishesOnlyThePinnedRevision() throws Exception {
        var id = enqueue();
        var attachment = UUID.randomUUID();
        database.insert("case_evidence", DbParams.of("tenant_id", TENANT).uuidBytes("case_id", id)
            .uuidBytes("evidence_id", attachment).add("filename", "order.pdf").add("content_type", "application/pdf")
            .add("size_bytes", 16).utcMicros("uploaded_at", Instant.now()).add("uploaded_by", "fixture")
            .utf8Bytes("object_key", "case-evidence/" + attachment));
        evidence.publish(TENANT, id, attachment, UUID.randomUUID(), "订单序列号为 SN123。", Instant.now());
        var run = runs.start(TENANT, id, UUID.randomUUID(), Instant.now()).orElseThrow();
        evidence.publish(TENANT, id, attachment, UUID.randomUUID(), "订单序列号为 SN999。", Instant.now());

        var agent = Path.of(System.getenv("PROOFFLOW_TEST_AGENT_DIR"));
        var python = agent.resolve(System.getProperty("os.name").startsWith("Windows")
            ? ".venv/Scripts/python.exe" : ".venv/bin/python");
        var command = new ProcessBuilder(python.toString(), "-m", "proofflow_agent.runtime.worker", "--once")
            .directory(agent.toFile()).inheritIO();
        command.environment().put("PROOFFLOW_BUSINESS_URL", url());
        command.environment().put("PROOFFLOW_WORKER_TOKEN", TOKEN);
        var worker = command.start();
        try {
            assertThat(worker.waitFor(45, TimeUnit.SECONDS)).isTrue();
            assertThat(worker.exitValue()).isZero();
        } finally {
            if (worker.isAlive()) worker.destroyForcibly();
        }
        var report = runs.report(TENANT, id, run.id()).orElseThrow();
        assertThat(report.claims().getFirst().text()).contains("SN123");
        assertThat(report.claims().getFirst().citations()).containsExactly(new InvestigationStore.Citation(attachment, 1));
        assertThat(report.actions().getFirst().gapId()).isEqualTo("device-serial");
    }
}
