package com.proofflow.business.cases;

import com.proofflow.business.identity.ActorContext;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.userdetails.User;

/** The signed-in staff account, carrying the session epoch it authenticated with. */
final class StaffAccount extends User {
    private final ActorContext actor;
    private final int sessionEpoch;

    StaffAccount(String username, String passwordHash, boolean enabled, int sessionEpoch, ActorContext actor) {
        super(username, passwordHash, enabled, true, true, true, AuthorityUtils.createAuthorityList("ROLE_STAFF"));
        this.actor = actor;
        this.sessionEpoch = sessionEpoch;
    }

    ActorContext actor() {
        return actor;
    }

    int sessionEpoch() {
        return sessionEpoch;
    }
}
