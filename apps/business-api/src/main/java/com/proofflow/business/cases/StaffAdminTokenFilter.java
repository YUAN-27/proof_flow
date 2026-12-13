package com.proofflow.business.cases;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Guards the staff account administration API with a server-configured bearer token.
 *
 * An unset token disables the API instead of leaving it open.
 */
final class StaffAdminTokenFilter extends OncePerRequestFilter {
    private static final String TOKEN_PATTERN = "[A-Za-z0-9._~+/-]{32,}={0,2}";

    private final byte[] token;

    StaffAdminTokenFilter(String token) {
        this(token, "PROOFFLOW_STAFF_ADMIN_TOKEN");
    }

    StaffAdminTokenFilter(String token, String setting) {
        String configured = token == null ? "" : token.strip();
        if (!configured.isEmpty() && !configured.matches(TOKEN_PATTERN)) {
            throw new IllegalArgumentException(
                setting + " must contain at least 32 bearer-safe characters");
        }
        this.token = configured.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        if (!BearerToken.matches(request.getHeader(HttpHeaders.AUTHORIZATION), token)) {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        chain.doFilter(request, response);
    }
}
