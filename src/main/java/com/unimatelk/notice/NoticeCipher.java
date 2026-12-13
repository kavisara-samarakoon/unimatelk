package com.unimatelk.notice;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

@Component
@ConditionalOnProperty(name = "app.security-notice.enabled", havingValue = "true")
class NoticeCipher {
    private static final int NONCE_LENGTH = 12;
    private final SecureRandom random = new SecureRandom();
    private final String active;
    private final Map<String, SecretKeySpec> keys;

    NoticeCipher(@Value("${app.security-notice.active-key:}") String active,
                 @Value("${app.security-notice.keys:}") String configured) {
        this.active = active;
        this.keys = new HashMap<>();
        try {
            for (String entry : configured.split(",")) {
                String[] pair = entry.split(":", -1);
                if (pair.length != 2 || !pair[0].matches("[A-Za-z0-9_-]{1,24}")) throw configurationError();
                byte[] key = Base64.getDecoder().decode(pair[1]);
                if (key.length != 32 || keys.putIfAbsent(pair[0], new SecretKeySpec(key, "AES")) != null) {
                    throw configurationError();
                }
            }
        } catch (IllegalArgumentException invalid) {
            throw configurationError();
        }
        if (!keys.containsKey(active)) throw configurationError();
    }

    String activeVersion() { return active; }

    byte[] seal(byte[] event, String recipient) {
        byte[] nonce = new byte[NONCE_LENGTH];
        random.nextBytes(nonce);
        try {
            byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, active, event, nonce).doFinal(recipient.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array();
        } catch (GeneralSecurityException invalid) {
            throw new IllegalStateException("Security notice encryption unavailable");
        }
    }

    String open(String version, byte[] event, byte[] sealed) throws GeneralSecurityException {
        if (sealed.length <= NONCE_LENGTH + 16) throw new GeneralSecurityException();
        var buffer = ByteBuffer.wrap(sealed);
        byte[] nonce = new byte[NONCE_LENGTH];
        buffer.get(nonce);
        return new String(cipher(Cipher.DECRYPT_MODE, version, event, nonce)
                .doFinal(sealed, NONCE_LENGTH, buffer.remaining()), StandardCharsets.UTF_8);
    }

    private Cipher cipher(int mode, String version, byte[] event, byte[] nonce) throws GeneralSecurityException {
        var key = keys.get(version);
        if (key == null) throw new GeneralSecurityException();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(event);
        return cipher;
    }

    private static IllegalStateException configurationError() {
        return new IllegalStateException("Invalid security notice encryption configuration");
    }
}
