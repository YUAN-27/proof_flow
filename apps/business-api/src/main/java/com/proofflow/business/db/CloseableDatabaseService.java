package com.proofflow.business.db;

/** Lifecycle-managed DatabaseService that closes its underlying connection pool on shutdown. */
public interface CloseableDatabaseService extends DatabaseService, AutoCloseable {
    @Override
    void close();
}
