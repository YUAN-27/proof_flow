package com.proofflow.business.db;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/** Immutable, insertion-ordered named parameter bag with standardized JDBC encodings. */
public final class DbParams {
    private static final Pattern PARAM_NAME = Pattern.compile("^[a-zA-Z][a-zA-Z0-9_]*$");

    private final Map<String, Object> values;

    private DbParams(Map<String, Object> values) {
        this.values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    public static DbParams empty() {
        return new DbParams(Map.of());
    }

    public static DbParams of(String name, Object value) {
        return empty().add(name, value);
    }

    public DbParams add(String name, Object value) {
        validateName(name);
        var next = new LinkedHashMap<>(values);
        next.put(name, value);
        return new DbParams(next);
    }

    public DbParams uuidBytes(String name, UUID value) {
        Objects.requireNonNull(value, name);
        byte[] bytes = ByteBuffer.allocate(16)
            .putLong(value.getMostSignificantBits())
            .putLong(value.getLeastSignificantBits())
            .array();
        return add(name, bytes);
    }

    public DbParams utcMicros(String name, Instant value) {
        Objects.requireNonNull(value, name);
        LocalDateTime utc = LocalDateTime.ofInstant(value.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
        return add(name, utc);
    }

    public DbParams utf8Bytes(String name, String value) {
        Objects.requireNonNull(value, name);
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
            throw new IllegalArgumentException(name + " must be valid UTF-8");
        }
        return add(name, value.getBytes(StandardCharsets.UTF_8));
    }

    public Map<String, Object> values() {
        return values;
    }

    private static void validateName(String name) {
        if (name == null || !PARAM_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid parameter name: " + name);
        }
    }
}
