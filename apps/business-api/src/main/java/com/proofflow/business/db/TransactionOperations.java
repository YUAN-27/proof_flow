package com.proofflow.business.db;

/** Transactional SQL operations allowing explicit rollback signaling. */
public interface TransactionOperations extends DatabaseOperations {
    void markRollbackOnly();
}
