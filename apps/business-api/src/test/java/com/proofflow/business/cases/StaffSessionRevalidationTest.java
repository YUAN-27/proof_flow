package com.proofflow.business.cases;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies the PF-002 acceptance point: operations on a staff account act on sessions that are
 * already signed in, not only on future logins.
 */
@AutoConfigureMockMvc
@SpringBootTest(properties = {
    "proofflow.staff.enabled=true",
    "PROOFFLOW_STAFF_ADMIN_TOKEN=" + StaffAccountAdminControllerTest.ADMIN_TOKEN
})
@Import(StaffSessionRevalidationTest.RevalidationAccounts.class)
class StaffSessionRevalidationTest {
    private static final String STAFF = "/api/v1/staff";
    private static final String CASES = "/api/v1/cases";
    private static final String ADMIN = StaffAccountAdminController.PATH;
    private static final String AUTHORIZATION = "Bearer " + StaffAccountAdminControllerTest.ADMIN_TOKEN;
    private static final String PASSWORD = "revalidation-fixture-password";
    private static final String NEW_PASSWORD = "revalidation-rotated-password";
    private static final String HASH = new BCryptPasswordEncoder(4).encode(PASSWORD);

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private StaffAccountRepository accounts;

    @BeforeEach
    void seedAccount() {
        var repository = (InMemoryStaffAccountRepository) accounts;
        repository.clear();
        repository.create(new StaffAccountRepository.StaffAccountRecord("intake", HASH, true, 0,
            "tenant-a", "staff-intake"));
    }

    @TestConfiguration
    static class RevalidationAccounts {
        @Bean
        StaffAccountRepository staffAccountRepository() {
            return new InMemoryStaffAccountRepository();
        }
    }

    @Test
    void disablingAnAccountEndsItsSessionAndBlocksLoginsUntilReenabled() throws Exception {
        var intake = login("intake", PASSWORD);

        mvc.perform(get(STAFF + "/me").session(intake.session())).andExpect(status().isOk());

        mvc.perform(patch(ADMIN + "/intake").header(HttpHeaders.AUTHORIZATION, AUTHORIZATION)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
            .andExpect(status().isOk());

        mvc.perform(get(CASES).session(intake.session())).andExpect(status().isUnauthorized());
        assertThatAnonymousLoginIsRejected("intake", PASSWORD);

        mvc.perform(patch(ADMIN + "/intake").header(HttpHeaders.AUTHORIZATION, AUTHORIZATION)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
            .andExpect(status().isOk());

        var reinstated = login("intake", PASSWORD);
        mvc.perform(get(STAFF + "/me").session(reinstated.session())).andExpect(status().isOk());
    }

    @Test
    void resettingThePasswordEndsItsSessionAndReplacesTheCredential() throws Exception {
        var intake = login("intake", PASSWORD);

        mvc.perform(post(ADMIN + "/intake/password").header(HttpHeaders.AUTHORIZATION, AUTHORIZATION)
                .contentType(MediaType.APPLICATION_JSON).content("{\"password\":\"" + NEW_PASSWORD + "\"}"))
            .andExpect(status().isNoContent());

        mvc.perform(get(STAFF + "/me").session(intake.session())).andExpect(status().isUnauthorized());
        assertThatAnonymousLoginIsRejected("intake", PASSWORD);

        var rotated = login("intake", NEW_PASSWORD);
        mvc.perform(get(STAFF + "/me").session(rotated.session())).andExpect(status().isOk());
    }

    @Test
    void revokingSessionsEndsEveryCurrentSession() throws Exception {
        var first = login("intake", PASSWORD);
        var second = login("intake", PASSWORD);
        mvc.perform(get(STAFF + "/me").session(second.session())).andExpect(status().isOk());

        mvc.perform(post(ADMIN + "/intake/sessions/revoke").header(HttpHeaders.AUTHORIZATION, AUTHORIZATION))
            .andExpect(status().isNoContent());

        mvc.perform(get(STAFF + "/me").session(first.session())).andExpect(status().isUnauthorized());

        var renewed = login("intake", PASSWORD);
        mvc.perform(get(STAFF + "/me").session(renewed.session())).andExpect(status().isOk());
    }

    @Test
    void keepsTheSessionValidAcrossRequestsWithoutASessionChange() throws Exception {
        var intake = login("intake", PASSWORD);

        mvc.perform(get(STAFF + "/me").session(intake.session())).andExpect(status().isOk());
        mvc.perform(get(CASES).session(intake.session())).andExpect(status().isOk());
        mvc.perform(get(STAFF + "/me").session(intake.session())).andExpect(status().isOk());
    }

    private void assertThatAnonymousLoginIsRejected(String username, String password) throws Exception {
        var anonymous = csrf(new MockHttpSession());
        mvc.perform(post(STAFF + "/login").session(anonymous.session()).header(anonymous.header(), anonymous.token())
                .param("username", username).param("password", password))
            .andExpect(status().isUnauthorized());
    }

    private CsrfSession login(String username, String password) throws Exception {
        var anonymous = csrf(new MockHttpSession());
        var login = mvc.perform(post(STAFF + "/login").session(anonymous.session())
                .header(anonymous.header(), anonymous.token())
                .param("username", username).param("password", password))
            .andExpect(status().isNoContent()).andReturn();
        return csrf((MockHttpSession) login.getRequest().getSession(false));
    }

    private CsrfSession csrf(MockHttpSession session) throws Exception {
        var response = mvc.perform(get(STAFF + "/csrf").session(session)).andExpect(status().isOk()).andReturn();
        var body = json.readTree(response.getResponse().getContentAsString());
        return new CsrfSession(session, body.get("headerName").asText(), body.get("token").asText());
    }

    private record CsrfSession(MockHttpSession session, String header, String token) {}
}
