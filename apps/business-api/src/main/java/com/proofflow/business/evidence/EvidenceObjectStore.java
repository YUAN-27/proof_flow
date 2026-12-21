package com.proofflow.business.evidence;

import java.time.Instant;
import java.util.List;

interface EvidenceObjectStore {
    /** Stores bytes under a fresh key and returns only after storage acknowledges the write. */
    void put(String key, byte[] content);

    /** Reads exactly the expected number of bytes, failing for missing or inconsistent objects. */
    byte[] read(String key, long expectedSize);

    /** Lists stored objects under the given key prefix for orphan reconciliation. */
    default List<StoredObject> list(String prefix) {
        return List.of();
    }

    /** Deletes a single object key; callers must verify it is an unreferenced orphan first. */
    default void delete(String key) {
        throw new UnsupportedOperationException("Object deletion is not supported by this store");
    }

    record StoredObject(String key, Instant lastModified) {}
}
