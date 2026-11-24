package com.unimatelk.support;

import com.unimatelk.security.LocalAccountPrincipal;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class TestAccountSessions {
    private static final List<SimpleGrantedAuthority> STUDENT = List.of(new SimpleGrantedAuthority("ROLE_STUDENT"));

    private TestAccountSessions() {}

    public static OAuth2AuthenticationToken local(Long id, String email) {
        return new OAuth2AuthenticationToken(new LocalAccountPrincipal(STUDENT,
                Map.of("email", email, "name", "Stale name", "picture", "/stale-picture.png"), id), STUDENT, "local");
    }

    public static OAuth2AuthenticationToken google(String email, boolean verified) {
        var token = new OidcIdToken("synthetic-id-token", Instant.now(), Instant.now().plusSeconds(600),
                Map.of("iss", "https://accounts.google.com", "sub", "synthetic-subject", "email", email,
                        "email_verified", verified, "name", "Stale Google name"));
        return new OAuth2AuthenticationToken(new DefaultOidcUser(STUDENT, token), STUDENT, "google");
    }
}
