package com.unimatelk.config;

import com.unimatelk.security.GoogleAccountPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;

@RestController
class GoogleOidcFlow {
    static final String START = "/oauth2/authorization/google";
    static final String CALLBACK = "/login/oauth2/code/google";
    static final String AVAILABILITY = "/api/auth/google-availability";
    private static final String RETURN_PATH = GoogleOidcFlow.class.getName() + ".next";

    private final boolean available;

    GoogleOidcFlow(ObjectProvider<ClientRegistrationRepository> registrations) {
        available = isAvailable(registrations.getIfAvailable());
    }

    @GetMapping(AVAILABILITY)
    ResponseEntity<Availability> availability() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Availability(available));
    }

    static boolean isAvailable(ClientRegistrationRepository registrations) {
        if (registrations == null) return false;
        var google = registrations.findByRegistrationId(GoogleAccountPrincipal.REGISTRATION_ID);
        return google != null && AuthorizationGrantType.AUTHORIZATION_CODE.equals(google.getAuthorizationGrantType())
                && google.getScopes().containsAll(Set.of("openid", "email"))
                && StringUtils.hasText(google.getClientId()) && StringUtils.hasText(google.getClientSecret())
                && StringUtils.hasText(google.getProviderDetails().getJwkSetUri());
    }

    static void rememberReturnPath(HttpServletRequest request) {
        String next = request.getParameter("next");
        var session = request.getSession();
        session.removeAttribute(RETURN_PATH);
        // The value is passed back only as an encoded query parameter. The client validates the route.
        if (next != null && next.length() <= 1024 && next.startsWith("/") && !next.startsWith("//")
                && next.chars().noneMatch(c -> c == '\\' || Character.isISOControl(c))) {
            session.setAttribute(RETURN_PATH, next);
        }
    }

    static void redirect(HttpServletRequest request, HttpServletResponse response, String outcome) throws IOException {
        var session = request.getSession(false);
        String next = session == null ? null : (String) session.getAttribute(RETURN_PATH);
        if (session != null) session.removeAttribute(RETURN_PATH);
        String path = request.getContextPath() + "/welcome/signin?google=" + outcome;
        if (next != null) path += "&next=" + UriUtils.encode(next, StandardCharsets.UTF_8);
        response.sendRedirect(path);
    }

    record Availability(boolean enabled) {}
}
