package com.proofflow.business.db;

import java.sql.SQLException;

/** Unchecked exception wrapping database failures while preserving the innermost SQLException cause. */
public class DatabaseAccessException extends RuntimeException {
    public DatabaseAccessException(String message, Throwable cause) {
        super(message, extractSqlCause(cause));
    }

    public Throwable rootDatabaseCause() {
        return getCause();
    }

    private static Throwable extractSqlCause(Throwable cause) {
        SQLException sql = null;
        for (Throwable current = cause; current != null; current = current.getCause()) {
            if (current instanceof SQLException found) {
                sql = found;
            }
        }
        return sql != null ? sql : cause;
    }
}
