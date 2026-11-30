package com.proofflow.business.cases;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class StaffAccountLookupTest {
    private final DataSource dataSource = mock(DataSource.class);
    private UserDetailsService users;

    @BeforeEach
    void startAccountService() throws SQLException {
        var startupConnection = mock(Connection.class);
        when(dataSource.getConnection()).thenReturn(startupConnection);
        when(startupConnection.createStatement()).thenReturn(mock(Statement.class));
        users = new StaffSecurityConfiguration().staffUserDetailsService(dataSource);
    }

    @Test
    void rejectsInvalidUsernameBeforeOpeningLookupConnection() throws SQLException {
        assertThatThrownBy(() -> users.loadUserByUsername("Intake"))
            .isInstanceOf(UsernameNotFoundException.class);

        verify(dataSource).getConnection();
        verifyNoMoreInteractions(dataSource);
    }

    @Test
    void identifiesConnectionFailure() throws SQLException {
        var failure = new SQLException("connection unavailable");
        when(dataSource.getConnection()).thenThrow(failure);

        assertThatThrownBy(() -> users.loadUserByUsername("intake"))
            .isInstanceOf(InternalAuthenticationServiceException.class)
            .hasMessage("Could not open database connection for staff account lookup")
            .hasCause(failure);
    }

    @Test
    void identifiesQueryFailureAndClosesResources() throws SQLException {
        var connection = mock(Connection.class);
        var statement = mock(PreparedStatement.class);
        var failure = new SQLException("query failed");
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenThrow(failure);

        assertThatThrownBy(() -> users.loadUserByUsername("intake"))
            .isInstanceOf(InternalAuthenticationServiceException.class)
            .hasMessage("Staff account lookup failed")
            .hasCause(failure);
        verify(statement).close();
        verify(connection).close();
    }
}
