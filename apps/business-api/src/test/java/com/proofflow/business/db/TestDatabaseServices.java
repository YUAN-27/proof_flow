package com.proofflow.business.db;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.util.UUID;

/** Test-only factory for creating H2-backed DatabaseService instances in MySQL compatibility mode. */
public final class TestDatabaseServices {
    private TestDatabaseServices() {}

    public static CloseableDatabaseService inMemoryMySqlMode() {
        var config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:test_" + UUID.randomUUID().toString().replace("-", "")
            + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        config.setUsername("sa");
        config.setPassword("");
        return new JdbcDatabaseService(new HikariDataSource(config), true);
    }
}
