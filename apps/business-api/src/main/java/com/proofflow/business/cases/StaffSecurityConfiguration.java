package com.proofflow.business.cases;

import com.proofflow.business.identity.ActorContext;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfFilter;

@Configuration(proxyBeanMethods = false)
class StaffSecurityConfiguration {
    static final String PATH = "/api/v1/staff";

    @Bean
    @ConditionalOnProperty(name = "proofflow.staff.enabled", havingValue = "false", matchIfMissing = true)
    SecurityFilterChain legacyCaseSecurity(HttpSecurity http) throws Exception {
        return http.csrf(AbstractHttpConfigurer::disable)
            .requestCache(AbstractHttpConfigurer::disable)
            .logout(AbstractHttpConfigurer::disable)
            .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
            .build();
    }

    @Bean
    @ConditionalOnProperty(name = "proofflow.staff.enabled", havingValue = "true")
    SecurityFilterChain staffSecurity(HttpSecurity http, UserDetailsService staffUserDetailsService,
                                      StaffAccountRepository staffAccounts) throws Exception {
        var provider = new DaoAuthenticationProvider(staffUserDetailsService);
        provider.setPasswordEncoder(new BCryptPasswordEncoder());
        return http.authenticationManager(new ProviderManager(provider))
            .requestCache(AbstractHttpConfigurer::disable)
            .authorizeHttpRequests(requests -> requests
                .requestMatchers(CaseController.PATH, CaseController.PATH + "/**", PATH + "/me").hasRole("STAFF")
                .anyRequest().permitAll())
            .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, error) -> response.setStatus(401)))
            .formLogin(login -> login.loginPage(PATH + "/login").loginProcessingUrl(PATH + "/login")
                .successHandler((request, response, auth) -> response.setStatus(204))
                .failureHandler((request, response, error) -> response.setStatus(401)))
            .logout(logout -> logout.logoutUrl(PATH + "/logout")
                .logoutSuccessHandler((request, response, auth) -> response.setStatus(204)))
            .addFilterBefore(new StaffSessionRevalidationFilter(staffAccounts), CsrfFilter.class)
            .build();
    }

    @Bean
    @ConditionalOnProperty(name = "proofflow.staff.enabled", havingValue = "true")
    UserDetailsService staffUserDetailsService(StaffAccountRepository accounts) {
        accounts.verifyReady();
        return username -> {
            if (!isValidStaffUsername(username)) {
                throw new UsernameNotFoundException("Unknown staff account");
            }
            var account = findAccount(accounts, username);
            return new StaffAccount(account.username(), account.passwordHash(), account.enabled(),
                account.sessionEpoch(), new ActorContext(account.tenantId(), account.actorId()));
        };
    }

    private static StaffAccountRepository.StaffAccountRecord findAccount(StaffAccountRepository accounts,
                                                                        String username) {
        try {
            return accounts.find(username).orElseThrow(() -> new UsernameNotFoundException("Unknown staff account"));
        } catch (StaffAccountStoreException error) {
            throw new InternalAuthenticationServiceException(error.getMessage(), error);
        }
    }

    private static boolean isValidStaffUsername(String username) {
        return username != null && username.matches("[a-z0-9][a-z0-9._-]{0,63}");
    }
}
