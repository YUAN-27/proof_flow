package com.proofflow.business.cases;

import com.proofflow.business.cases.StaffAccountRepository.StaffAccountRecord;
import com.proofflow.business.db.CloseableDatabaseService;
import com.proofflow.business.db.DatabaseAccessException;
import com.proofflow.business.db.DatabaseService;
import com.proofflow.business.db.DbParams;
import com.proofflow.business.db.TestDatabaseServices;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MySqlStaffAccountRepositoryUnitTest {
    private CloseableDatabaseService db;
    private MySqlStaffAccountRepository repository;

    @BeforeEach
    void setUp() {
        db = TestDatabaseServices.inMemoryMySqlMode();
        db.update("""
            CREATE TABLE staff_accounts (
                username VARCHAR(64) NOT NULL,
                password_hash CHAR(60) NOT NULL,
                tenant_id VARCHAR(191) NOT NULL,
                actor_id VARCHAR(191) NOT NULL,
                enabled BOOLEAN NOT NULL DEFAULT TRUE,
                session_epoch INT NOT NULL DEFAULT 0,
                PRIMARY KEY (username),
                UNIQUE KEY uq_staff_actor (tenant_id, actor_id)
            )
            """, DbParams.empty());
        repository = new MySqlStaffAccountRepository(db);
    }

    @AfterEach
    void tearDown() {
        if (db != null) {
            db.close();
        }
    }

    @Test
    void verifiesSchemaCreatesReadsListsAndRejectsDuplicates() {
        repository.verifyReady();

        var first = new StaffAccountRecord("intake", "$2a$04$hash", true, 0, "tenant-a", "actor-1");
        repository.create(first);

        assertThat(repository.find("intake")).contains(first);
        assertThat(repository.list()).containsExactly(first);

        assertThatThrownBy(() -> repository.create(
            new StaffAccountRecord("intake", "$2a$04$other", true, 0, "tenant-b", "actor-2")))
            .isInstanceOf(DuplicateStaffAccount.class);
        assertThatThrownBy(() -> repository.create(
            new StaffAccountRecord("other", "$2a$04$other", true, 0, "tenant-a", "actor-1")))
            .isInstanceOf(DuplicateStaffAccount.class);
    }

    @Test
    void updatesEnabledPasswordAndSessionEpochAndReportsUnknownAccounts() {
        repository.create(new StaffAccountRecord("intake", "$2a$04$hash", true, 2, "tenant-a", "actor-1"));

        repository.setEnabled("intake", false);
        assertThat(repository.find("intake")).get().satisfies(record -> {
            assertThat(record.enabled()).isFalse();
            assertThat(record.sessionEpoch()).isEqualTo(3);
        });

        repository.setEnabled("intake", true);
        assertThat(repository.find("intake")).get().satisfies(record -> {
            assertThat(record.enabled()).isTrue();
            assertThat(record.sessionEpoch()).isEqualTo(3);
        });

        repository.resetPassword("intake", "$2a$04$rotated");
        assertThat(repository.find("intake")).get().satisfies(record -> {
            assertThat(record.passwordHash()).isEqualTo("$2a$04$rotated");
            assertThat(record.sessionEpoch()).isEqualTo(4);
        });

        repository.revokeSessions("intake");
        assertThat(repository.find("intake").orElseThrow().sessionEpoch()).isEqualTo(5);

        String missing = "ghost-" + UUID.randomUUID();
        assertThatThrownBy(() -> repository.setEnabled(missing, false)).isInstanceOf(UnknownStaffAccount.class);
        assertThatThrownBy(() -> repository.resetPassword(missing, "$2a$04$x")).isInstanceOf(UnknownStaffAccount.class);
        assertThatThrownBy(() -> repository.revokeSessions(missing)).isInstanceOf(UnknownStaffAccount.class);
    }

    @Test
    void translatesDatabaseFailuresToStaffAccountStoreExceptionWithSqlCause() {
        DatabaseService failing = mock(DatabaseService.class);
        var sqlError = new SQLException("db down", "08001", 2003);
        when(failing.queryOne(anyString(), any(), any())).thenThrow(new DatabaseAccessException("boom", sqlError));

        var failingRepo = new MySqlStaffAccountRepository(failing);
        assertThatThrownBy(() -> failingRepo.find("intake"))
            .isInstanceOf(StaffAccountStoreException.class)
            .hasCause(sqlError);
    }
}
