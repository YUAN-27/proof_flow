package com.proofflow.business.db;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.UncategorizedSQLException;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DbCodecAndExceptionTest {
    @Test
    void encodesAndDecodesUuidAsBigEndian16Bytes() throws SQLException {
        UUID id = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
        DbParams params = DbParams.empty().uuidBytes("case_id", id);

        byte[] expected = ByteBuffer.allocate(16)
            .putLong(id.getMostSignificantBits())
            .putLong(id.getLeastSignificantBits())
            .array();
        assertThat((byte[]) params.values().get("case_id")).isEqualTo(expected);

        ResultSet rs = mock(ResultSet.class);
        when(rs.getBytes("case_id")).thenReturn(expected);
        assertThat(new DbRow(rs).uuidBytes("case_id")).isEqualTo(id);

        when(rs.getBytes("case_id")).thenReturn(new byte[15]);
        assertThatThrownBy(() -> new DbRow(rs).uuidBytes("case_id"))
            .isInstanceOf(DatabaseAccessException.class);
    }

    @Test
    void truncatesInstantToUtcMicrosecondsAndRestoresIt() throws SQLException {
        Instant raw = Instant.parse("2026-11-24T03:00:00.123456789Z");
        DbParams params = DbParams.empty().utcMicros("occurred_at", raw);

        LocalDateTime stored = (LocalDateTime) params.values().get("occurred_at");
        assertThat(stored).isEqualTo(LocalDateTime.of(2026, 11, 24, 3, 0, 0, 123_456_000));

        ResultSet rs = mock(ResultSet.class);
        when(rs.getObject("occurred_at", LocalDateTime.class)).thenReturn(stored);
        assertThat(new DbRow(rs).utcInstant("occurred_at"))
            .isEqualTo(Instant.parse("2026-11-24T03:00:00.123456Z"));
    }

    @Test
    void validatesParameterNamesAndUtf8Bytes() throws SQLException {
        assertThatThrownBy(() -> DbParams.of("1bad", "v")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DbParams.of("a b", "v")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DbParams.empty().utf8Bytes("object_key", "\uD800"))
            .isInstanceOf(IllegalArgumentException.class);

        byte[] raw = "evidence/凭证.pdf".getBytes(StandardCharsets.UTF_8);
        DbParams params = DbParams.empty().utf8Bytes("object_key", "evidence/凭证.pdf");
        assertThat((byte[]) params.values().get("object_key")).isEqualTo(raw);

        ResultSet rs = mock(ResultSet.class);
        when(rs.getBytes("object_key")).thenReturn(raw);
        assertThat(new DbRow(rs).utf8String("object_key")).isEqualTo("evidence/凭证.pdf");
    }

    @Test
    void rejectsUnexpectedNullOnRequiredRowColumns() throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("title")).thenReturn(null);
        when(rs.getLong("version")).thenReturn(0L);
        when(rs.getInt("session_epoch")).thenReturn(0);
        when(rs.getBoolean("enabled")).thenReturn(false);
        when(rs.wasNull()).thenReturn(true);

        DbRow row = new DbRow(rs);
        assertThat(row.nullableString("title")).isNull();
        assertThatThrownBy(() -> row.string("title")).isInstanceOf(DatabaseAccessException.class);
        assertThatThrownBy(() -> row.longValue("version")).isInstanceOf(DatabaseAccessException.class);
        assertThatThrownBy(() -> row.intValue("session_epoch")).isInstanceOf(DatabaseAccessException.class);
        assertThatThrownBy(() -> row.bool("enabled")).isInstanceOf(DatabaseAccessException.class);
    }

    @Test
    void surfacesInnermostSqlExceptionAsDirectCause() {
        SQLException sqlException = new SQLException("boom", "23000", 1062);
        UncategorizedSQLException springException = new UncategorizedSQLException("insert", "INSERT ...", sqlException);

        DatabaseAccessException exception = new DatabaseAccessException("Could not write row", springException);

        assertThat(exception.getCause()).isSameAs(sqlException);
        assertThat(exception.rootDatabaseCause()).isSameAs(sqlException);
    }
}
