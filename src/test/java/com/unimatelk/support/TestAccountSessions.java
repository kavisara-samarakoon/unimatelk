package com.unimatelk.support;

import com.unimatelk.domain.AppUser;
import com.unimatelk.security.GoogleAccountPrincipal;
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
        return local(id, email, 0);
    }

    public static OAuth2AuthenticationToken local(Long id, String email, long version) {
        return new OAuth2AuthenticationToken(new LocalAccountPrincipal(STUDENT,
                Map.of("email", email, "name", "Stale name", "picture", "/stale-picture.png"), id, version), STUDENT, "local");
    }

    public static OAuth2AuthenticationToken google(long accountId, String email) {
        return new OAuth2AuthenticationToken(new GoogleAccountPrincipal(accountId, googleToken(email, true)),
                STUDENT, "google");
    }

    public static OAuth2AuthenticationToken legacyGoogle(String email, boolean verified) {
        return new OAuth2AuthenticationToken(new DefaultOidcUser(STUDENT, googleToken(email, verified)), STUDENT, "google");
    }

    public static void bindGoogle(AppUser account) {
        account.setAuthProvider("GOOGLE");
        account.setGoogleIssuer(GoogleAccountPrincipal.ISSUER);
        account.setGoogleSubject(googleSubject(account.getEmail()));
    }

    private static OidcIdToken googleToken(String email, boolean verified) {
        return new OidcIdToken("synthetic-id-token", Instant.now(), Instant.now().plusSeconds(600),
                Map.of("iss", GoogleAccountPrincipal.ISSUER, "sub", googleSubject(email), "email", email,
                        "email_verified", verified, "name", "Stale Google name"));
    }

    private static String googleSubject(String email) {
        return "synthetic-subject-for-" + email;
    }
}
