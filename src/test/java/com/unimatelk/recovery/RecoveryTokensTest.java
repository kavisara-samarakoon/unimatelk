package com.unimatelk.recovery;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.service.AdminAuthorization;
import com.unimatelk.service.CurrentUserService;
import com.unimatelk.support.TestAccountSessions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecoveryTokensTest {
    static final String EMAIL = "synthetic-recovery@example.invalid";
    static final String OLD_PASSWORD = "Synthetic-old-password";
    static final String NEW_PASSWORD = "Synthetic-new-password";
    static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final BCryptPasswordEncoder ENCODER = new BCryptPasswordEncoder(4);
    private static final String HASH = ENCODER.encode(OLD_PASSWORD);
    private final AppUserRepository users = mock(AppUserRepository.class);
    private final AdminAuthorization admin = new AdminAuthorization(new CurrentUserService(users), "5");
    private final MutableClock clock = new MutableClock();
    private final RecoveryTokens tokens = new RecoveryTokens(users, admin, clock, Duration.ofMinutes(20));
    private AppUser account;

    @BeforeEach
    void setup() {
        var approvals = mock(com.unimatelk.identity.StaffApprovals.class);
        when(approvals.contains(42L)).thenReturn(true);
        org.springframework.test.util.ReflectionTestUtils.setField(admin, "approvals", approvals);
        account = account(41L);
        when(users.lockForRecoveryByEmail(EMAIL)).thenReturn(Optional.of(account));
        when(users.lockForResetByDigest(anyString())).thenAnswer(call ->
                call.getArgument(0).equals(account.getResetTokenDigest()) ? Optional.of(account) : Optional.empty());
    }

    @Test
    void storesOnlyDigestAndReplacesPriorToken() {
        String first = issue();
        assertEquals(32, Base64.getUrlDecoder().decode(first).length);
        assertEquals(43, first.length());
        assertNotEquals(first, account.getResetTokenDigest());
        assertEquals(RecoveryTokens.digest(first), account.getResetTokenDigest());
        assertEquals(NOW.plusSeconds(1200), account.getResetTokenExpiresAt());

        clock.advance(1);
        String second = issue();
        assertNotEquals(first, second);
        assertThrows(ResponseStatusException.class, () -> tokens.consume(first, NEW_PASSWORD));
        assertEquals(41L, tokens.consume(second, NEW_PASSWORD));
        assertTrue(ENCODER.matches(NEW_PASSWORD, account.getPasswordHash()));
        assertFalse(ENCODER.matches(OLD_PASSWORD, account.getPasswordHash()));
        assertEquals(1L, account.getCredentialVersion());
        assertNull(account.getResetTokenDigest());
        assertNull(account.getResetTokenExpiresAt());
        assertThrows(ResponseStatusException.class, () -> tokens.consume(second, NEW_PASSWORD));
        assertEquals("LOCAL", account.getAuthProvider());
        assertEquals("STUDENT", account.getRole());
    }

    @Test
    void expiredMalformedAndOverlongUtf8PasswordsNeverChangeCredentials() {
        String token = issue();
        assertThrows(ResponseStatusException.class, () -> tokens.consume(token + "=", NEW_PASSWORD));
        assertThrows(ResponseStatusException.class, () -> tokens.consume(token, "é".repeat(37)));
        clock.advance(1200);
        assertThrows(ResponseStatusException.class, () -> tokens.consume(token, NEW_PASSWORD));
        assertEquals(HASH, account.getPasswordHash());
        assertEquals(0L, account.getCredentialVersion());
        verify(users, times(1)).flush();
    }

    @Test
    void queuedPreResetRequestsCannotIssueTokensAfterReset() {
        var preReset = clock.instant();
        String token = issue();
        clock.advance(1);
        tokens.consume(token, NEW_PASSWORD);
        assertTrue(tokens.issue(EMAIL, preReset).isEmpty());
        assertTrue(tokens.issue(EMAIL, clock.instant()).isEmpty());
        clock.advance(1);
        assertNotNull(issue());
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "GOOGLE", "BANNED", "TEMP_BLOCKED", "UNKNOWN", "null-status", "ADMIN", "approved", "owner", "invalid-hash"})
    void onlyEligibleStudentsCanObtainRecoveryTokens(String scenario) {
        switch (scenario) {
            case "missing" -> when(users.lockForRecoveryByEmail(EMAIL)).thenReturn(Optional.empty());
            case "GOOGLE" -> account.setAuthProvider(scenario);
            case "ADMIN" -> account.setRole(scenario);
            case "approved" -> account.setId(42L);
            case "owner" -> account.setId(5L);
            case "null-status" -> account.setStatus(null);
            case "invalid-hash" -> account.setPasswordHash("synthetic-invalid");
            default -> account.setStatus(scenario);
        }
        assertTrue(tokens.issue(EMAIL, clock.instant()).isEmpty());
        verify(users, never()).flush();
    }

    @ParameterizedTest
    @ValueSource(strings = {"GOOGLE", "BANNED", "ADMIN", "approved", "owner"})
    void eligibilityIsRecheckedAtConsumption(String scenario) {
        String token = issue();
        switch (scenario) {
            case "GOOGLE" -> account.setAuthProvider(scenario);
            case "BANNED" -> account.setStatus(scenario);
            case "ADMIN" -> account.setRole(scenario);
            case "approved" -> account.setId(42L);
            case "owner" -> account.setId(5L);
        }
        assertThrows(ResponseStatusException.class, () -> tokens.consume(token, NEW_PASSWORD));
        assertEquals(HASH, account.getPasswordHash());
        assertEquals(0L, account.getCredentialVersion());
    }

    @Test
    void queuedWorkFromBeforeCutoverIsRejectedEvenIfItsClockWasAhead() {
        var cutover = mock(RecoveryCutover.class);
        var guarded = new RecoveryTokens(users, admin, clock, Duration.ofMinutes(20), cutover);
        when(cutover.lock()).thenReturn(clock.instant().minusSeconds(5));
        assertTrue(guarded.issue(EMAIL, clock.instant(), false).isEmpty());
        verify(users, never()).lockForRecoveryByEmail(EMAIL);
        verify(users, never()).findRecoveryIdBySignInEmail(EMAIL);
    }

    @Test
    void staleVersionIsDeniedWhileFreshAndUnrelatedSessionsRemainUsable() {
        when(users.findById(41L)).thenReturn(Optional.of(account));
        var other = account(43L);
        when(users.findById(43L)).thenReturn(Optional.of(other));
        var current = new CurrentUserService(users);
        var before = TestAccountSessions.local(41L, EMAIL);
        assertSame(account, current.requireUser(before));

        tokens.consume(issue(), NEW_PASSWORD);

        assertThrows(ResponseStatusException.class, () -> current.requireUser(before));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> current.requireExistingActiveSessionUser(before));
        assertSame(account, current.requireUser(TestAccountSessions.local(41L, EMAIL, 1)));
        assertSame(other, current.requireUser(TestAccountSessions.local(43L, EMAIL)));
    }

    static AppUser account(long id) {
        var account = new AppUser();
        account.setId(id);
        account.setEmail(EMAIL);
        account.setRole("STUDENT");
        account.setStatus("ACTIVE");
        account.setAuthProvider("LOCAL");
        account.setPasswordHash(HASH);
        return account;
    }

    private String issue() {
        return tokens.issue(EMAIL, clock.instant()).orElseThrow().token();
    }

    static final class MutableClock extends Clock {
        private Instant now = NOW;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
        void advance(long seconds) { now = now.plusSeconds(seconds); }
    }
}
