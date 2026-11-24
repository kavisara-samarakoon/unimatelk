package com.unimatelk.security;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;

import java.util.Collection;
import java.util.Map;

/** Carries the database ID from a successful local credential check. */
public final class LocalAccountPrincipal extends DefaultOAuth2User {
    private static final long serialVersionUID = 1L;

    private final Long accountId;
    // Prior serialized principals and migrated accounts both start at version zero.
    private final long credentialVersion;

    public LocalAccountPrincipal(Collection<? extends GrantedAuthority> authorities,
                                 Map<String, Object> attributes, Long accountId, long credentialVersion) {
        super(authorities, attributes, "email");
        this.accountId = accountId;
        this.credentialVersion = credentialVersion;
    }

    public boolean matchesCredentialVersion(long version) {
        return credentialVersion == version;
    }

    public Long accountId() {
        return accountId;
    }
}
