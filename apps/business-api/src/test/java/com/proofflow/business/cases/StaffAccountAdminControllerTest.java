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
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@SpringBootTest(properties = {
    "proofflow.staff.enabled=true",
    "PROOFFLOW_STAFF_ADMIN_TOKEN=" + StaffAccountAdminControllerTest.ADMIN_TOKEN
})
@Import(StaffAccountAdminControllerTest.StaffAccounts.class)
class StaffAccountAdminControllerTest {
    static final String ADMIN_TOKEN = "staff-admin-" + "fixture-" + "token-0123456789abcdef";
    private static final String ADMIN = StaffAccountAdminController.PATH;
    private static final String AUTHORIZATION = "Bearer " + ADMIN_TOKEN;
    private static final String PASSWORD = "staff-admin-fixture-password";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private StaffAccountRepository accounts;

    @BeforeEach
    void resetAccounts() {
        ((InMemoryStaffAccountRepository) accounts).clear();
    }

    @TestConfiguration
    static class StaffAccounts {
        @Bean
        StaffAccountRepository staffAccountRepository() {
            return new InMemoryStaffAccountRepository();
        }
    }

    @Test
    void requiresTheAdminToken() throws Exception {
        mvc.perform(post(ADMIN).contentType(MediaType.APPLICATION_JSON).content(createBody("intake")))
            .andExpect(status().isUnauthorized());
        mvc.perform(get(ADMIN).header(HttpHeaders.AUTHORIZATION, "Bearer wrong-token-0123456789-abcdefghij"))
            .andExpect(status().isUnauthorized());
        mvc.perform(get(ADMIN).header(HttpHeaders.AUTHORIZATION, AUTHORIZATION)
                .header(HttpHeaders.COOKIE, "any=thing"))
            .andExpect(status().isOk());
    }

    @Test
    void createsAndListsAccountsWithoutPasswordMaterial() throws Exception {
        var created = mvc.perform(post(ADMIN).header(HttpHeaders.AUTHORIZATION, AUTHORIZATION)
                .contentType(MediaType.APPLICATION_JSON).content(createBody("intake")))
            .andExpect(status().isCreated())
            .andExpect(header().string(HttpHeaders.LOCATION, ADMIN + "/intake"))
            .andExpect(jsonPath("$.username").value("intake"))
            .andExpect(jsonPath("$.tenantId").value("tenant-a"))
            .andExpect(jsonPath("$.actorId").value("staff-intake"))
            .andExpect(jsonPath("$.enabled").value(true))
            .andExpect(jsonPath("$.sessionEpoch").value(0))
            .andReturn();

        assertThat(created.getResponse().getContentAsString()).doesNotContain("$2");

        mvc.perform(post(ADMIN).header(HttpHeaders.AUTHORIZATION, AUTHORIZATION)
                .contentType(MediaType.APPLICATION_JSON).content(createBody("review")))
            .andExpect(status().isCreated());

        var listed = mvc.perform(get(ADMIN).header(HttpHeaders.AUTHORIZATION, AUTHORIZATION))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].username").value("intake"))
            .andExpect(jsonPath("$[1].username").value("review"))
            .andReturn();

        assertThat(listed.getResponse().getContentAsString()).doesNotContain("$2");

