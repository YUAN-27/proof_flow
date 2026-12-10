package com.proofflow.business.db;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.annotation.UserConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JdbcDatabaseServiceTest {
    private HikariDataSource h2;
    private CloseableDatabaseService db;

    @BeforeEach
    void setUp() {
        var config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:db_" + UUID.randomUUID().toString().replace("-", "")
            + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        config.setUsername("sa");
        config.setPassword("");
        h2 = new HikariDataSource(config);
        db = new JdbcDatabaseService(h2, true);
        db.update("""
            CREATE TABLE sample_items (
                tenant_id VARCHAR(64) NOT NULL,
                item_id BINARY(16) NOT NULL,
                title VARCHAR(128) NOT NULL,
                created_at DATETIME(6) NOT NULL,
                PRIMARY KEY (tenant_id, item_id)
            )
            """, DbParams.empty());
    }

    @AfterEach
    void tearDown() {
        if (db != null) {
            db.close();
        }
    }

    @Test
    void insertsQueriesAndUpdatesWithNamedParametersAndBinaryUuid() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-09T01:02:03.123456789Z");

        db.insert("sample_items", DbParams.of("tenant_id", "t1")
            .uuidBytes("item_id", first)
            .add("title", "alpha")
            .utcMicros("created_at", now));
        db.insert("sample_items", DbParams.of("tenant_id", "t1")
            .uuidBytes("item_id", second)
            .add("title", "beta")
            .utcMicros("created_at", now.plusSeconds(1)));

        var one = db.queryOne(
            "SELECT item_id, title, created_at FROM sample_items WHERE tenant_id = :tenantId AND item_id = :itemId",
            DbParams.of("tenantId", "t1").uuidBytes("itemId", first),
            JdbcDatabaseServiceTest::readItem);
        assertThat(one).isPresent();
        assertThat(one.get().id()).isEqualTo(first);
        assertThat(one.get().title()).isEqualTo("alpha");
        assertThat(one.get().createdAt()).isEqualTo(Instant.parse("2026-12-09T01:02:03.123456Z"));

        assertThat(db.queryOne(
            "SELECT title FROM sample_items WHERE tenant_id = :tenantId AND item_id = :itemId",
            DbParams.of("tenantId", "missing").uuidBytes("itemId", first),
            row -> row.string("title"))).isEmpty();

        assertThatThrownBy(() -> db.queryOne(
            "SELECT title FROM sample_items WHERE tenant_id = :tenantId",
            DbParams.of("tenantId", "t1"),
            row -> row.string("title"))).isInstanceOf(DatabaseAccessException.class);

        int updated = db.update(
            "UPDATE sample_items SET title = :title WHERE tenant_id = :tenantId AND item_id = :itemId",
            DbParams.of("title", "alpha-2").add("tenantId", "t1").uuidBytes("itemId", first));
        assertThat(updated).isEqualTo(1);

        List<String> titles = db.queryList(
            "SELECT title FROM sample_items WHERE tenant_id = :tenantId ORDER BY created_at",
            DbParams.of("tenantId", "t1"),
            row -> row.string("title"));
        assertThat(titles).containsExactly("alpha-2", "beta");
    }

    @Test
    void distinguishesInsertAndInsertIgnoreDuplicateOnUniqueConstraint() throws SQLException {
        UUID id = UUID.randomUUID();
        DbParams row = DbParams.of("tenant_id", "t1")
            .uuidBytes("item_id", id)
            .add("title", "once")
            .utcMicros("created_at", Instant.now());

        assertThat(db.insertIgnoreDuplicate("sample_items", row)).isTrue();
        assertThat(db.insertIgnoreDuplicate("sample_items", row)).isFalse();
        assertThatThrownBy(() -> db.insert("sample_items", row)).isInstanceOf(DuplicateEntryException.class);

        DataSource mockSource = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        PreparedStatement stmt = mock(PreparedStatement.class);
        when(mockSource.getConnection()).thenReturn(conn);
        when(conn.prepareStatement(anyString())).thenReturn(stmt);
        when(stmt.executeUpdate()).thenThrow(new SQLException("Duplicate entry", "23000", 1062));

        try (var mockDb = new JdbcDatabaseService(mockSource, false)) {
            assertThat(mockDb.insertIgnoreDuplicate("sample_items", DbParams.of("title", "x"))).isFalse();
            assertThatThrownBy(() -> mockDb.insert("sample_items", DbParams.of("title", "x")))
                .isInstanceOf(DuplicateEntryException.class)
                .hasCauseInstanceOf(SQLException.class);
        }
    }

    @Test
    void commitsAndRollsBackTransactionsProperly() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        Instant now = Instant.now();

        assertThatThrownBy(() -> db.inTransaction(tx -> {
            tx.insert("sample_items", DbParams.of("tenant_id", "t1")
                .uuidBytes("item_id", first)
                .add("title", "rolled-back")
                .utcMicros("created_at", now));
            throw new IllegalStateException("abort");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(db.queryList("SELECT title FROM sample_items", DbParams.empty(), row -> row.string("title")))
            .isEmpty();

        boolean result = db.inTransaction(tx -> {
            tx.insert("sample_items", DbParams.of("tenant_id", "t1")
                .uuidBytes("item_id", first)
                .add("title", "marked-rollback")
                .utcMicros("created_at", now));
            tx.markRollbackOnly();
            return false;
        });
        assertThat(result).isFalse();
        assertThat(db.queryList("SELECT title FROM sample_items", DbParams.empty(), row -> row.string("title")))
            .isEmpty();

        db.inTransaction(tx -> {
            tx.insert("sample_items", DbParams.of("tenant_id", "t1")
                .uuidBytes("item_id", second)
                .add("title", "committed")
                .utcMicros("created_at", now));
            return true;
        });
        assertThat(db.queryList("SELECT title FROM sample_items", DbParams.empty(), row -> row.string("title")))
            .containsExactly("committed");
    }

    @Test
    void wrapsTransactionBeginAndNestedRollbackFailuresInDatabaseAccessException() throws SQLException {
        DataSource brokenSource = mock(DataSource.class);
        when(brokenSource.getConnection()).thenThrow(new SQLException("connect failed", "08001", 2003));
        try (var brokenDb = new JdbcDatabaseService(brokenSource, false)) {
            assertThatThrownBy(() -> brokenDb.inTransaction(tx -> true))
                .isInstanceOf(DatabaseAccessException.class)
                .hasCauseInstanceOf(SQLException.class);
        }

        assertThatThrownBy(() -> db.inTransaction(outer -> {
            db.inTransaction(inner -> {
                inner.markRollbackOnly();
                return false;
            });
            return true;
        })).isInstanceOf(DatabaseAccessException.class);
    }

    @Test
    void verifiesTableColumnsAndRejectsInvalidIdentifiers() {
        db.verifyTableColumns("sample_items", List.of("tenant_id", "item_id", "title", "created_at"));
        assertThatThrownBy(() -> db.verifyTableColumns("sample_items", List.of("missing_col")))
            .isInstanceOf(DatabaseAccessException.class);
        assertThatThrownBy(() -> db.verifyTableColumns("sample_items; DROP TABLE sample_items", List.of("title")))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> db.verifyTableColumns("sample_items", List.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> db.insert("BadTable", DbParams.of("title", "x")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void buildsPooledMySqlServiceWithoutExposingDataSourceBean() {
        assertThatThrownBy(() -> DatabaseService.fromMySql("jdbc:postgresql://localhost/db", "u", "p"))
            .isInstanceOf(IllegalArgumentException.class);

        try (var mysqlDb = DatabaseService.fromMySql("jdbc:mysql://127.0.0.1:3306/proofflow", "user", "pass")) {
            assertThat(mysqlDb).isNotNull();
        }

        new ApplicationContextRunner()
            .withConfiguration(UserConfigurations.of(MySqlDatabaseConfiguration.class))
            .withPropertyValues(
                "proofflow.cases.repository=mysql",
                "proofflow.cases.mysql.url=jdbc:mysql://127.0.0.1:3306/proofflow",
                "proofflow.cases.mysql.user=user",
                "proofflow.cases.mysql.password=pass"
            )
            .run(context -> {
                assertThat(context).hasSingleBean(DatabaseService.class);
                assertThat(context).doesNotHaveBean(DataSource.class);
            });
    }

    private record ItemView(UUID id, String title, Instant createdAt) {}

    private static ItemView readItem(DbRow row) {
        return new ItemView(row.uuidBytes("item_id"), row.string("title"), row.utcInstant("created_at"));
    }
}
