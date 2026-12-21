package com.proofflow.business.evidence;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.proofflow.business.cases.CaseService;
import com.proofflow.business.cases.InvestigationWorkerSecurity;
import com.proofflow.business.cases.MySqlCaseRepository;
import com.proofflow.business.db.CloseableDatabaseService;
import com.proofflow.business.db.TestDatabaseServices;
import com.proofflow.business.investigation.*;
import com.proofflow.business.job.JobStore;
import com.proofflow.business.job.MySqlJobStore;
import com.proofflow.business.review.MySqlReviewStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.*;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static java.net.http.HttpRequest.BodyPublishers;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = OcrPipelineTest.Server.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"proofflow.cases.repository=mysql", "proofflow.evidence.persistence=true", "server.address=127.0.0.1"})
class OcrPipelineTest {
    private static final String TENANT = UUID.randomUUID().toString();
    private static final String STAFF = UUID.randomUUID().toString();
    private static final String WORKER = UUID.randomUUID().toString();
    private static final String OCR = "/internal/v1/ocr-jobs";

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @ComponentScan(basePackages = "com.proofflow.business", useDefaultFilters = false,
        includeFilters = @ComponentScan.Filter(type = FilterType.REGEX,
            pattern = ".*\\.(CaseHttpAuthentication|CaseController|StaffSecurityConfiguration|InvestigationWorkerController)"))
    @Import({InvestigationWorkerSecurity.class, MySqlCaseRepository.class, CaseService.class,
        CaseEvidenceController.class, OcrController.class, OcrJobs.class, MySqlJobStore.class,
        MySqlEvidenceVersionStore.class, MySqlInvestigationStore.class, InvestigationJobService.class,
        InvestigationController.class, MySqlReviewStore.class})
    static class Server {
        @Bean
        CloseableDatabaseService database() throws IOException {
            return TestDatabaseServices.repositoryTestDatabase();
        }

        @Bean
        EvidenceRepository attachments(CloseableDatabaseService database, JobStore jobs) {
            var objects = new ConcurrentHashMap<String, byte[]>();
            return new PersistentEvidenceRepository(new MySqlEvidenceMetadataRepository(database, jobs),
                new EvidenceObjectStore() {
                    public void put(String key, byte[] content) { objects.put(key, content); }
                    public byte[] read(String key, long size) { return objects.get(key); }
                });
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("PROOFFLOW_WORKER_TOKEN", () -> WORKER);
        registry.add("PROOFFLOW_WORKER_TENANT", () -> TENANT);
        registry.add("PROOFFLOW_CASES_TOKEN", () -> STAFF);
        registry.add("PROOFFLOW_CASES_TENANT_ID", () -> TENANT);
        registry.add("PROOFFLOW_CASES_ACTOR_ID", () -> "reviewer");
    }

    @LocalServerPort int port;
    @Autowired ObjectMapper mapper;
    private final HttpClient client = HttpClient.newHttpClient();

    private String url() { return "http://127.0.0.1:" + port; }

    private HttpRequest.Builder request(String path, String token) {
        return HttpRequest.newBuilder(URI.create(url() + path)).header("Authorization", "Bearer " + token);
    }

    private JsonNode send(HttpRequest.Builder request, int expected) throws Exception {
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(expected);
        return mapper.readTree(response.body());
    }

    private String create() throws Exception {
        var result = send(request("/api/v1/cases", STAFF).header("Content-Type", "application/json")
            .POST(BodyPublishers.ofString("{\"title\":\"核对序列号\"}")), 201);
        return "/api/v1/cases/" + result.get("id").asText();
    }

