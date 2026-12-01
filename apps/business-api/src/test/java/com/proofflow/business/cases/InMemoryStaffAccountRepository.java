package com.proofflow.business.cases;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** In-memory staff account store for tests that do not need MySQL. */
final class InMemoryStaffAccountRepository implements StaffAccountRepository {
    private final Map<String, StaffAccountRecord> accounts = new LinkedHashMap<>();

    @Override
    public synchronized Optional<StaffAccountRecord> find(String username) {
        return Optional.ofNullable(accounts.get(username));
    }

    @Override
    public synchronized List<StaffAccountRecord> list() {
        return accounts.values().stream()
            .sorted(Comparator.comparing(StaffAccountRecord::username))
            .toList();
    }

    @Override
    public synchronized void create(StaffAccountRecord account) {
        if (accounts.containsKey(account.username())) {
            throw new DuplicateStaffAccount("Staff account already exists: " + account.username());
        }
        boolean actorTaken = accounts.values().stream().anyMatch(existing ->
            existing.tenantId().equals(account.tenantId()) && existing.actorId().equals(account.actorId()));
        if (actorTaken) {
            throw new DuplicateStaffAccount("Staff actor already exists: " + account.tenantId() + "/" + account.actorId());
        }
        accounts.put(account.username(), account);
    }

    @Override
    public synchronized void setEnabled(String username, boolean enabled) {
        var current = requireAccount(username);
        accounts.put(username, new StaffAccountRecord(username, current.passwordHash(), enabled,
            enabled ? current.sessionEpoch() : current.sessionEpoch() + 1, current.tenantId(), current.actorId()));
    }

    @Override
    public synchronized void resetPassword(String username, String passwordHash) {
        var current = requireAccount(username);
        accounts.put(username, new StaffAccountRecord(username, passwordHash, current.enabled(),
            current.sessionEpoch() + 1, current.tenantId(), current.actorId()));
    }

    @Override
    public synchronized void revokeSessions(String username) {
        var current = requireAccount(username);
        accounts.put(username, new StaffAccountRecord(username, current.passwordHash(), current.enabled(),
            current.sessionEpoch() + 1, current.tenantId(), current.actorId()));
    }

    @Override
    public void verifyReady() {
    }

    /** Removes every account so a shared Spring context starts each test from a known state. */
    synchronized void clear() {
        accounts.clear();
    }

    private StaffAccountRecord requireAccount(String username) {
        var current = accounts.get(username);
        if (current == null) {
            throw new UnknownStaffAccount(username);
        }
        return current;
    }
}
