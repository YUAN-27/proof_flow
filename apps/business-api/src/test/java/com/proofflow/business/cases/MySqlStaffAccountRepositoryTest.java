package com.proofflow.business.cases;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import javax.sql.DataSource;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "PROOF_FLOW_TEST_MYSQL_URL", matches = "jdbc:mysql:.+")
class MySqlStaffAccountRepositoryTest {
    private final MySqlStaffAccountRepository accounts = new MySqlStaffAccountRepository(dataSource());

    @Test
    void verifiesTheStaffSchemaIsReady() {
        accounts.verifyReady();
    }

    @Test
    void createsReadsAndListsAnAccount() {
        var username = unique("intake");
        var account = new StaffAccountRepository.StaffAccountRecord(username, "$2a$04$hash", true, 0,
            unique("tenant"), unique("actor"));

        accounts.create(account);

        assertThat(accounts.find(username)).contains(account);
        assertThat(accounts.list()).contains(account);
    }

    @Test
    void rejectsDuplicateUsernamesAndDuplicateActors() {
        var username = unique("intake");
        var tenant = unique("tenant");
        var actor = unique("actor");
        accounts.create(new StaffAccountRepository.StaffAccountRecord(username, "$2a$04$hash", true, 0, tenant, actor));

        assertThatThrownBy(() -> accounts.create(new StaffAccountRepository.StaffAccountRecord(
            username, "$2a$04$other", true, 0, unique("tenant"), unique("actor"))))
            .isInstanceOf(DuplicateStaffAccount.class);
        assertThatThrownBy(() -> accounts.create(new StaffAccountRepository.StaffAccountRecord(
            unique("intake"), "$2a$04$other", true, 0, tenant, actor)))
            .isInstanceOf(DuplicateStaffAccount.class);
    }

    @Test
    void disablesTheAccountAndBumpsTheEpochOnlyWhenRevoking() {
        var username = unique("intake");
        accounts.create(new StaffAccountRepository.StaffAccountRecord(username, "$2a$04$hash", true, 0,
            unique("tenant"), unique("actor")));

        accounts.setEnabled(username, false);
        var disabled = accounts.find(username).orElseThrow();
        assertThat(disabled.enabled()).isFalse();
        assertThat(disabled.sessionEpoch()).isEqualTo(1);

        accounts.setEnabled(username, true);
        var enabled = accounts.find(username).orElseThrow();
        assertThat(enabled.enabled()).isTrue();
        assertThat(enabled.sessionEpoch()).isEqualTo(1);
    }

    @Test
    void replacesTheHashAndBumpsTheEpochOnPasswordReset() {
        var username = unique("intake");
        accounts.create(new StaffAccountRepository.StaffAccountRecord(username, "$2a$04$hash", true, 3,
            unique("tenant"), unique("actor")));

        accounts.resetPassword(username, "$2a$04$rotated");

        var rotated = accounts.find(username).orElseThrow();
        assertThat(rotated.passwordHash()).isEqualTo("$2a$04$rotated");
        assertThat(rotated.sessionEpoch()).isEqualTo(4);
    }

    @Test
    void bumpsTheEpochOnExplicitRevocationAndReportsUnknownAccounts() {
        var username = unique("intake");
        accounts.create(new StaffAccountRepository.StaffAccountRecord(username, "$2a$04$hash", true, 5,
            unique("tenant"), unique("actor")));

        accounts.revokeSessions(username);
        assertThat(accounts.find(username).orElseThrow().sessionEpoch()).isEqualTo(6);

        var missing = unique("ghost");
        assertThatThrownBy(() -> accounts.setEnabled(missing, false)).isInstanceOf(UnknownStaffAccount.class);
        assertThatThrownBy(() -> accounts.resetPassword(missing, "$2a$04$other")).isInstanceOf(UnknownStaffAccount.class);
        assertThatThrownBy(() -> accounts.revokeSessions(missing)).isInstanceOf(UnknownStaffAccount.class);
    }

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
    }

    private static DataSource dataSource() {
        try {
            Class<?> type = Class.forName("com.mysql.cj.jdbc.MysqlDataSource");
            var dataSource = (DataSource) type.getConstructor().newInstance();
            type.getMethod("setURL", String.class).invoke(dataSource, System.getenv("PROOF_FLOW_TEST_MYSQL_URL"));
            type.getMethod("setUser", String.class).invoke(dataSource, System.getenv("PROOF_FLOW_TEST_MYSQL_USER"));
            type.getMethod("setPassword", String.class).invoke(dataSource, System.getenv("PROOF_FLOW_TEST_MYSQL_PASSWORD"));
            return dataSource;
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Add MySQL Connector/J to the test classpath", error);
        }
    }
}
