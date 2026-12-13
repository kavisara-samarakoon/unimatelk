package com.unimatelk.security;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;

import java.util.Collection;
import java.util.Map;

/** Carries the database ID from a successful local credential check. */
public final class LocalAccountPrincipal extends DefaultOAuth2User {
    private static final long serialVersionUID = 1L;

    private final Long accountId;
    private final int format;
    private final long credentialVersion;

    public LocalAccountPrincipal(Collection<? extends GrantedAuthority> authorities,
                                 Map<String, Object> attributes, Long accountId, long credentialVersion) {
        this(authorities, attributes, accountId, credentialVersion, true);
    }

    public LocalAccountPrincipal(Collection<? extends GrantedAuthority> authorities, Map<String, Object> attributes,
                                 Long accountId, long credentialVersion, boolean enforcing) {
        super(authorities, attributes, "email");
        this.accountId = accountId;
        this.format = enforcing ? 1 : 0;
        this.credentialVersion = credentialVersion;
    }

    public boolean matchesCredentialVersion(long version) {
        return credentialVersion == version;
    }

    public Long accountId() {
        return accountId;
    }

    public boolean hasCurrentFormat() { return format == 1; }
    public long credentialVersion() { return credentialVersion; }
}
