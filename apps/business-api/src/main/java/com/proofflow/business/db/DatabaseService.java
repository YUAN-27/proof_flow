package com.proofflow.business.db;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/** High-level database execution service with pooled connections, transactions, and schema probes. */
public interface DatabaseService extends DatabaseOperations {
    <T> T inTransaction(Function<TransactionOperations, T> work);

    void verifyTableColumns(String table, List<String> columns);

    static CloseableDatabaseService fromMySql(String url, String user, String password) {
        if (url == null || !url.startsWith("jdbc:mysql://")) {
            throw new IllegalArgumentException("MySQL JDBC URL must start with jdbc:mysql://");
        }
        var config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(Objects.requireNonNull(user, "user"));
        config.setPassword(Objects.requireNonNull(password, "password"));
        config.setDriverClassName("com.mysql.cj.jdbc.Driver");
        config.setMaximumPoolSize(10);
        config.setConnectionTimeout(5_000L);
        config.setInitializationFailTimeout(-1L);
        config.setPoolName("proofflow-mysql");
        return new JdbcDatabaseService(new HikariDataSource(config), true);
    }
}
