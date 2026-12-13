package com.proofflow.business.cases;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;

@Configuration(proxyBeanMethods = false)
public class InvestigationWorkerSecurity {
    @Bean
    @Order(2)
    SecurityFilterChain workerSecurity(HttpSecurity http,
            @Value("${PROOFFLOW_WORKER_TOKEN:}") String token) throws Exception {
        return http.securityMatcher("/internal/v1/investigation-jobs/**", "/internal/v1/investigation-runs/**",
                "/internal/v1/ocr-jobs/**")
            .csrf(AbstractHttpConfigurer::disable)
            .requestCache(AbstractHttpConfigurer::disable)
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(r -> r.anyRequest().permitAll())
            .addFilterBefore(new StaffAdminTokenFilter(token, "PROOFFLOW_WORKER_TOKEN"), AuthorizationFilter.class)
            .build();
    }
}
