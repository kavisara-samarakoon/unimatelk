package com.unimatelk.security;

import com.unimatelk.domain.AppUser;

public record AccountRevocation(long accountId, long version) {
    public static AccountRevocation of(AppUser account) {
        return new AccountRevocation(account.getId(), account.getCredentialVersion());
    }
}
