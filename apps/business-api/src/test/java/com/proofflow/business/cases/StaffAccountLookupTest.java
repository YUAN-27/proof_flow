package com.proofflow.business.cases;

import com.proofflow.business.identity.ActorContext;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

import java.sql.SQLException;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class StaffAccountLookupTest {
    private final StaffAccountRepository accounts = mock(StaffAccountRepository.class);
    private final StaffAccountRepository.StaffAccountRecord intake =
        new StaffAccountRepository.StaffAccountRecord("intake", "$2a$04$hash", true, 7, "tenant-a", "staff-intake");

    @Test
    void verifiesTheStoreAndRejectsInvalidUsernamesWithoutReadingIt() {
        var users = new StaffSecurityConfiguration().staffUserDetailsService(accounts);

        assertThatThrownBy(() -> users.loadUserByUsername("Intake"))
            .isInstanceOf(UsernameNotFoundException.class);

        verify(accounts).verifyReady();
        verifyNoMoreInteractions(accounts);
    }

    @Test
    void reportsUnknownAccounts() {
        when(accounts.find("ghost")).thenReturn(Optional.empty());
        var users = new StaffSecurityConfiguration().staffUserDetailsService(accounts);

        assertThatThrownBy(() -> users.loadUserByUsername("ghost"))
            .isInstanceOf(UsernameNotFoundException.class);
    }

    @Test
    void surfacesStoreFailuresAsAuthenticationServiceFailures() {
        var failure = new StaffAccountStoreException("Could not read the staff account", new SQLException("down"));
        when(accounts.find("intake")).thenThrow(failure);
        var users = new StaffSecurityConfiguration().staffUserDetailsService(accounts);

        assertThatThrownBy(() -> users.loadUserByUsername("intake"))
            .isInstanceOf(InternalAuthenticationServiceException.class)
            .hasMessage("Could not read the staff account")
            .hasCause(failure);
    }

    @Test
    void mapsTheStoredAccountWithItsEpochAndActor() {
        when(accounts.find("intake")).thenReturn(Optional.of(intake));
        var users = new StaffSecurityConfiguration().staffUserDetailsService(accounts);

        var staff = (StaffAccount) users.loadUserByUsername("intake");

        assertThat(staff.getUsername()).isEqualTo("intake");
        assertThat(staff.getPassword()).isEqualTo("$2a$04$hash");
        assertThat(staff.isEnabled()).isTrue();
        assertThat(staff.sessionEpoch()).isEqualTo(7);
        assertThat(staff.actor()).isEqualTo(new ActorContext("tenant-a", "staff-intake"));
    }

    @Test
    void keepsDisabledAccountsLoadableButDisabled() {
        when(accounts.find("intake")).thenReturn(Optional.of(new StaffAccountRepository.StaffAccountRecord(
            "intake", "$2a$04$hash", false, 8, "tenant-a", "staff-intake")));
        var users = new StaffSecurityConfiguration().staffUserDetailsService(accounts);

        var staff = (StaffAccount) users.loadUserByUsername("intake");

        assertThat(staff.isEnabled()).isFalse();
        assertThat(staff.sessionEpoch()).isEqualTo(8);
    }
}
