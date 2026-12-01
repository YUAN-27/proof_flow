package com.proofflow.business.cases;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Compares bearer credentials in constant time. */
final class BearerToken {
    private static final String PREFIX = "Bearer ";

    private BearerToken() {
    }

    /** Returns true only when the header carries exactly the expected token. */
    static boolean matches(String authorization, byte[] expected) {
        if (authorization == null || expected.length == 0
            || !authorization.regionMatches(true, 0, PREFIX, 0, PREFIX.length())) {
            return false;
        }
        byte[] candidate = authorization.substring(PREFIX.length()).stripLeading()
            .getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, candidate);
    }
}
