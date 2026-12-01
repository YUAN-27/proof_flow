package com.proofflow.business.cases;

import com.proofflow.business.identity.ActorContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StaffSessionRevalidationFilterTest {
    private static final ActorContext ACTOR = new ActorContext("tenant-a", "staff-intake");

    private final InMemoryStaffAccountRepository accounts = new InMemoryStaffAccountRepository();
    private final MockHttpSession session = new MockHttpSession();
    private MockFilterChain chain;

    @BeforeEach
    void seedAccount() {
        accounts.create(new StaffAccountRepository.StaffAccountRecord("intake", "$2a$04$hash", true, 2,
            ACTOR.tenantId(), ACTOR.actorId()));
        chain = new MockFilterChain();
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void allowsTheSessionEpochTheAccountStillHolds() throws Exception {
        var response = run(new StaffAccount("intake", "$2a$04$hash", true, 2, ACTOR), filter(accounts));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(chain.getRequest()).isNotNull();
        assertThat(session.isInvalid()).isFalse();
    }

    @Test
    void revokesASessionLeftOverFromAnOlderEpoch() throws Exception {
        var response = run(new StaffAccount("intake", "$2a$04$hash", true, 1, ACTOR), filter(accounts));

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(chain.getRequest()).isNull();
        assertThat(session.isInvalid()).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void revokesTheSessionOfADisabledAccount() throws Exception {
        accounts.setEnabled("intake", false);

        var response = run(new StaffAccount("intake", "$2a$04$hash", true, 2, ACTOR), filter(accounts));

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void revokesTheSessionOfADeletedAccount() throws Exception {
        accounts.clear();

        var response = run(new StaffAccount("intake", "$2a$04$hash", true, 2, ACTOR), filter(accounts));

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void leavesAnonymousRequestsToTheDownstreamChain() throws Exception {
        var response = run(null, filter(accounts));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(chain.getRequest()).isNotNull();
        assertThat(session.isInvalid()).isFalse();
    }

    @Test
    void reportsAnUnavailableStoreInsteadOfTrustingTheSession() throws Exception {
        var unavailable = mock(StaffAccountRepository.class);
        when(unavailable.find("intake")).thenThrow(
            new StaffAccountStoreException("Could not read the staff account", new IllegalStateException("down")));

        var response = run(new StaffAccount("intake", "$2a$04$hash", true, 2, ACTOR), filter(unavailable));

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(chain.getRequest()).isNull();
        assertThat(session.isInvalid()).isFalse();
    }

    private MockHttpServletResponse run(StaffAccount staff, StaffSessionRevalidationFilter filter) throws Exception {
        if (staff != null) {
            SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(staff, staff.getPassword(), staff.getAuthorities()));
        }
        var request = new MockHttpServletRequest();
        request.setSession(session);
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    private static StaffSessionRevalidationFilter filter(StaffAccountRepository accounts) {
        return new StaffSessionRevalidationFilter(accounts);
    }
}
