package com.proofflow.business.cases;

import com.proofflow.business.db.DatabaseAccessException;
import com.proofflow.business.db.DatabaseService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "proofflow.cases.repository", havingValue = "mysql")
class MySqlCaseConfiguration {
    @Bean
    CaseRepository mySqlCaseRepository(DatabaseService database) {
        try {
            database.verifyTableColumns("case_records",
                List.of("tenant_id", "case_id", "title", "status", "version", "description"));
            database.verifyTableColumns("case_audit_entries",
                List.of("tenant_id", "case_id", "version", "actor_id", "operation", "occurred_at", "previous_status", "status"));
        } catch (DatabaseAccessException error) {
            throw new IllegalStateException(
                "Could not open the MySQL case repository. Check the connection and the V001 and V005 migrations.",
                error.getCause() != null ? error.getCause() : error
            );
        }
        return new MySqlCaseRepository(database);
    }

    @Bean
    StaffAccountRepository staffAccountRepository(DatabaseService database) {
        return new MySqlStaffAccountRepository(database);
    }
}
