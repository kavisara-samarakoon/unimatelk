package com.unimatelk.staff;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static com.unimatelk.staff.StaffSession.Purpose.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY;

class StaffSessionTest {
    private Instant now = Instant.parse("2026-12-13T00:00:00Z");
    private static final List<byte[]> VERIFIED_PAIR = List.of(new byte[]{1}, new byte[]{2});
    private final Clock clock = new Clock() {
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { throw new UnsupportedOperationException(); }
        @Override public Instant instant() { return now; }
    };
    private final StaffSession staff = new StaffSession(new StaffAuthenticatorPolicy(""), clock);
    private final MockHttpSession http = new MockHttpSession();
    private final MockHttpServletRequest request = new MockHttpServletRequest();

    @BeforeEach
    void establish() {
        request.setSession(http);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        staff.begin(http, 42, 7);
    }

    @AfterEach
    void clearContext() { RequestContextHolder.resetRequestAttributes(); }

    @Test
    void scopedAssertionAndPasswordCannotExerciseStaffPrivileges() {
        assertFalse(staff.authorized(42, 7, false, VERIFIED_PAIR));
        String passwordSession = http.getId();
        prove(false);
        assertNotEquals(passwordSession, http.getId());
        assertFalse(staff.authorized(42, 7, false, VERIFIED_PAIR));
        assertTrue(staff.fresh(http, 42, 7));
        assertNotNull(staff.provingKey(http, 42, 7));
        String scopedSession = http.getId();
        prove(true);
        assertNotEquals(scopedSession, http.getId());
        assertTrue(staff.authorized(42, 7, true, VERIFIED_PAIR));
        assertFalse(staff.authorized(42, 8, false, VERIFIED_PAIR));
        assertFalse(staff.authorized(43, 7, false, VERIFIED_PAIR));
        http.invalidate();
        assertFalse(staff.authorized(42, 7, false, VERIFIED_PAIR));
    }

    @Test
    void expiresAndConsumesChallengesAcrossPurposesAndSessions() {
        staff.issue(http, 42, 7, REGISTER, new byte[32], new byte[32]);
        assertThrows(ResponseStatusException.class, () -> staff.consume(http, 42, 7, SIGN_IN));
        assertThrows(ResponseStatusException.class, () -> staff.consume(http, 42, 7, REGISTER));
        staff.issue(http, 42, 7, SIGN_IN, new byte[32], null);
        assertThrows(ResponseStatusException.class, () -> staff.consume(new MockHttpSession(), 42, 7, SIGN_IN));
        now = now.plusSeconds(120);
        assertThrows(ResponseStatusException.class, () -> staff.consume(http, 42, 7, SIGN_IN));
        staff.issue(http, 42, 7, SIGN_IN, new byte[32], null);
        var attempt = staff.consume(http, 42, 7, SIGN_IN);
        assertThrows(ResponseStatusException.class, () -> staff.consume(http, 42, 7, SIGN_IN));
        staff.finish(request, http, attempt, true, true, new byte[]{1});
        assertThrows(ResponseStatusException.class, () -> staff.consume(http, 42, 7, SIGN_IN));
    }

    @Test
    void enforcesFiveMinuteFreshnessAndOneHourInactivityForOrdinaryStaff() {
        var login = new SecurityContextImpl(UsernamePasswordAuthenticationToken.authenticated("staff", null, List.of()));
        http.setAttribute(SPRING_SECURITY_CONTEXT_KEY, login);
        prove(true);
        now = now.plusSeconds(300);
        assertFalse(staff.authorized(42, 7, true, VERIFIED_PAIR));
        assertTrue(staff.authorized(42, 7, false, VERIFIED_PAIR));
        now = now.plusSeconds(3599);
        assertTrue(staff.inspectAuthority(42, 7, VERIFIED_PAIR));
        staff.issue(http, 42, 7, STEP_UP, new byte[32], null);
        var interruptedStepUp = staff.consume(http, 42, 7, STEP_UP);
        now = now.plusSeconds(1);
        assertThrows(ResponseStatusException.class, () -> staff.finish(request, http, interruptedStepUp,
                true, true, new byte[]{1}));
        assertFalse(staff.authorized(42, 7, false, VERIFIED_PAIR));
        assertTrue(staff.available(42, 7));
        assertFalse(http.isInvalid());
        assertSame(login, http.getAttribute(SPRING_SECURITY_CONTEXT_KEY));
        assertEquals(28800, http.getMaxInactiveInterval());

        String idleSession = http.getId();
        assertThrows(ResponseStatusException.class, () -> staff.issue(http, 42, 7, STEP_UP, new byte[32], null));
        prove(true);
        assertTrue(staff.authorized(42, 7, false, VERIFIED_PAIR));
        assertNotEquals(idleSession, http.getId());
    }

    @Test
    void pinnedMainAdminStepUpLastsTwoHoursExceptForSensitiveActions() {
        var owner = new StaffSession(new StaffAuthenticatorPolicy(
                "4bf5122f344554c53bde2ebb8cd2b7e3d1600ad631c385a5d7cce23c7785459a"), clock);
        owner.begin(http, 5, 7);
        owner.issue(http, 5, 7, SIGN_IN, new byte[32], null);
        owner.finish(request, http, owner.consume(http, 5, 7, SIGN_IN), true, true, new byte[]{1});
        now = now.plusSeconds(300);
        assertFalse(owner.authorized(5, 7, true, VERIFIED_PAIR));
        owner.issue(http, 5, 7, STEP_UP, new byte[32], null);
        owner.finish(request, http, owner.consume(http, 5, 7, STEP_UP), true, true, new byte[]{1});
        assertTrue(owner.authorizedSensitive(5, 7, VERIFIED_PAIR));
        now = now.plusSeconds(300);
        assertTrue(owner.authorized(5, 7, true, VERIFIED_PAIR));
        assertFalse(owner.authorizedSensitive(5, 7, VERIFIED_PAIR));
        assertNull(owner.provingKey(http, 5, 7));
        for (int i = 0; i < 3; i++) {
            now = now.plusSeconds(1800);
            assertTrue(owner.authorized(5, 7, false, VERIFIED_PAIR));
            assertTrue(owner.inspectAuthority(5, 7, VERIFIED_PAIR));
        }
        now = now.plusSeconds(1499);
        assertTrue(owner.authorized(5, 7, true, VERIFIED_PAIR));
        now = now.plusSeconds(1);
        assertFalse(owner.authorized(5, 7, true, VERIFIED_PAIR));
        assertTrue(owner.authorized(5, 7, false, VERIFIED_PAIR));
    }

    @Test
    void repeatedAssertionsDoNotExtendAbsoluteDeadline() {
        prove(true);
        for (int i = 0; i < 23; i++) {
            now = now.plusSeconds(1200);
            assertTrue(staff.authorized(42, 7, false, VERIFIED_PAIR));
            staff.issue(http, 42, 7, STEP_UP, new byte[32], null);
            staff.finish(request, http, staff.consume(http, 42, 7, STEP_UP), true, true, new byte[]{1});
        }
        now = now.plusSeconds(1200);
        assertFalse(staff.authorized(42, 7, false, VERIFIED_PAIR));
    }

    private void prove(boolean activate) {
        staff.issue(http, 42, 7, SIGN_IN, new byte[32], null);
        staff.finish(request, http, staff.consume(http, 42, 7, SIGN_IN), true, activate, new byte[]{1});
    }
}
