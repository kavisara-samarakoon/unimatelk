package com.unimatelk.staff;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.*;

class MainAdminAuthenticatorPolicyTest {
    private static final String PIN = "4bf5122f344554c53bde2ebb8cd2b7e3d1600ad631c385a5d7cce23c7785459a";

    @Test
    void mainAdminRequiresTheConfiguredPinAndOrdinaryAdminsUseTheirOwnVerifiedProof() {
        var policy = new StaffAuthenticatorPolicy(PIN);
        assertTrue(policy.permits(5, new byte[]{1}));
        assertTrue(policy.isPinned(5, new byte[]{1}));
        assertFalse(policy.permits(5, new byte[]{2}));
        assertFalse(policy.isPinned(41, new byte[]{1}));
        assertTrue(policy.permits(41, new byte[]{2}));
        assertFalse(policy.permits(41, null));
        assertFalse(policy.permits(41, new byte[0]));
    }

    @Test
    void theHistoricalExpiryNeitherEnablesNorDisablesThePermanentPolicy() {
        var context = new ApplicationContextRunner().withBean(StaffAuthenticatorPolicy.class)
                .withPropertyValues("app.staff.single-authenticator.expires-at=2027-01-25T10:54:11.302963Z",
                        "app.staff.single-authenticator.credential-sha256=" + PIN);
        context.run(app -> {
            var policy = app.getBean(StaffAuthenticatorPolicy.class);
            assertThrows(IllegalStateException.class, policy::requireMainAdminPin);
            assertFalse(policy.permits(5, new byte[]{1}));
        });
        context.withPropertyValues("app.staff.main-admin.credential-sha256=" + PIN).run(app -> {
            var policy = app.getBean(StaffAuthenticatorPolicy.class);
            assertDoesNotThrow(policy::requireMainAdminPin);
            assertTrue(policy.permits(5, new byte[]{1}));
        });
        assertThrows(IllegalArgumentException.class, () -> new StaffAuthenticatorPolicy("invalid"));
    }
}
