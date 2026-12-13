package com.unimatelk.config;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.GoogleAccountPrincipal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.unimatelk.security.GoogleAccountPrincipal.ISSUER;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GoogleOidcUserServiceTest {
    static final String EMAIL = "synthetic-google@example.invalid";
    static final String SUBJECT = "Synthetic-Case-Sensitive-Subject";

    private final AppUserRepository users = mock(AppUserRepository.class);
    private final GoogleOidcUserService service = new GoogleOidcUserService(users);

    @Test
    void firstLoginCreatesOneStudentAndReturningSubjectUsesSamePersistedAccount() {
        var saved = new AtomicReference<AppUser>();
        when(users.saveAndFlush(any(AppUser.class))).thenAnswer(call -> {
            var account = call.getArgument(0, AppUser.class);
            account.setId(41L);
            saved.set(account);
            return account;
        });
        when(users.findByGoogleIssuerAndGoogleSubject(ISSUER, SUBJECT))
                .thenAnswer(call -> Optional.ofNullable(saved.get()));
        var principal = signIn(SUBJECT, EMAIL);
        assertEquals(41L, principal.accountId());
        assertEquals(SUBJECT, principal.getName());
        assertTrue(principal.getAuthorities().stream().allMatch(a -> "ROLE_STUDENT".equals(a.getAuthority())));
        assertEquals(41L, signIn(SUBJECT, EMAIL).accountId());
        verify(users, times(1)).saveAndFlush(any());
        assertEquals("STUDENT", saved.get().getRole());
        assertEquals("ACTIVE", saved.get().getStatus());
        assertEquals("GOOGLE", saved.get().getAuthProvider());
        assertEquals(ISSUER, saved.get().getGoogleIssuer());
        assertEquals(SUBJECT, saved.get().getGoogleSubject());
        assertEquals(EMAIL, saved.get().getEmail());
        assertNull(saved.get().getPasswordHash());
    }

    @Test
    void changedEmailCannotSwitchAccountsOrOverwriteExistingProfile() {
        var owner = bound();
        String differentEmail = "synthetic-different@example.invalid";
        when(users.findByGoogleIssuerAndGoogleSubject(ISSUER, SUBJECT)).thenReturn(Optional.of(owner));
        when(users.existsByEmailIgnoreCase(differentEmail)).thenReturn(true);
        assertEquals(41L, signIn(SUBJECT, differentEmail).accountId());
        verify(users, never()).existsByEmailIgnoreCase(anyString());
        verify(users, never()).saveAndFlush(any());
        assertEquals(EMAIL, owner.getEmail());
        assertEquals("Saved name", owner.getName());
        assertEquals("/uploads/saved-profile.png", owner.getPictureUrl());
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "legacy-google", "different-bound-subject", "case-distinct-bound-subject"})
    void emailCollisionNeverLinksOrMutatesAnExistingAccount(String scenario) {
        var account = bound();
        String incoming = "different-subject";
        switch (scenario) {
            case "local" -> {
                account.setAuthProvider("LOCAL");
                account.setGoogleIssuer(null);
                account.setGoogleSubject(null);
                account.setPasswordHash("synthetic-internal-hash");
                account.setRole("ADMIN");
            }
            case "legacy-google" -> {
                account.setGoogleIssuer(null);
                account.setGoogleSubject(null);
            }
            case "case-distinct-bound-subject" -> incoming = SUBJECT.toLowerCase(java.util.Locale.ROOT);
        }
        when(users.existsByEmailIgnoreCase(EMAIL)).thenReturn(true);
        String submitted = incoming;
        assertThrows(OAuth2AuthenticationException.class, () -> signIn(submitted, EMAIL));
        verify(users, never()).saveAndFlush(any());
        assertEquals(EMAIL, account.getEmail());
        assertEquals("Saved name", account.getName());
        assertEquals(scenario.equals("local") ? "LOCAL" : "GOOGLE", account.getAuthProvider());
        assertEquals(scenario.equals("local") ? "synthetic-internal-hash" : null, account.getPasswordHash());
        assertEquals(scenario.equals("local") ? "ADMIN" : "STUDENT", account.getRole());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"BANNED", "TEMP_BLOCKED", "UNKNOWN", "active"})
    void inactiveBoundAccountsAreRejectedWithoutWrites(String status) {
        var account = bound();
        account.setStatus(status);
        when(users.findByGoogleIssuerAndGoogleSubject(ISSUER, SUBJECT)).thenReturn(Optional.of(account));
        assertThrows(OAuth2AuthenticationException.class, () -> signIn(SUBJECT, EMAIL));
        verify(users, never()).saveAndFlush(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"wrong-provider", "wrong-case-subject"})
    void invalidBoundAccountCannotAuthenticateEvenIfRepositoryReturnsIt(String scenario) {
        var account = bound();
        if (scenario.equals("wrong-provider")) account.setAuthProvider("LOCAL");
        else account.setGoogleSubject(SUBJECT.toLowerCase(java.util.Locale.ROOT));
        when(users.findByGoogleIssuerAndGoogleSubject(ISSUER, SUBJECT)).thenReturn(Optional.of(account));
        assertThrows(OAuth2AuthenticationException.class, () -> signIn(SUBJECT, EMAIL));
        verify(users, never()).saveAndFlush(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"issuer", "registration", "missing-subject", "blank-subject", "long-subject",
            "invalid-subject", "missing-email", "bad-email", "missing-verification", "unverified", "string-verification"})
    void invalidIdentityClaimsAreRejectedBeforeAnyDatabaseAccess(String scenario) {
        var claims = claims(SUBJECT, EMAIL);
        String registration = "google";
        switch (scenario) {
            case "issuer" -> claims.put("iss", "https://issuer.example.invalid");
            case "registration" -> registration = "unknown";
            case "missing-subject" -> claims.remove("sub");
            case "blank-subject" -> claims.put("sub", "  ");
            case "long-subject" -> claims.put("sub", "a".repeat(256));
            case "invalid-subject" -> claims.put("sub", "synthetic subjects have no whitespace");
            case "missing-email" -> claims.remove("email");
            case "bad-email" -> claims.put("email", "not an email");
            case "missing-verification" -> claims.remove("email_verified");
            case "unverified" -> claims.put("email_verified", false);
            case "string-verification" -> claims.put("email_verified", "true");
        }
        var request = request(registration, claims);
        assertThrows(OAuth2AuthenticationException.class, () -> service.loadUser(request));
        verifyNoInteractions(users);
    }

    @Test
    void persistedApplicationAccountIdIsRequiredToAuthenticate() {
        when(users.saveAndFlush(any(AppUser.class))).thenAnswer(call -> call.getArgument(0));
        assertThrows(OAuth2AuthenticationException.class, () -> signIn(SUBJECT, EMAIL));
    }

    @Test
    void concurrentOnboardingLosesSafelyAndFreshRetryUsesExactBinding() throws Exception {
        var bothAtInsert = new CyclicBarrier(2);
        var persisted = new AtomicReference<AppUser>();
        when(users.saveAndFlush(any(AppUser.class))).thenAnswer(call -> {
            bothAtInsert.await(5, TimeUnit.SECONDS);
            var candidate = call.getArgument(0, AppUser.class);
            candidate.setId(41L);
            if (persisted.compareAndSet(null, candidate)) return candidate;
            throw new DataIntegrityViolationException("Synthetic unique-index collision");
        });
        when(users.findByGoogleIssuerAndGoogleSubject(ISSUER, SUBJECT))
                .thenAnswer(call -> Optional.ofNullable(persisted.get()));
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(this::attemptOnboarding);
            var second = executor.submit(this::attemptOnboarding);
            assertNotEquals(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        }
        verify(users, times(2)).existsByEmailIgnoreCase(EMAIL);
        assertEquals(41L, signIn(SUBJECT, EMAIL).accountId());
        verify(users, times(2)).saveAndFlush(any());
        verify(users, never()).findByEmail(anyString());
    }

    private boolean attemptOnboarding() {
        try {
            return signIn(SUBJECT, EMAIL).accountId() == 41L;
        } catch (OAuth2AuthenticationException denied) {
            assertEquals("google_sign_in_denied", denied.getError().getErrorCode());
            return false;
        }
    }

    private GoogleAccountPrincipal signIn(String subject, String email) {
        return assertInstanceOf(GoogleAccountPrincipal.class, service.loadUser(request("google", claims(subject, email))));
    }

    static Map<String, Object> claims(String subject, String email) {
        return new HashMap<>(Map.of("iss", ISSUER, "sub", subject, "email", email, "email_verified", true,
                "name", "Synthetic student", "role", "ADMIN"));
    }

    static ClientRegistration registration(String id, String... scopes) {
        return ClientRegistration.withRegistrationId(id).clientId("synthetic-client")
                .clientSecret("synthetic-client-secret").authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .authorizationUri("https://provider.example.invalid/authorize")
                .tokenUri("https://provider.example.invalid/token")
                .jwkSetUri("https://provider.example.invalid/jwks").issuerUri(ISSUER).scope(scopes).build();
    }

    private static OidcUserRequest request(String registration, Map<String, Object> claims) {
        var now = Instant.now();
        return new OidcUserRequest(registration(registration, "openid", "email"),
                new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "synthetic-access", now, now.plusSeconds(60)),
                new OidcIdToken("synthetic-id-token", now, now.plusSeconds(60), claims));
    }

    private static AppUser bound() {
        var account = new AppUser();
        account.setId(41L);
        account.setEmail(EMAIL);
        account.setName("Saved name");
        account.setPictureUrl("/uploads/saved-profile.png");
        account.setRole("STUDENT");
        account.setStatus("ACTIVE");
        account.setAuthProvider("GOOGLE");
        account.setGoogleIssuer(ISSUER);
        account.setGoogleSubject(SUBJECT);
        return account;
    }
}
