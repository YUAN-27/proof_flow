package com.proofflow.business.db;

/** Maps a single database row without exposing checked SQL exceptions. */
@FunctionalInterface
public interface DbRowMapper<T> {
    T map(DbRow row);
}
