package com.proofflow.business.cases;

/** Signals that the staff account store could not be reached or read. */
public final class StaffAccountStoreException extends RuntimeException {
    StaffAccountStoreException(String message, Throwable cause) {
        super(message, cause);
    }
}
