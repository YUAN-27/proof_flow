package com.proofflow.business.db;

import java.util.List;
import java.util.Optional;

/** Core SQL execution operations without exposing JDBC or Spring types. */
public interface DatabaseOperations {
    <T> Optional<T> queryOne(String sql, DbParams params, DbRowMapper<T> mapper);

    <T> List<T> queryList(String sql, DbParams params, DbRowMapper<T> mapper);

    int update(String sql, DbParams params);

    void insert(String table, DbParams columns);

    boolean insertIgnoreDuplicate(String table, DbParams columns);
}
