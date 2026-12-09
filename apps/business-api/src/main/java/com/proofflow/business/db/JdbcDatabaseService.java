package com.proofflow.business.db;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Spring JDBC + Hikari-backed implementation of DatabaseService. */
final class JdbcDatabaseService implements CloseableDatabaseService {
    private static final int MYSQL_DUPLICATE_KEY = 1062;
    private static final Pattern IDENTIFIER = Pattern.compile("^[a-z][a-z0-9_]*$");

    private final DataSource dataSource;
    private final boolean closeDataSource;
    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    JdbcDatabaseService(DataSource dataSource, boolean closeDataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.closeDataSource = closeDataSource;
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    @Override
    public <T> Optional<T> queryOne(String sql, DbParams params, DbRowMapper<T> mapper) {
        List<T> rows = queryList(sql, params, mapper);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        if (rows.size() > 1) {
            throw new DatabaseAccessException("Expected at most one row, got " + rows.size(), null);
        }
        return Optional.of(rows.getFirst());
    }

    @Override
    public <T> List<T> queryList(String sql, DbParams params, DbRowMapper<T> mapper) {
        Objects.requireNonNull(sql, "sql");
        Objects.requireNonNull(params, "params");
        Objects.requireNonNull(mapper, "mapper");
        try {
            return List.copyOf(jdbc.query(sql, parameterSource(params), (rs, rowNum) -> mapper.map(new DbRow(rs))));
        } catch (DataAccessException error) {
            throw translate("Could not execute query", error);
        }
    }

    @Override
    public int update(String sql, DbParams params) {
        Objects.requireNonNull(sql, "sql");
        Objects.requireNonNull(params, "params");
        try {
            return jdbc.update(sql, parameterSource(params));
        } catch (DataAccessException error) {
            throw translate("Could not execute update", error);
        }
    }

    @Override
    public void insert(String table, DbParams columns) {
        String sql = buildInsertSql(table, columns);
        try {
            jdbc.update(sql, parameterSource(columns));
        } catch (DataAccessException error) {
            throw translate("Could not insert into " + table, error);
        }
    }

    @Override
    public boolean insertIgnoreDuplicate(String table, DbParams columns) {
        try {
            insert(table, columns);
            return true;
        } catch (DuplicateEntryException duplicate) {
            return false;
        }
    }

    @Override
    public <T> T inTransaction(Function<TransactionOperations, T> work) {
        Objects.requireNonNull(work, "work");
        try {
            return transactions.execute(status -> work.apply(new ScopedTransaction(status)));
        } catch (TransactionException error) {
            throw new DatabaseAccessException("Transaction execution failed", error);
        }
    }

    @Override
    public void verifyTableColumns(String table, List<String> columns) {
        validateIdentifier(table, "table");
        if (columns == null || columns.isEmpty()) {
            throw new IllegalArgumentException("columns must not be empty");
        }
        for (String column : columns) {
            validateIdentifier(column, "column");
        }
        String sql = "SELECT " + String.join(", ", columns) + " FROM " + table + " LIMIT 0";
        try {
            jdbc.query(sql, new MapSqlParameterSource(), rs -> null);
        } catch (DataAccessException error) {
            throw translate("Schema probe failed for table " + table, error);
        }
    }

    @Override
    public void close() {
        if (closeDataSource && dataSource instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception error) {
                throw new IllegalStateException("Could not close database connection pool", error);
            }
        }
    }

    private static String buildInsertSql(String table, DbParams columns) {
        validateIdentifier(table, "table");
        Objects.requireNonNull(columns, "columns");
        if (columns.values().isEmpty()) {
            throw new IllegalArgumentException("columns must not be empty");
        }
        for (String column : columns.values().keySet()) {
            validateIdentifier(column, "column");
        }
        String cols = String.join(", ", columns.values().keySet());
        String placeholders = columns.values().keySet().stream()
            .map(name -> ":" + name)
            .collect(Collectors.joining(", "));
        return "INSERT INTO " + table + " (" + cols + ") VALUES (" + placeholders + ")";
    }

    private static MapSqlParameterSource parameterSource(DbParams params) {
        return new MapSqlParameterSource(params.values());
    }

    private static void validateIdentifier(String value, String kind) {
        if (value == null || !IDENTIFIER.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid SQL " + kind + " identifier: " + value);
        }
    }

    private static DatabaseAccessException translate(String message, DataAccessException error) {
        if (isDuplicateKey(error)) {
            return new DuplicateEntryException(message, error);
        }
        return new DatabaseAccessException(message, error);
    }

    private static boolean isDuplicateKey(DataAccessException error) {
        if (error instanceof DuplicateKeyException) {
            return true;
        }
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof SQLException sql
                && sql.getErrorCode() == MYSQL_DUPLICATE_KEY
                && "23000".equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    private final class ScopedTransaction implements TransactionOperations {
        private final TransactionStatus status;

        private ScopedTransaction(TransactionStatus status) {
            this.status = status;
        }

        @Override
        public void markRollbackOnly() {
            status.setRollbackOnly();
        }

        @Override
        public <T> Optional<T> queryOne(String sql, DbParams params, DbRowMapper<T> mapper) {
            return JdbcDatabaseService.this.queryOne(sql, params, mapper);
        }

        @Override
        public <T> List<T> queryList(String sql, DbParams params, DbRowMapper<T> mapper) {
            return JdbcDatabaseService.this.queryList(sql, params, mapper);
        }

        @Override
        public int update(String sql, DbParams params) {
            return JdbcDatabaseService.this.update(sql, params);
        }

        @Override
        public void insert(String table, DbParams columns) {
            JdbcDatabaseService.this.insert(table, columns);
        }

        @Override
        public boolean insertIgnoreDuplicate(String table, DbParams columns) {
            return JdbcDatabaseService.this.insertIgnoreDuplicate(table, columns);
        }
    }
}
