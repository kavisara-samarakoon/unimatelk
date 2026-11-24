package com.unimatelk.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.WebUtils;

import java.io.IOException;

final class OidcSignedOutFilter extends OncePerRequestFilter {
    private final PathPatternRequestMatcher start = PathPatternRequestMatcher.withDefaults()
            .matcher("/oauth2/authorization/**");
    private final PathPatternRequestMatcher callback = PathPatternRequestMatcher.withDefaults()
            .matcher("/login/oauth2/code/**");
    private final AuthenticationTrustResolverImpl trust = new AuthenticationTrustResolverImpl();
    private final HttpSessionSecurityContextRepository sessions = new HttpSessionSecurityContextRepository();

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !start.matches(request) && !callback.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var session = request.getSession(false);
        if (session == null) {
            continueIfSignedOut(request, response, chain);
            return;
        }
        // Share the local login mutex through callback completion, including the context save.
        synchronized (WebUtils.getSessionMutex(session)) {
            continueIfSignedOut(request, response, chain);
        }
    }

    private void continueIfSignedOut(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (trust.isAuthenticated(SecurityContextHolder.getContext().getAuthentication())
                || trust.isAuthenticated(sessions.loadDeferredContext(request).get().getAuthentication())) {
            response.sendError(HttpServletResponse.SC_CONFLICT, "Sign out before signing in.");
        } else {
            chain.doFilter(request, response);
        }
    }
}
