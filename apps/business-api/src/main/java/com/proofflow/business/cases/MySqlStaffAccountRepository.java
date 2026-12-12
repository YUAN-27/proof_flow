package com.proofflow.business.cases;

import com.proofflow.business.db.DatabaseAccessException;
import com.proofflow.business.db.DatabaseService;
import com.proofflow.business.db.DbParams;
import com.proofflow.business.db.DbRow;
import com.proofflow.business.db.DuplicateEntryException;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** DatabaseService-backed adapter for the MySQL staff account schema. */
public final class MySqlStaffAccountRepository implements StaffAccountRepository {
    private static final int MAX_LISTED_ACCOUNTS = 1_000;
    private static final String COLUMNS = "username, password_hash, enabled, session_epoch, tenant_id, actor_id";

    private final DatabaseService db;

    public MySqlStaffAccountRepository(DatabaseService db) {
        this.db = Objects.requireNonNull(db, "db");
    }

    @Override
    public Optional<StaffAccountRecord> find(String username) {
        requireUsername(username);
        try {
            return db.queryOne(
                "SELECT " + COLUMNS + " FROM staff_accounts WHERE username = :username",
                DbParams.of("username", username),
                MySqlStaffAccountRepository::read
            );
        } catch (DatabaseAccessException error) {
            throw new StaffAccountStoreException("Could not read the staff account", causeOf(error));
        }
    }

    @Override
    public List<StaffAccountRecord> list() {
        try {
            return db.queryList(
                "SELECT " + COLUMNS + " FROM staff_accounts ORDER BY username LIMIT " + MAX_LISTED_ACCOUNTS,
                DbParams.empty(),
                MySqlStaffAccountRepository::read
            );
        } catch (DatabaseAccessException error) {
            throw new StaffAccountStoreException("Could not list the staff accounts", causeOf(error));
        }
    }

    @Override
    public void create(StaffAccountRecord account) {
        try {
            db.insert("staff_accounts", DbParams.of("username", account.username())
                .add("password_hash", account.passwordHash())
                .add("tenant_id", account.tenantId())
                .add("actor_id", account.actorId())
                .add("enabled", account.enabled())
                .add("session_epoch", account.sessionEpoch()));
        } catch (DuplicateEntryException duplicate) {
            throw new DuplicateStaffAccount("Staff account already exists: " + account.username());
        } catch (DatabaseAccessException error) {
            throw new StaffAccountStoreException("Could not create the staff account", causeOf(error));
        }
    }

    @Override
    public void setEnabled(String username, boolean enabled) {
        requireUsername(username);
        // Disabling revokes existing sessions by moving the epoch; enabling leaves it alone.
        update(
            "UPDATE staff_accounts SET enabled = :enabled, session_epoch = session_epoch + :delta WHERE username = :username",
            DbParams.of("enabled", enabled).add("delta", enabled ? 0 : 1).add("username", username),
            username
        );
    }

    @Override
    public void resetPassword(String username, String passwordHash) {
        requireUsername(username);
        update(
            "UPDATE staff_accounts SET password_hash = :passwordHash, session_epoch = session_epoch + 1 WHERE username = :username",
            DbParams.of("passwordHash", passwordHash).add("username", username),
            username
        );
    }

    @Override
    public void revokeSessions(String username) {
        requireUsername(username);
        update(
            "UPDATE staff_accounts SET session_epoch = session_epoch + 1 WHERE username = :username",
            DbParams.of("username", username),
            username
        );
    }

    @Override
    public void verifyReady() {
        try {
            db.verifyTableColumns("staff_accounts",
                List.of("username", "password_hash", "enabled", "session_epoch", "tenant_id", "actor_id"));
        } catch (DatabaseAccessException error) {
            throw new StaffAccountStoreException(
                "Could not open the staff account store. Check the connection and V003/V004 migrations.",
                causeOf(error)
            );
        }
    }

    private void update(String sql, DbParams params, String username) {
        try {
            if (db.update(sql, params) == 0) {
                throw new UnknownStaffAccount(username);
            }
        } catch (DatabaseAccessException error) {
            throw new StaffAccountStoreException("Could not update the staff account", causeOf(error));
        }
    }

    private static Throwable causeOf(DatabaseAccessException error) {
        return error.getCause() != null ? error.getCause() : error;
    }

    private static StaffAccountRecord read(DbRow row) {
        return new StaffAccountRecord(
            row.string("username"),
            row.string("password_hash"),
            row.bool("enabled"),
            row.intValue("session_epoch"),
            row.string("tenant_id"),
            row.string("actor_id")
        );
    }

    private static void requireUsername(String username) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("username must not be blank");
        }
    }
}
