package com.unimatelk.security;

import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;

import java.util.List;

/** Server-issued OIDC principal tied to one application account. */
public final class GoogleAccountPrincipal extends DefaultOidcUser {
    private static final long serialVersionUID = 1L;
    public static final String REGISTRATION_ID = "google";
    public static final String ISSUER = "https://accounts.google.com";

    private final long accountId;

    public GoogleAccountPrincipal(long accountId, OidcIdToken token) {
        super(List.of(new SimpleGrantedAuthority("ROLE_STUDENT")), token);
        this.accountId = accountId;
    }

    public long accountId() {
        return accountId;
    }
}
