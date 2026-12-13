package com.unimatelk.notice;

import org.junit.jupiter.api.Test;

import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class NoticeCipherTest {
    private final byte[] event = new byte[32];
    private final String one = key((byte) 11);
    private final String two = key((byte) 12);

    @Test
    void encryptsWithRandomNonceAndBindsTheEvent() throws Exception {
        var cipher = new NoticeCipher("one", "one:" + one);
        String address = "synthetic@example.invalid";
        byte[] encrypted = cipher.seal(event, address);
        assertEquals(address, cipher.open("one", event, encrypted));
        assertFalse(Arrays.equals(encrypted, cipher.seal(event, address)));
        byte[] other = event.clone();
        other[0] = 1;
        assertThrows(GeneralSecurityException.class, () -> cipher.open("one", other, encrypted));
        encrypted[encrypted.length - 1] ^= 1;
        assertThrows(GeneralSecurityException.class, () -> cipher.open("one", event, encrypted));
    }

    @Test
    void rotatesKeysAndRejectsMissingOrMalformedConfiguration() throws Exception {
        var original = new NoticeCipher("one", "one:" + one);
        var updated = new NoticeCipher("two", "one:" + one + ",two:" + two);
        byte[] encrypted = original.seal(event, "synthetic@example.invalid");
        assertEquals("two", updated.activeVersion());
        assertEquals("synthetic@example.invalid", updated.open("one", event, encrypted));
        assertThrows(GeneralSecurityException.class, () -> updated.open("unknown", event, encrypted));
        assertThrows(IllegalStateException.class, () -> new NoticeCipher("", ""));
        assertThrows(IllegalStateException.class, () -> new NoticeCipher("one", "one:fake"));
        assertThrows(IllegalStateException.class, () -> new NoticeCipher("two", "one:" + one));
        assertThrows(IllegalStateException.class, () -> new NoticeCipher("one", "one:" + one + ",one:" + two));
    }

    @Test
    void deduplicationUsesTheTransitionAndRecipientSlotWithoutTheAddress() {
        var original = new SecurityNotice(SecurityNotice.Template.EMAIL_CHANGE_PREVIOUS, 42, "7", "old@example.invalid");
        var replay = new SecurityNotice(SecurityNotice.Template.EMAIL_CHANGE_PREVIOUS, 42, "7", "other@example.invalid");
        var replacement = new SecurityNotice(SecurityNotice.Template.EMAIL_CHANGE_REPLACEMENT, 42, "7", "new@example.invalid");
        assertArrayEquals(NoticeOutbox.eventId(original), NoticeOutbox.eventId(replay));
        assertFalse(Arrays.equals(NoticeOutbox.eventId(original), NoticeOutbox.eventId(replacement)));
        assertFalse(original.toString().contains("example.invalid"));
    }

    private static String key(byte value) {
        byte[] encoded = new byte[32];
        Arrays.fill(encoded, value);
        return Base64.getEncoder().encodeToString(encoded);
    }
}
