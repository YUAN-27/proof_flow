package com.proofflow.business.cases;

import com.proofflow.business.db.DatabaseAccessException;
import com.proofflow.business.evidence.EvidenceVersionStore;
import com.proofflow.business.identity.ActorContext;
import com.proofflow.business.investigation.InvestigationController;
import com.proofflow.business.investigation.InvestigationStore;
import com.proofflow.business.review.ReviewStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = InvestigationController.class, properties = {
    "proofflow.cases.repository=mysql",
    "PROOFFLOW_CASES_TOKEN=" + CaseControllerTest.FIXTURE_TOKEN,
    "PROOFFLOW_CASES_TENANT_ID=tenant-a",
    "PROOFFLOW_CASES_ACTOR_ID=reviewer"
})
@Import({CaseHttpAuthentication.class, StaffSecurityConfiguration.class})
class InvestigationControllerTest {
    private static final String AUTH = "Bearer " + CaseControllerTest.FIXTURE_TOKEN;
    private static final ActorContext ACTOR = new ActorContext("tenant-a", "reviewer");
    private static final UUID CASE = UUID.fromString("cb9d71c5-81da-41c5-905b-b8b868e6be65");
    private static final UUID RUN = UUID.fromString("7f3659dd-2b81-4411-8337-a738a7462c32");
    private static final UUID KEY = UUID.fromString("6be7aa31-7fd2-4e78-b604-7d9346bb3943");
    private static final Instant NOW = Instant.parse("2026-12-10T00:00:00Z");
    private static final String RUNS = "/api/v1/cases/" + CASE + "/investigation-runs";
    private static final InvestigationStore.Run QUEUED =
        new InvestigationStore.Run(RUN, CASE, 0, InvestigationStore.Status.QUEUED, NOW, null, null);

    @Autowired MockMvc mvc;
    @MockitoBean CaseService cases;
    @MockitoBean InvestigationStore runs;
    @MockitoBean ReviewStore reviews;
    @MockitoBean EvidenceVersionStore evidence;

