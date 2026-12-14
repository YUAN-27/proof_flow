package com.proofflow.business.db;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** Test-only factory for creating H2-backed DatabaseService instances in MySQL compatibility mode. */
public final class TestDatabaseServices {
    private TestDatabaseServices() {}

    /** Uses MySQL when configured, or applies the project migrations in H2 MySQL mode. */
    public static CloseableDatabaseService repositoryTestDatabase() throws IOException {
        String mysqlUrl = System.getenv("PROOF_FLOW_TEST_MYSQL_URL");
        if (mysqlUrl != null && !mysqlUrl.isBlank()) {
            return DatabaseService.fromMySql(mysqlUrl, System.getenv("PROOF_FLOW_TEST_MYSQL_USER"),
                System.getenv("PROOF_FLOW_TEST_MYSQL_PASSWORD"));
        }

        var database = inMemoryMySqlMode();
        Path migrations = Path.of(System.getProperty("basedir", "."), "../../infra/mysql/migrations").normalize();
        try (var files = Files.list(migrations)) {
            for (Path migration : files.filter(path -> path.getFileName().toString().endsWith(".sql")).sorted().toList()) {
                String sql = Files.readString(migration)
                    .replace(" ENGINE = InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin", "");
                for (String command : sql.split(";")) {
                    if (!command.isBlank()) {
                        database.update(command, DbParams.empty());
                    }
                }
            }
            return database;
        } catch (IOException | RuntimeException error) {
            database.close();
            throw error;
        }
    }

    public static CloseableDatabaseService inMemoryMySqlMode() {
        var config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:test_" + UUID.randomUUID().toString().replace("-", "")
            + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        config.setUsername("sa");
        config.setPassword("");
        return new JdbcDatabaseService(new HikariDataSource(config), true);
    }
}
