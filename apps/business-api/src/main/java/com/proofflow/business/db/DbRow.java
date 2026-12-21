package com.proofflow.business.db;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.UUID;

/** Typed wrapper over a JDBC row so callers never touch ResultSet or SQLException. */
public final class DbRow {
    private final ResultSet rows;

    DbRow(ResultSet rows) {
        this.rows = Objects.requireNonNull(rows, "rows");
    }

    public String string(String column) {
        String value = nullableString(column);
        if (value == null) {
            throw new DatabaseAccessException("Unexpected NULL in column " + column, null);
        }
        return value;
    }

    public String nullableString(String column) {
        try {
            return rows.getString(column);
        } catch (SQLException error) {
            throw new DatabaseAccessException("Could not read column " + column, error);
        }
    }

    public long longValue(String column) {
        try {
            long value = rows.getLong(column);
            if (rows.wasNull()) {
                throw new DatabaseAccessException("Unexpected NULL in column " + column, null);
            }
            return value;
        } catch (SQLException error) {
            throw new DatabaseAccessException("Could not read column " + column, error);
        }
    }

    public int intValue(String column) {
        try {
            int value = rows.getInt(column);
            if (rows.wasNull()) {
                throw new DatabaseAccessException("Unexpected NULL in column " + column, null);
            }
            return value;
        } catch (SQLException error) {
            throw new DatabaseAccessException("Could not read column " + column, error);
        }
    }

    public boolean bool(String column) {
        try {
            boolean value = rows.getBoolean(column);
            if (rows.wasNull()) {
                throw new DatabaseAccessException("Unexpected NULL in column " + column, null);
            }
            return value;
        } catch (SQLException error) {
            throw new DatabaseAccessException("Could not read column " + column, error);
        }
    }

    public UUID uuidBytes(String column) {
        byte[] bytes = readBytes(column);
        if (bytes.length != 16) {
            throw new DatabaseAccessException("Expected 16 bytes for UUID column " + column + ", got " + bytes.length, null);
        }
        var buffer = ByteBuffer.wrap(bytes);
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    public Instant utcInstant(String column) {
        Instant value = nullableUtcInstant(column);
        if (value == null) {
            throw new DatabaseAccessException("Unexpected NULL in column " + column, null);
        }
        return value;
    }

    public Instant nullableUtcInstant(String column) {
        try {
            LocalDateTime value = rows.getObject(column, LocalDateTime.class);
            return value == null ? null : value.toInstant(ZoneOffset.UTC);
        } catch (SQLException error) {
            throw new DatabaseAccessException("Could not read column " + column, error);
        }
    }

    public String utf8String(String column) {
        return new String(readBytes(column), StandardCharsets.UTF_8);
    }

    private byte[] readBytes(String column) {
        try {
            byte[] bytes = rows.getBytes(column);
            if (bytes == null) {
                throw new DatabaseAccessException("Unexpected NULL in column " + column, null);
            }
            return bytes;
        } catch (SQLException error) {
            throw new DatabaseAccessException("Could not read column " + column, error);
        }
    }
}
