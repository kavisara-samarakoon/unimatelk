package com.unimatelk.security;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;

public final class LocalPasswordPolicy {
    private LocalPasswordPolicy() {}

    public static boolean fitsBcrypt(String password) {
        return password != null && password.length() <= 72
                && StandardCharsets.UTF_8.newEncoder().canEncode(password)
                && password.getBytes(StandardCharsets.UTF_8).length <= 72;
    }

    public static void requireNewPassword(String password) {
        if (!fitsBcrypt(password) || password.isBlank() || password.codePointCount(0, password.length()) < 8) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Password must contain at least 8 characters and fit within 72 UTF-8 bytes.");
        }
    }
}
