package com.proofflow.business.cases;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** JDBC adapter for the MySQL staff account schema. Each call owns its connection. */
public final class MySqlStaffAccountRepository implements StaffAccountRepository {
    private static final int DUPLICATE_KEY = 1062;
    private static final int MAX_LISTED_ACCOUNTS = 1_000;
    private static final String COLUMNS = "username, password_hash, enabled, session_epoch, tenant_id, actor_id";

    private final DataSource dataSource;

    public MySqlStaffAccountRepository(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    @Override
    public Optional<StaffAccountRecord> find(String username) {
        requireUsername(username);
        try (var connection = openConnection();
             var statement = connection.prepareStatement("SELECT " + COLUMNS + " FROM staff_accounts WHERE username = ?")) {
            statement.setString(1, username);
            try (var rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(read(rows)) : Optional.empty();
            }
        } catch (SQLException error) {
            throw new StaffAccountStoreException("Could not read the staff account", error);
        }
    }

    @Override
    public List<StaffAccountRecord> list() {
        try (var connection = openConnection();
             var statement = connection.prepareStatement(
                 "SELECT " + COLUMNS + " FROM staff_accounts ORDER BY username LIMIT " + MAX_LISTED_ACCOUNTS);
             var rows = statement.executeQuery()) {
            var accounts = new ArrayList<StaffAccountRecord>();
            while (rows.next()) {
                accounts.add(read(rows));
            }
            return List.copyOf(accounts);
        } catch (SQLException error) {
            throw new StaffAccountStoreException("Could not list the staff accounts", error);
        }
    }

    @Override
    public void create(StaffAccountRecord account) {
        try (var connection = openConnection(); var statement = connection.prepareStatement("""
            INSERT INTO staff_accounts (username, password_hash, tenant_id, actor_id, enabled, session_epoch)
            VALUES (?, ?, ?, ?, ?, ?)
            """)) {
            statement.setString(1, account.username());
            statement.setString(2, account.passwordHash());
            statement.setString(3, account.tenantId());
            statement.setString(4, account.actorId());
            statement.setBoolean(5, account.enabled());
            statement.setInt(6, account.sessionEpoch());
            statement.executeUpdate();
        } catch (SQLException error) {
            if (error.getErrorCode() == DUPLICATE_KEY && "23000".equals(error.getSQLState())) {
                throw new DuplicateStaffAccount("Staff account already exists: " + account.username());
            }
            throw new StaffAccountStoreException("Could not create the staff account", error);
        }
    }

    @Override
    public void setEnabled(String username, boolean enabled) {
        requireUsername(username);
        // Disabling revokes existing sessions by moving the epoch; enabling leaves it alone.
        update("UPDATE staff_accounts SET enabled = ?, session_epoch = session_epoch + ? WHERE username = ?",
            statement -> {
                statement.setBoolean(1, enabled);
                statement.setInt(2, enabled ? 0 : 1);
                statement.setString(3, username);
            }, username);
    }

    @Override
    public void resetPassword(String username, String passwordHash) {
        requireUsername(username);
        update("UPDATE staff_accounts SET password_hash = ?, session_epoch = session_epoch + 1 WHERE username = ?",
            statement -> {
                statement.setString(1, passwordHash);
                statement.setString(2, username);
            }, username);
    }

    @Override
    public void revokeSessions(String username) {
        requireUsername(username);
        update("UPDATE staff_accounts SET session_epoch = session_epoch + 1 WHERE username = ?",
            statement -> statement.setString(1, username), username);
    }

    @Override
    public void verifyReady() {
        try (var connection = openConnection(); var statement = connection.createStatement()) {
            statement.execute("SELECT 1 FROM staff_accounts LIMIT 0");
        } catch (SQLException error) {
            throw new StaffAccountStoreException(
                "Could not open the staff account store. Check the connection and V003/V004 migrations.", error);
        }
    }

    private void update(String sql, StatementBinder binder, String username) {
        try (var connection = openConnection(); var statement = connection.prepareStatement(sql)) {
            binder.bind(statement);
            if (statement.executeUpdate() == 0) {
                throw new UnknownStaffAccount(username);
            }
        } catch (SQLException error) {
            throw new StaffAccountStoreException("Could not update the staff account", error);
        }
    }

    private Connection openConnection() {
        try {
            return dataSource.getConnection();
        } catch (SQLException error) {
            throw new StaffAccountStoreException("Could not open the staff account store", error);
        }
    }

    private static StaffAccountRecord read(java.sql.ResultSet rows) throws SQLException {
        return new StaffAccountRecord(rows.getString("username"), rows.getString("password_hash"),
            rows.getBoolean("enabled"), rows.getInt("session_epoch"), rows.getString("tenant_id"),
            rows.getString("actor_id"));
    }

    private static void requireUsername(String username) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("username must not be blank");
        }
    }

    @FunctionalInterface
    private interface StatementBinder {
        void bind(PreparedStatement statement) throws SQLException;
    }
}
