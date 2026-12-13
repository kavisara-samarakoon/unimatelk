package com.unimatelk.audit;

import com.unimatelk.security.LocalAccountPrincipal;
import com.unimatelk.service.AdminAuthorization;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import static com.unimatelk.audit.AuditEvent.Action;

public class PrivilegedAuditFilter extends OncePerRequestFilter {
    private record Route(HttpMethod method, RequestMatcher matcher, Action action) {
        boolean supports(String requestedMethod) {
            return method.matches(requestedMethod) || (method == HttpMethod.GET && HttpMethod.HEAD.matches(requestedMethod));
        }
    }

    private record Attempt(Action action, Long targetId, UUID correlation) {}
    private static final List<Route> ROUTES = List.of(
            route(HttpMethod.GET, "/api/admin/users", Action.USER_LIST_READ),
            route(HttpMethod.GET, "/api/admin/users/{id}", Action.USER_DETAIL_READ),
            route(HttpMethod.PATCH, "/api/admin/users/{id}/role", Action.ACCOUNT_ROLE_CHANGE),
            route(HttpMethod.PATCH, "/api/admin/users/{id}/status", Action.ACCOUNT_STATUS_CHANGE),
            route(HttpMethod.GET, "/api/admin/reports", Action.REPORT_LIST_READ),
            route(HttpMethod.POST, "/api/admin/reports/{id}/resolve", Action.REPORT_RESOLVE),
            route(HttpMethod.GET, "/api/admin/cases", Action.CASE_LIST_READ),
            route(HttpMethod.POST, "/api/admin/cases/{id}/reenrollment-hold", Action.HOLD_PLACE),
            route(HttpMethod.POST, "/api/admin/cases/{id}/reenrollment-hold/release", Action.HOLD_RELEASE));

    private final ObjectProvider<PrivilegedAudit> audit;
    private final ObjectProvider<AdminAuthorization> authorization;

    public PrivilegedAuditFilter(ObjectProvider<PrivilegedAudit> audit, ObjectProvider<AdminAuthorization> authorization) {
        this.audit = audit;
        this.authorization = authorization;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Attempt attempt = prepareAdminAttempt(request);
        boolean failed = true;
        try {
            chain.doFilter(request, response);
            failed = false;
        } finally {
            int status = failed ? 500 : response.getStatus();
            if (status >= 400 && request.getAttribute(PrivilegedAudit.WRITE_FAILED) == null) {
                recordFailure(request, attempt, status);
            }
        }
    }

    private static Attempt prepareAdminAttempt(HttpServletRequest request) {
        for (Route route : ROUTES) {
            if (!route.supports(request.getMethod())) continue;
            var match = route.matcher().matcher(request);
            if (!match.isMatch()) continue;
            UUID correlation = UUID.randomUUID();
            request.setAttribute(PrivilegedAudit.CORRELATION, correlation);
            return new Attempt(route.action(), positiveId(match.getVariables().get("id")), correlation);
        }
        return null;
    }

    private void recordFailure(HttpServletRequest request, Attempt attempt, int status) {
        if (request.getAttribute(PrivilegedAudit.MEDIA_EXCEPTION) instanceof PrivilegedAudit.MediaException media) {
            PrivilegedAudit writer = audit.getIfAvailable();
            if (writer != null) writer.failed(media.correlation(), media.staffId(), Action.PROFILE_MEDIA_EXCEPTION_READ,
                    media.targetId(), status);
        } else if (attempt != null) {
            PrivilegedAudit writer = audit.getIfAvailable();
            if (writer != null) writer.failed(attempt.correlation(), staffActor(), attempt.action(), attempt.targetId(), status);
        }
    }

    private Long staffActor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof OAuth2AuthenticationToken token && token.isAuthenticated()
                && "local".equals(token.getAuthorizedClientRegistrationId())
                && token.getPrincipal() instanceof LocalAccountPrincipal principal) {
            Long id = principal.accountId();
            var admin = authorization.getIfAvailable();
            if (admin != null && admin.isConfiguredStaff(id)) return id;
        }
        return null;
    }

    private static Long positiveId(String input) {
        if (input == null) return null;
        try {
            long id = Long.parseLong(input);
            return id > 0 ? id : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private static Route route(HttpMethod method, String path, Action action) {
        return new Route(method, PathPatternRequestMatcher.withDefaults().matcher(path), action);
    }
}
