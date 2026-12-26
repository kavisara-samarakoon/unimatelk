package com.unimatelk.staff;

import com.unimatelk.service.AdminAuthorization;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

@Component
class StaffAuthenticatorPolicy {
    private final String mainAdminPin;

    StaffAuthenticatorPolicy(@Value("${app.staff.main-admin.credential-sha256:}") String mainAdminPin) {
        if (!mainAdminPin.isEmpty() && !mainAdminPin.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid main administrator passkey digest");
        }
        this.mainAdminPin = mainAdminPin;
    }

    void requireMainAdminPin() {
        if (mainAdminPin.isEmpty()) throw new IllegalStateException("Main administrator passkey digest is required");
    }

    boolean permits(long accountId, byte[] credentialId) {
        return credentialId != null && credentialId.length > 0
                && (accountId != AdminAuthorization.MAIN_ADMIN_ID || isPinned(accountId, credentialId));
    }

    boolean isPinned(long accountId, byte[] credentialId) {
        if (accountId != AdminAuthorization.MAIN_ADMIN_ID || mainAdminPin.isEmpty()) return false;
        try {
            return mainAdminPin.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(credentialId)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("Staff credential digest unavailable", unavailable);
        }
    }
}
