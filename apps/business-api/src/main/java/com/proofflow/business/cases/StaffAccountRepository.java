package com.proofflow.business.cases;

import java.util.List;
import java.util.Optional;

/** Persistence contract for staff accounts and the epoch used to revoke their sessions. */
public interface StaffAccountRepository {
    /** Reads one account, or empty when no account has that username. */
    Optional<StaffAccountRecord> find(String username);

    /** Lists every account ordered by username, without password material in logs or responses. */
    List<StaffAccountRecord> list();

    /** Inserts a new enabled account. Rejects a duplicate username or a duplicate tenant/actor pair. */
    void create(StaffAccountRecord account);

    /** Sets the enabled flag. Disabling also bumps the session epoch so sessions cannot revive. */
    void setEnabled(String username, boolean enabled);

    /** Replaces the password hash and bumps the session epoch, revoking every existing session. */
    void resetPassword(String username, String passwordHash);

    /** Bumps the session epoch, revoking every existing session. */
    void revokeSessions(String username);

    /** Fails fast when the backing store is not ready for staff authentication. */
    void verifyReady();

    record StaffAccountRecord(String username, String passwordHash, boolean enabled, int sessionEpoch,
                              String tenantId, String actorId) {}
}
