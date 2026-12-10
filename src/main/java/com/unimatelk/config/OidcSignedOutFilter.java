package com.unimatelk.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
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
    private final PathPatternRequestMatcher googleStart = PathPatternRequestMatcher.withDefaults()
            .matcher(HttpMethod.GET, GoogleOidcFlow.START);
    private final PathPatternRequestMatcher googleCallback = PathPatternRequestMatcher.withDefaults()
            .matcher(HttpMethod.GET, GoogleOidcFlow.CALLBACK);
    private final AuthenticationTrustResolverImpl trust = new AuthenticationTrustResolverImpl();
    private final HttpSessionSecurityContextRepository sessions = new HttpSessionSecurityContextRepository();
    private final boolean enforcing;
    private final boolean googleAvailable;

    OidcSignedOutFilter(boolean enforcing, boolean googleAvailable) {
        this.enforcing = enforcing;
        this.googleAvailable = googleAvailable;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !start.matches(request) && !callback.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        boolean startsGoogle = googleStart.matches(request);
        if (enforcing && !startsGoogle && !googleCallback.matches(request)) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        if (enforcing && !googleAvailable) {
            GoogleOidcFlow.redirect(request, response, "unavailable");
            return;
        }
        var session = enforcing && startsGoogle ? request.getSession() : request.getSession(false);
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
            if (enforcing) GoogleOidcFlow.redirect(request, response, "conflict");
            else response.sendError(HttpServletResponse.SC_CONFLICT, "Sign out before signing in.");
        } else {
            if (enforcing && googleStart.matches(request)) GoogleOidcFlow.rememberReturnPath(request);
            chain.doFilter(request, response);
        }
    }
}
