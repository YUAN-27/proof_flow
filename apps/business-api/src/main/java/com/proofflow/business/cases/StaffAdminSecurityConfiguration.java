package com.proofflow.business.cases;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;

/**
 * Isolates the staff account administration API behind its own bearer token.
 *
 * Admin calls never use a staff session or CSRF token, and the chain only matches the admin paths so
 * the staff and legacy chains keep handling everything else.
 */
@Configuration(proxyBeanMethods = false)
class StaffAdminSecurityConfiguration {
    @Bean
    @Order(1)
    @ConditionalOnProperty(name = "proofflow.staff.enabled", havingValue = "true")
    SecurityFilterChain staffAdminSecurity(
        HttpSecurity http, @Value("${PROOFFLOW_STAFF_ADMIN_TOKEN:}") String adminToken
    ) throws Exception {
        return http.securityMatcher(StaffAccountAdminController.PATH, StaffAccountAdminController.PATH + "/**")
            .csrf(AbstractHttpConfigurer::disable)
            .requestCache(AbstractHttpConfigurer::disable)
            .logout(AbstractHttpConfigurer::disable)
            .formLogin(AbstractHttpConfigurer::disable)
            .httpBasic(AbstractHttpConfigurer::disable)
            .sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
            .addFilterBefore(new StaffAdminTokenFilter(adminToken), AuthorizationFilter.class)
            .build();
    }
}