        var stored = accounts.find("intake").orElseThrow();
        assertThat(new BCryptPasswordEncoder().matches(PASSWORD, stored.passwordHash())).isTrue();
    }

    @Test
    void rejectsDuplicateUsernamesAndDuplicateActors() throws Exception {
        mvc.perform(post(ADMIN).header(HttpHeaders.AUTHORIZATION, AUTHORIZATION)
                .contentType(MediaType.APPLICATION_JSON).content(createBody("intake")))
            .andExpect(status().isCreated());

        mvc.perform(post(ADMIN).header(HttpHeaders.AUTHORIZATION, AUTHORIZATION)
                .contentType(MediaType.APPLICATION_JSON).content(createBody("intake")))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("STAFF_ACCOUNT_EXISTS"));

        var sameActor = """
            {"username":"intake2","password":"%s","tenantId":"tenant-a","actorId":"staff-intake"}
            """.formatted(PASSWORD);
        mvc.perform(post(ADMIN).header(HttpHeaders.AUTHORIZATION, AUTHORIZATION)
                .contentType(MediaType.APPLICATION_JSON).content(sameActor))
            .andExpect(status().isConflict());
    }

    @Test
    void rejectsInvalidInput() throws Exception {
        for (String body : new String[]{
            """
            {"username":"Intake","password":"%s","tenantId":"tenant-a","actorId":"staff-intake"}
            """.formatted(PASSWORD),
            """
            {"username":"intake","password":"short","tenantId":"tenant-a","actorId":"staff-intake"}
            """,
            """
            {"username":"intake","password":"%s","tenantId":"tenant-a","actorId":"staff-intake"}
            """.formatted("x".repeat(73)),
            """
            {"username":"intake","password":"%s","tenantId":"  ","actorId":"staff-intake"}
            """.formatted(PASSWORD),
            """
            {"username":"intake","tenantId":"tenant-a","actorId":"staff-intake"}
            """
        }) {
            mvc.perform(post(ADMIN).header(HttpHeaders.AUTHORIZATION, AUTHORIZATION)
                    .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        }
    }

    @Test
    void disablesAndReenablesAnAccount() throws Exception {
        create("intake");

        mvc.perform(patch(ADMIN + "/intake").header(HttpHeaders.AUTHORIZATION, AUTHORIZATION)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.enabled").value(false))
            .andExpect(jsonPath("$.sessionEpoch").value(1));

        mvc.perform(patch(ADMIN + "/intake").header(HttpHeaders.AUTHORIZATION, AUTHORIZATION)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.enabled").value(true))
            .andExpect(jsonPath("$.sessionEpoch").value(1));

        mvc.perform(patch(ADMIN + "/ghost").header(HttpHeaders.AUTHORIZATION, AUTHORIZATION)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
            .andExpect(status().isNotFound());

        mvc.perform(patch(ADMIN + "/intake").header(HttpHeaders.AUTHORIZATION, AUTHORIZATION)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":\"no\"}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void resetsThePasswordAndRevokesSessions() throws Exception {
        create("intake");

        mvc.perform(post(ADMIN + "/intake/password").header(HttpHeaders.AUTHORIZATION, AUTHORIZATION)
                .contentType(MediaType.APPLICATION_JSON).content("{\"password\":\"intake-password-2\"}"))
            .andExpect(status().isNoContent());
        var afterReset = accounts.find("intake").orElseThrow();
        assertThat(new BCryptPasswordEncoder().matches("intake-password-2", afterReset.passwordHash())).isTrue();
        assertThat(afterReset.sessionEpoch()).isEqualTo(1);

        mvc.perform(post(ADMIN + "/intake/sessions/revoke").header(HttpHeaders.AUTHORIZATION, AUTHORIZATION))
            .andExpect(status().isNoContent());
        assertThat(accounts.find("intake").orElseThrow().sessionEpoch()).isEqualTo(2);

        mvc.perform(post(ADMIN + "/ghost/password").header(HttpHeaders.AUTHORIZATION, AUTHORIZATION)
                .contentType(MediaType.APPLICATION_JSON).content("{\"password\":\"intake-password-2\"}"))
            .andExpect(status().isNotFound());
        mvc.perform(post(ADMIN + "/ghost/sessions/revoke").header(HttpHeaders.AUTHORIZATION, AUTHORIZATION))
            .andExpect(status().isNotFound());
        mvc.perform(post(ADMIN + "/intake/password").header(HttpHeaders.AUTHORIZATION, AUTHORIZATION)
                .contentType(MediaType.APPLICATION_JSON).content("{\"password\":\"short\"}"))
            .andExpect(status().isBadRequest());
    }

    private void create(String username) throws Exception {
        mvc.perform(post(ADMIN).header(HttpHeaders.AUTHORIZATION, AUTHORIZATION)
                .contentType(MediaType.APPLICATION_JSON).content(createBody(username)))
            .andExpect(status().isCreated());
    }

    private static String createBody(String username) {
        return """
            {"username":"%s","password":"%s","tenantId":"tenant-a","actorId":"staff-%s"}
            """.formatted(username, PASSWORD, username);
    }
}
