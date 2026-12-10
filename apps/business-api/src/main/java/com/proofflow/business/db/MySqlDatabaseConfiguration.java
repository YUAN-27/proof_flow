package com.proofflow.business.db;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Registers the encapsulated DatabaseService only when MySQL persistence is enabled. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "proofflow.cases.repository", havingValue = "mysql")
class MySqlDatabaseConfiguration {
    @Bean(destroyMethod = "close")
    CloseableDatabaseService databaseService(Environment environment) {
        return DatabaseService.fromMySql(
            environment.getRequiredProperty("proofflow.cases.mysql.url"),
            environment.getRequiredProperty("proofflow.cases.mysql.user"),
            environment.getRequiredProperty("proofflow.cases.mysql.password")
        );
    }
}
