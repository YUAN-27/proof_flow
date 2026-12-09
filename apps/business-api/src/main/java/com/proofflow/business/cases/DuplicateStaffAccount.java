package com.proofflow.business.cases;

/** Signals a staff account that reuses a username or a tenant/actor pair. */
public final class DuplicateStaffAccount extends RuntimeException {
    DuplicateStaffAccount(String message) {
        super(message);
    }
}
