package com.proofflow.business.db;

/** Thrown when an insert violates a primary or unique key constraint. */
public final class DuplicateEntryException extends DatabaseAccessException {
    public DuplicateEntryException(String message, Throwable cause) {
        super(message, cause);
    }
}
