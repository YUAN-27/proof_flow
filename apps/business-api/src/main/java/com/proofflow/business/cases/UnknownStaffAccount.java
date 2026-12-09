package com.proofflow.business.cases;

/** Signals an operation against a staff username that does not exist. */
public final class UnknownStaffAccount extends RuntimeException {
    UnknownStaffAccount(String username) {
        super("Unknown staff account: " + username);
    }
}
