package com.unimatelk.security;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;

import java.util.Collection;
import java.util.Map;

/** Carries the database ID from a successful local credential check. */
public final class LocalAccountPrincipal extends DefaultOAuth2User {
    private static final long serialVersionUID = 1L;

    private final Long accountId;

    public LocalAccountPrincipal(Collection<? extends GrantedAuthority> authorities,
                                 Map<String, Object> attributes, Long accountId) {
        super(authorities, attributes, "email");
        this.accountId = accountId;
    }

    public Long accountId() {
        return accountId;
    }
}