    @Test
    void onlyReturnsTheVersionCitedByTheRequestedReport() throws Exception {
        var ref = new InvestigationStore.Citation(KEY, 2);
        var claim = new InvestigationStore.Claim("订单记录", List.of(ref));
        var path = RUNS + "/" + RUN + "/report/citations/" + KEY + "/versions/";
        when(runs.find(ACTOR.tenantId(), CASE, RUN)).thenReturn(Optional.of(
            new InvestigationStore.Run(RUN, CASE, 3, InvestigationStore.Status.SUCCEEDED, NOW, null, null)));
        when(runs.report(ACTOR.tenantId(), CASE, RUN)).thenReturn(Optional.of(
            new InvestigationStore.Report(RUN, 4, List.of(claim), List.of(), List.of())));
        mvc.perform(get(path + "2?reportVersion=4")).andExpect(status().isUnauthorized());
        mvc.perform(get(path + "2").header(HttpHeaders.AUTHORIZATION, AUTH))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get(path + "2?reportVersion=3").header(HttpHeaders.AUTHORIZATION, AUTH))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        mvc.perform(get(path + "1?reportVersion=4").header(HttpHeaders.AUTHORIZATION, AUTH))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("CITATION_NOT_FOUND"));
        mvc.perform(get(path.replace(CASE.toString(), UUID.randomUUID().toString()) + "2?reportVersion=4")
            .header(HttpHeaders.AUTHORIZATION, AUTH)).andExpect(status().isNotFound());
        verifyNoInteractions(evidence);

        var source = new EvidenceVersionStore.Reference(KEY, 2, UUID.randomUUID(), 3, "order.pdf");
        when(evidence.find(ACTOR.tenantId(), CASE, KEY, 2)).thenReturn(Optional.of(
            new EvidenceVersionStore.Version(source, "订单序列号 ZX123", NOW)));
        mvc.perform(get(path + "2?reportVersion=4").header(HttpHeaders.AUTHORIZATION, AUTH))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.filename").value("order.pdf")).andExpect(jsonPath("$.version").value(2))
            .andExpect(jsonPath("$.text").value("订单序列号 ZX123")).andExpect(jsonPath("$.revisionId").doesNotExist());
    }

    @Test
    void createsListsAndReadsARunWithTheCaseCredential() throws Exception {
        when(runs.start(eq(ACTOR.tenantId()), eq(CASE), eq(KEY), any())).thenReturn(Optional.of(QUEUED));
        when(cases.find(ACTOR, CASE)).thenReturn(Optional.of(
            new CaseService.CaseSnapshot(CASE, ACTOR.tenantId(), "Fixture", CaseService.Status.OPEN, 1)));
        when(runs.list(ACTOR.tenantId(), CASE, 25, 0)).thenReturn(new InvestigationStore.Page(List.of(QUEUED), false));
        when(runs.find(ACTOR.tenantId(), CASE, RUN)).thenReturn(Optional.of(QUEUED));

        mvc.perform(post(RUNS).header(HttpHeaders.AUTHORIZATION, AUTH).header("Idempotency-Key", KEY))
            .andExpect(status().isAccepted()).andExpect(header().string(HttpHeaders.LOCATION, RUNS + "/" + RUN))
            .andExpect(jsonPath("$.status").value("QUEUED")).andExpect(jsonPath("$.errorCode").doesNotExist());
        mvc.perform(get(RUNS).header(HttpHeaders.AUTHORIZATION, AUTH))
            .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(RUN.toString()))
            .andExpect(jsonPath("$.hasMore").value(false));
        mvc.perform(get(RUNS + "/" + RUN).header(HttpHeaders.AUTHORIZATION, AUTH))
            .andExpect(status().isOk()).andExpect(jsonPath("$.evidenceSetVersion").value(0));
    }

    @Test
    void returnsPublishedReportAndPendingReviewThenRecordsTheAuthenticatedActor() throws Exception {
        UUID evidenceId = UUID.randomUUID();
        when(runs.find(ACTOR.tenantId(), CASE, RUN)).thenReturn(Optional.of(QUEUED));
        when(runs.report(ACTOR.tenantId(), CASE, RUN)).thenReturn(Optional.of(new InvestigationStore.Report(
            RUN, 1, List.of(new InvestigationStore.Claim("Order SN123",
                List.of(new InvestigationStore.Citation(evidenceId, 1)))), List.of(), List.of())));
        when(reviews.find(ACTOR.tenantId(), CASE, RUN)).thenReturn(Optional.of(
            new ReviewStore.Review(RUN, 1, 1, ReviewStore.Status.PENDING, null, null, null)));
        var submission = new ReviewStore.Submission(1, 1, ReviewStore.Decision.APPROVED, null);
        when(reviews.decide(eq(ACTOR.tenantId()), eq(CASE), eq(RUN), eq(ACTOR.actorId()), eq(submission), any()))
            .thenReturn(new ReviewStore.Review(RUN, 1, 2, ReviewStore.Status.APPROVED, ACTOR.actorId(), NOW, null));

        mvc.perform(get(RUNS + "/" + RUN + "/report").header(HttpHeaders.AUTHORIZATION, AUTH))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.claims[0].citations[0].evidenceId").value(evidenceId.toString()));
        mvc.perform(get(RUNS + "/" + RUN + "/review").header(HttpHeaders.AUTHORIZATION, AUTH))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"))
            .andExpect(jsonPath("$.reviewedAt").doesNotExist());
        mvc.perform(put(RUNS + "/" + RUN + "/review").header(HttpHeaders.AUTHORIZATION, AUTH)
                .contentType(MediaType.APPLICATION_JSON).content("""
                    {"reportVersion":1,"expectedVersion":1,"decision":"APPROVED"}
                    """))
            .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(2))
            .andExpect(jsonPath("$.reviewedBy").value(ACTOR.actorId()));
        verify(reviews).decide(eq(ACTOR.tenantId()), eq(CASE), eq(RUN), eq(ACTOR.actorId()), eq(submission), any());
    }

    @Test
    void rejectsUnauthenticatedMalformedAndMissingRequests() throws Exception {
        mvc.perform(get(RUNS)).andExpect(status().isUnauthorized())
            .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"));
        mvc.perform(post(RUNS).header(HttpHeaders.AUTHORIZATION, AUTH))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get(RUNS + "/not-a-uuid").header(HttpHeaders.AUTHORIZATION, AUTH))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get(RUNS).header(HttpHeaders.AUTHORIZATION, AUTH))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("CASE_NOT_FOUND"));
        mvc.perform(get(RUNS + "/" + RUN).header(HttpHeaders.AUTHORIZATION, AUTH))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RUN_NOT_FOUND"));
        mvc.perform(put(RUNS + "/" + RUN + "/review").header(HttpHeaders.AUTHORIZATION, AUTH)
                .contentType(MediaType.APPLICATION_JSON).content("""
                    {"reportVersion":1,"expectedVersion":1,"decision":"APPROVED","actorId":"spoof"}
                    """))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void mapsReportReadinessReviewConflictAndBackendFailures() throws Exception {
        when(runs.find(ACTOR.tenantId(), CASE, RUN)).thenReturn(Optional.of(QUEUED));
        mvc.perform(get(RUNS + "/" + RUN + "/report").header(HttpHeaders.AUTHORIZATION, AUTH))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPORT_NOT_READY"));

        when(reviews.decide(eq(ACTOR.tenantId()), eq(CASE), eq(RUN), eq(ACTOR.actorId()), any(), any()))
            .thenThrow(new ReviewStore.Rejected(ReviewStore.Rejection.VERSION_CONFLICT));
        mvc.perform(put(RUNS + "/" + RUN + "/review").header(HttpHeaders.AUTHORIZATION, AUTH)
                .contentType(MediaType.APPLICATION_JSON).content("""
                    {"reportVersion":1,"expectedVersion":1,"decision":"APPROVED"}
                    """))
            .andExpect(status().isConflict()).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

        when(runs.find(ACTOR.tenantId(), CASE, RUN)).thenThrow(new DatabaseAccessException("test", null));
        mvc.perform(get(RUNS + "/" + RUN).header(HttpHeaders.AUTHORIZATION, AUTH))
            .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("STORAGE_UNAVAILABLE"));
    }
}
