package com.unimatelk.identity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.regex.Pattern;

final class VerificationTokens {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern ENCODING = Pattern.compile("[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]");
    private static final String EMAIL_CHANGE_PREFIX = "ec1.";

    private VerificationTokens() {}

    static String create() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static boolean valid(String token) {
        return token != null && ENCODING.matcher(token).matches();
    }

    static String createEmailChange() { return EMAIL_CHANGE_PREFIX + create(); }

    static boolean validEmailChange(String token) {
        return token != null && token.length() == 47 && token.startsWith(EMAIL_CHANGE_PREFIX)
                && valid(token.substring(EMAIL_CHANGE_PREFIX.length()));
    }

    static byte[] digest(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }
}