    private void upload(String path, String text) throws Exception {
        var png = new BufferedImage(1150, 160, BufferedImage.TYPE_INT_RGB);
        var graphics = png.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, 1150, 160);
        graphics.setColor(Color.BLACK);
        graphics.setFont(new Font("Microsoft YaHei", Font.PLAIN, 51));
        graphics.drawString(text, 20, 100);
        graphics.dispose();
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(png, "png", bytes);
        String boundary = UUID.randomUUID().toString();
        send(request(path + "/evidence", STAFF).header("Content-Type", "multipart/form-data; boundary=" + boundary)
            .POST(BodyPublishers.concat(BodyPublishers.ofString("--" + boundary +
                "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"proof.png\"\r\nContent-Type: image/png\r\n\r\n"),
                BodyPublishers.ofByteArray(bytes.toByteArray()), BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"))), 201);
    }

    @Test
    void waitsForEveryAttachmentAndRejectsStaleResults() throws Exception {
        var path = create();
        upload(path, "first");
        upload(path, "second");
        var runs = path + "/investigation-runs";
        var blocked = send(request(runs, STAFF).header("Idempotency-Key", UUID.randomUUID().toString())
            .POST(BodyPublishers.noBody()), 409);
        assertThat(blocked.get("code").asText()).isEqualTo("EXTRACTION_PENDING");
        send(request(OCR + "/claim", STAFF).POST(BodyPublishers.noBody()), 401);
        for (int index = 0; index < 2; index++) {
            var lease = send(request(OCR + "/claim", WORKER).POST(BodyPublishers.noBody()), 200);
            var job = OCR + "/" + lease.get("jobId").asText();
            send(request(job + "/content", WORKER).header("X-Job-Version", "99"), 409);
            var body = mapper.createObjectNode();
            body.set("jobVersion", lease.get("jobVersion"));
            body.set("evidenceVersionId", lease.get("evidenceVersionId"));
            if (index == 0) body.put("text", "订单序列号为 ZX802"); else body.putNull("text");
            var complete = request(job + "/complete", WORKER).header("Content-Type", "application/json")
                .POST(BodyPublishers.ofString(body.toString()));
            send(complete, 204);
            send(complete, 409);
            var items = send(request(runs, STAFF), 200).get("items");
            assertThat(items.size()).isEqualTo(index);
        }
        var statuses = send(request(path + "/evidence-extractions", STAFF), 200);
        assertThat(statuses.toString()).contains("SUCCEEDED", "FAILED");
        for (var status : statuses) {
            var extractionPath = path + "/evidence/" + status.get("evidenceId").asText() + "/extraction";
            if ("SUCCEEDED".equals(status.get("state").asText())) {
                var extraction = send(request(extractionPath, STAFF), 200);
                assertThat(extraction.get("text").asText()).isEqualTo("订单序列号为 ZX802");
                assertThat(extraction.get("version").asLong()).isEqualTo(1);
            } else {
                send(request(extractionPath, STAFF), 404);
            }
        }
        var claim = send(request("/internal/v1/investigation-jobs/claim", WORKER).POST(BodyPublishers.noBody()), 200);
        assertThat(claim.get("evidenceSetVersion").asLong()).isEqualTo(1);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PROOFFLOW_TEST_OCR_DIR", matches = ".+")
    void windowsOcrAndInvestigationWorkersDeliverAReviewableReport() throws Exception {
        String path = create();
        upload(path, "订单记录序列号为 ZX802");
        upload(path, "实收设备序列号为 ZX805");
        launch("PROOFFLOW_TEST_OCR_DIR", "proofflow_agent.ocr");
        launch("PROOFFLOW_TEST_OCR_DIR", "proofflow_agent.ocr");
        launch("PROOFFLOW_TEST_AGENT_DIR", "proofflow_agent.runtime.worker");
        String runs = path + "/investigation-runs";
        var items = send(request(runs, STAFF), 200).get("items");
        assertThat(items.size()).isOne();
        var run = items.get(0);
        assertThat(run.get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(run.get("evidenceSetVersion").asLong()).isEqualTo(2);
        String location = runs + "/" + run.get("id").asText();
        var report = send(request(location + "/report", STAFF), 200);
        assertThat(report.at("/trace/planner").asText()).isEqualTo("RULES");
        assertThat(report.at("/trace/reads").size()).isEqualTo(2);
        assertThat(report.get("claims").toString()).contains("ZX802", "ZX805", "序列号不一致");
        var citation = report.at("/claims/0/citations/0");
        String sourcePath = location + "/report/citations/" + citation.get("evidenceId").asText()
            + "/versions/" + citation.get("version").asLong() + "?reportVersion=" + report.get("version").asLong();
        var original = send(request(sourcePath, STAFF), 200);
        assertThat(original.get("text").asText().replace(" ", "")).contains("ZX802");
        decide(location, "CHANGES_REQUESTED");

        upload(path, "补充签收记录序列号为 ZX805");
        launch("PROOFFLOW_TEST_OCR_DIR", "proofflow_agent.ocr");
        launch("PROOFFLOW_TEST_AGENT_DIR", "proofflow_agent.runtime.worker");
        var updated = send(request(runs, STAFF), 200).get("items");
        assertThat(updated.size()).isEqualTo(2);
        assertThat(updated.get(0).get("evidenceSetVersion").asLong()).isEqualTo(3);
        assertThat(updated.get(1).get("id")).isEqualTo(run.get("id"));
        var next = send(request(runs + "/" + updated.get(0).get("id").asText() + "/report", STAFF), 200);
        assertThat(next.at("/trace/evidenceSetVersion").asLong()).isEqualTo(3);
        assertThat(next.at("/trace/reads").size()).isEqualTo(3);
        decide(runs + "/" + updated.get(0).get("id").asText(), "APPROVED");
        assertThat(send(request(sourcePath, STAFF), 200)).isEqualTo(original);
        assertThat(send(request(location + "/review", STAFF), 200).get("status").asText())
            .isEqualTo("CHANGES_REQUESTED");
    }

    private void decide(String location, String status) throws Exception {
        var report = send(request(location + "/report", STAFF), 200);
        var pending = send(request(location + "/review", STAFF), 200);
        assertThat(pending.get("status").asText()).isEqualTo("PENDING");
        var body = mapper.createObjectNode().put("decision", status);
        body.set("expectedVersion", pending.get("version"));
        body.set("reportVersion", report.get("version"));
        var decision = request(location + "/review", STAFF).header("Content-Type", "application/json")
            .PUT(BodyPublishers.ofString(body.toString()));
        send(decision, 200);
        send(decision, 409);
        var saved = send(request(location + "/review", STAFF), 200);
        assertThat(saved.get("reviewedBy").asText()).isEqualTo("reviewer");
        assertThat(saved.get("status").asText()).isEqualTo(status);
    }

    private void launch(String variable, String module) throws Exception {
        var directory = Path.of(System.getenv(variable));
        var command = new ProcessBuilder(directory.resolve(".venv/Scripts/python.exe").toString(),
            "-m", module, "--once").directory(directory.toFile()).inheritIO();
        command.environment().put("PROOFFLOW_BUSINESS_URL", url());
        command.environment().put("PROOFFLOW_WORKER_TOKEN", WORKER);
        command.environment().remove("PROOFFLOW_CHECKPOINT_DIR");
        var worker = command.start();
        try {
            assertThat(worker.waitFor(100, TimeUnit.SECONDS)).isTrue();
            assertThat(worker.exitValue()).isZero();
        } finally {
            if (worker.isAlive()) worker.destroyForcibly();
        }
    }
}
