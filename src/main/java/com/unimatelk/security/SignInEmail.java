package com.unimatelk.security;

import java.util.Locale;
import java.util.regex.Pattern;

/** Canonical mailbox key. Keep the grammar in sync with the identity migration. */
public final class SignInEmail {
    private static final String ATOM = "[a-z0-9!#$%&'*+/=?^_`{|}~-]+";
    private static final String LABEL = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?";
    private static final Pattern MAILBOX = Pattern.compile(ATOM + "(?:\\." + ATOM + ")*@"
            + LABEL + "(?:\\." + LABEL + ")*");

    private SignInEmail() {}

    public static String normalize(String raw) {
        if (raw == null || raw.length() > 320 || !raw.chars().allMatch(c -> c >= 32 && c <= 126)) return null;
        String email = raw.trim().toLowerCase(Locale.ROOT);
        int at = email.indexOf('@');
        return email.length() <= 254 && at > 0 && at <= 64 && MAILBOX.matcher(email).matches() ? email : null;
    }
}
