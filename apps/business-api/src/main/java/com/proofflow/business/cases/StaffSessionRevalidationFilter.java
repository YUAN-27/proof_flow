package com.proofflow.business.cases;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Optional;

/**
 * Re-checks the signed-in staff account on every authenticated request.
 *
 * A session stays valid only while the account still exists, is enabled, and keeps the session epoch
 * it signed in with. Disabling an account, resetting its password, or revoking its sessions bumps
 * that epoch in the database, so the next request ends the session with 401.
 */
final class StaffSessionRevalidationFilter extends OncePerRequestFilter {
    private final StaffAccountRepository accounts;

    StaffSessionRevalidationFilter(StaffAccountRepository accounts) {
        this.accounts = accounts;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        // Runs before RequestCacheAwareFilter, so read the context directly instead of the principal wrapper.
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof StaffAccount staff) {
            Optional<StaffAccountRepository.StaffAccountRecord> current;
            try {
                current = accounts.find(staff.getUsername());
            } catch (StaffAccountStoreException unavailable) {
                response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                return;
            }
            if (current.isEmpty() || !current.get().enabled()
                || current.get().sessionEpoch() != staff.sessionEpoch()) {
                var session = request.getSession(false);
                if (session != null) {
                    session.invalidate();
                }
                SecurityContextHolder.clearContext();
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
