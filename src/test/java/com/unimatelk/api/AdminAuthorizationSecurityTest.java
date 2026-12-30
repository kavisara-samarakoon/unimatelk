package com.unimatelk.api;

import com.unimatelk.support.StaffMfaTestFixtures;
import com.unimatelk.audit.PrivilegedAudit;

import com.unimatelk.config.AppProps;
import com.unimatelk.config.SecurityConfig;
import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Profile;
import com.unimatelk.domain.Report;
import com.unimatelk.domain.ReportStatus;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.repo.BlockRepository;
import com.unimatelk.support.TestAccountSessions;
import com.unimatelk.repo.ProfileRepository;
import com.unimatelk.repo.ReportRepository;
import com.unimatelk.service.AdminService;
import com.unimatelk.service.CurrentUserService;
import com.unimatelk.service.MatchRequestService;
import com.unimatelk.service.ProfileVisibility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@SpringJUnitWebConfig(AdminAuthorizationSecurityTest.Fixture.class)
@TestPropertySource(properties = {
        "app.admin-emails=synthetic-admin@example.invalid",
        "app.approved-admin-account-ids=5,41"
})
class AdminAuthorizationSecurityTest {
    private static final String EMAIL = "synthetic-admin@example.invalid";
    private static final String PASSWORD = "Synthetic-password-123";
    private static final String HASH = new BCryptPasswordEncoder(4).encode(PASSWORD);
    private static final List<SimpleGrantedAuthority> ADMIN_AUTHORITY = List.of(new SimpleGrantedAuthority("ROLE_ADMIN"));

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, LocalAuthController.class, AdminController.class, AdminReportController.class,
            PublicProfileController.class, CurrentUserService.class, ProfileVisibility.class,
            GlobalExceptionHandler.class, AdminService.class, AppProps.class, StaffMfaTestFixtures.VerifiedFactors.class,
            StaffMfaTestFixtures.DisposableApprovals.class})
    @ComponentScan(basePackageClasses = CurrentUserService.class, useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(type = FilterType.REGEX,
                    pattern = "com[.]unimatelk[.]service[.]AdminAuthorization"))
    static class Fixture {}

    @Autowired WebApplicationContext context;
    @Autowired CurrentUserService current;
    @MockitoBean PrivilegedAudit audit;
    @MockitoBean AppUserRepository users;
    @MockitoBean ReportRepository reports;
    @MockitoBean com.unimatelk.repo.ModerationCaseRepository cases;
    @MockitoBean ProfileRepository profiles;
    @MockitoBean MatchRequestService matches;
    @MockitoBean BlockRepository blocks;
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void localSignupAndCurrentUserResolutionKeepAllowlistedAccountAStudent() throws Exception {
        when(users.save(any(AppUser.class))).thenAnswer(call -> {
            AppUser saved = call.getArgument(0);
            saved.setId(41L);
            return saved;
        });
        mvc.perform(post("/api/auth/signup").with(csrf()).contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"synthetic-admin@example.invalid","name":"Synthetic","password":"Synthetic-password-123"}
                                """))
                .andExpect(status().isOk());
        var saved = ArgumentCaptor.forClass(AppUser.class);
        verify(users).save(saved.capture());
        assertEquals("STUDENT", saved.getValue().getRole());
        when(users.findById(41L)).thenReturn(Optional.of(saved.getValue()));
        assertEquals("STUDENT", current.requireUser(TestAccountSessions.local(41L, EMAIL)).getRole());
    }

    @Test
    void currentUserResolutionDoesNotProvisionMissingAccounts() {
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> current.requireUser(TestAccountSessions.legacyGoogle(EMAIL, true)));
        verify(users, never()).save(any());
    }

    @Test
    void approvedLocalAdminCanModerateButCannotChangeAdministratorMembership() throws Exception {
        var admin = account(41L, "ADMIN");
        var session = login(admin);
        when(users.searchForAdministration(eq(""), isNull(), isNull(), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(admin)));
        when(reports.findByStatusFetched(eq(ReportStatus.OPEN), any())).thenReturn(Page.empty());
        mvc.perform(get("/api/admin/users").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(41))
                .andExpect(jsonPath("$.items[0].eligibleForAdminAccess").value(true));
        mvc.perform(get("/api/admin/reports").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray());
        var report = new Report();
        when(reports.findByIdForUpdate(7L)).thenReturn(Optional.of(report));
        mvc.perform(post("/api/admin/reports/7/resolve").session(session).with(csrf())).andExpect(status().isOk());
        assertEquals(41L, report.getResolvedByUserId());
        verify(reports).save(report);

        var target = account(42L, "STUDENT");
        when(users.findById(42L)).thenReturn(Optional.of(target));
        when(users.lockById(42L)).thenReturn(Optional.of(target));
        mvc.perform(get("/api/admin/users/42").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("STUDENT"))
                .andExpect(jsonPath("$.eligibleForAdminAccess").value(false));
        mvc.perform(roleUpdate("ADMIN").session(session)).andExpect(status().isForbidden());
        assertEquals("STUDENT", target.getRole());
        mvc.perform(get("/api/admin/users/42").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("STUDENT"))
                .andExpect(jsonPath("$.eligibleForAdminAccess").value(false));
        var targetSession = login(target);
        mvc.perform(get("/api/admin/users").session(targetSession)).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/reports").session(targetSession)).andExpect(status().isForbidden());
    }

    @Test
    void deletedUserIsVisibleAsHistoryButBothMutationsAreRejected() throws Exception {
        var session = login(account(5L, "ADMIN"));
        var tombstone = new AppUser();
        tombstone.setId(42L);
        tombstone.setName("Deleted account");
        tombstone.setRole("STUDENT");
        tombstone.setStatus("DELETED");
        tombstone.setAuthProvider(null);
        when(users.findById(42L)).thenReturn(Optional.of(tombstone));
        when(users.lockById(42L)).thenReturn(Optional.of(tombstone));
        when(users.searchForAdministration(eq(""), eq("DELETED"), isNull(), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(tombstone)));

        mvc.perform(get("/api/admin/users").param("status", "DELETED").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].status").value("DELETED"));
        mvc.perform(get("/api/admin/users/42").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DELETED"))
                .andExpect(jsonPath("$.meetsAdminMembershipRequirements").value(false));

        clearInvocations(users);
        mvc.perform(roleUpdate("ADMIN").session(session))
                .andExpect(status().isConflict())
                .andExpect(content().json("{\"code\":\"ACCOUNT_DELETED\"}", org.springframework.test.json.JsonCompareMode.STRICT));
        mvc.perform(patch("/api/admin/users/42/status").session(session).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ACCOUNT_DELETED"));
        verify(users, never()).save(any());
        verify(users, never()).saveAndFlush(any());
        assertEquals("DELETED", tombstone.getStatus());
        assertEquals("STUDENT", tombstone.getRole());
    }

    @Test
    void administratorGrantUsesTheSameEligibilityAsTheDirectory() throws Exception {
        var session = login(account(5L, "ADMIN"));
        var target = account(42L, "STUDENT");
        when(users.findById(42L)).thenReturn(Optional.of(target));
        when(users.lockById(42L)).thenReturn(Optional.of(target));

        mvc.perform(get("/api/admin/users/42").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.meetsAdminMembershipRequirements").value(true))
                .andExpect(jsonPath("$.eligibleForAdminAccess").value(false));

        target.setAuthProvider("GOOGLE");
        target.setPasswordHash(null);
        mvc.perform(get("/api/admin/users/42").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authProvider").value("GOOGLE"))
                .andExpect(jsonPath("$.meetsAdminMembershipRequirements").value(false));
        clearInvocations(users);
        mvc.perform(roleUpdate("ADMIN").session(session))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ADMIN_MEMBERSHIP_INELIGIBLE"))
                .andExpect(jsonPath("$.message").doesNotHaveJsonPath());
        verify(users, never()).saveAndFlush(any());
        assertEquals("STUDENT", target.getRole());
    }

    @Test
    void staleLocalCredentialVersionCannotAuthorizeAdminOperations() throws Exception {
        var admin = account(41L, "ADMIN");
        var session = login(admin);
        admin.replacePassword("synthetic-replacement-hash", java.time.Instant.EPOCH);
        clearInvocations(users, reports);
        deniedAcrossBothFamilies(session, 401);
        verify(users, never()).searchForAdministration(any(), any(), any(), any());
        verifyNoInteractions(reports);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "MAIN_ADMIN", "ROLE_ADMIN", "SUPERADMIN", "admin", "ADMIN STUDENT"})
    void rejectsInvalidRoleMutation(String role) throws Exception {
        var session = login(account(5L, "ADMIN"));
        var target = account(42L, "STUDENT");
        when(users.findById(42L)).thenReturn(Optional.of(target));
        clearInvocations(users);
        mvc.perform(roleUpdate(role).session(session)).andExpect(status().isBadRequest());
        assertEquals("STUDENT", target.getRole());
        verify(users, never()).findById(42L);
        verify(users, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "BANNED", "TEMP_BLOCKED", "bogus", "STUDENT", "SUPERADMIN", "admin"})
    void deniesCurrentDatabaseStateEvenWithStaleAdminAuthority(String value) throws Exception {
        var admin = account(41L, "ADMIN");
        var session = login(admin);
        switch (value) {
            case "missing" -> when(users.findById(41L)).thenReturn(Optional.empty());
            case "STUDENT", "SUPERADMIN", "admin" -> admin.setRole(value);
            default -> admin.setStatus(value);
        }
        when(reports.findByStatusFetched(eq(ReportStatus.OPEN), any())).thenReturn(Page.empty());
        clearInvocations(users, reports);
        deniedAcrossBothFamilies(session, value.equals("missing") ? 401 : 403);
        verify(users, never()).searchForAdministration(any(), any(), any(), any());
        verify(users, never()).findById(42L);
        verify(users, never()).save(any());
        verifyNoInteractions(reports);
    }

    @Test
    void anonymousUnsupportedGoogleAndMalformedLocalSessionsCannotReadOrWrite() throws Exception {
        mvc.perform(get("/api/admin/users")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/reports")).andExpect(status().isUnauthorized());
        var admin = account(41L, "ADMIN");
        when(users.findByEmail(EMAIL)).thenReturn(Optional.of(admin));
        when(users.findById(41L)).thenReturn(Optional.of(admin));
        var unsupported = UsernamePasswordAuthenticationToken.authenticated(EMAIL, null, ADMIN_AUTHORITY);
        var google = new OAuth2AuthenticationToken(providerPrincipal(), ADMIN_AUTHORITY, "google");
        var providerUsingLocalName = new OAuth2AuthenticationToken(providerPrincipal(), ADMIN_AUTHORITY, "local");
        var malformed = new OAuth2AuthenticationToken(
                new DefaultOAuth2User(ADMIN_AUTHORITY, Map.of("name", "Synthetic"), "name"), ADMIN_AUTHORITY, "local");
        for (var auth : List.of(unsupported, google, providerUsingLocalName, malformed)) {
            var requestAuth = authentication(auth);
            mvc.perform(get("/api/admin/users").with(requestAuth)).andExpect(status().isUnauthorized());
            mvc.perform(get("/api/admin/reports").with(requestAuth)).andExpect(status().isUnauthorized());
            mvc.perform(roleUpdate("ADMIN").with(requestAuth)).andExpect(status().isUnauthorized());
            mvc.perform(post("/api/admin/reports/7/resolve").with(requestAuth).with(csrf()))
                    .andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(users, reports);
    }

    @Test
    void historicalAdminCannotReadProfileContactDetailsAsAnAdministrator() throws Exception {
        var historical = account(42L, "ADMIN");
        var session = login(historical);
        var profile = new Profile();
        profile.setUser(account(77L, "STUDENT"));
        profile.setPhone("synthetic-contact");
        when(profiles.findByUserId(77L)).thenReturn(Optional.of(profile));
        mvc.perform(get("/api/profiles/77").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.phone").doesNotExist());
    }

    private void deniedAcrossBothFamilies(MockHttpSession session, int expectedStatus) throws Exception {
        mvc.perform(get("/api/admin/users").session(session)).andExpect(status().is(expectedStatus));
        mvc.perform(get("/api/admin/reports").session(session)).andExpect(status().is(expectedStatus));
        mvc.perform(roleUpdate("ADMIN").session(session)).andExpect(status().is(expectedStatus));
        mvc.perform(patch("/api/admin/users/42/status").session(session).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"status\":\"BANNED\"}"))
                .andExpect(status().is(expectedStatus));
        mvc.perform(post("/api/admin/reports/7/resolve").session(session).with(csrf()))
                .andExpect(status().is(expectedStatus));
    }

    private MockHttpSession login(AppUser user) throws Exception {
        when(users.findByEmail(user.getEmail())).thenReturn(Optional.of(user));
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        var state = mock(AppUserRepository.AccountState.class);
        when(state.getStatus()).thenAnswer(call -> user.getStatus());
        when(state.getRole()).thenAnswer(call -> user.getRole());
        when(state.getCredentialVersion()).thenAnswer(call -> user.getCredentialVersion());
        when(users.lockAccountState(user.getId())).thenReturn(Optional.of(state));
        when(users.lockById(user.getId())).thenReturn(Optional.of(user));
        var result = mvc.perform(post("/api/auth/login").with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(user.getEmail(), PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    private static MockHttpServletRequestBuilder roleUpdate(String role) {
        return patch("/api/admin/users/42/role").with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"role\":\"%s\"}".formatted(role));
    }

    private static DefaultOAuth2User providerPrincipal() {
        return new DefaultOAuth2User(ADMIN_AUTHORITY, Map.of("email", EMAIL, "accountId", 41L), "email");
    }

    private static AppUser account(long id, String role) {
        var user = new AppUser();
        user.setId(id);
        user.setEmail(id == 41L ? EMAIL : "synthetic-" + id + "@example.invalid");
        user.setName("Synthetic");
        user.setRole(role);
        user.setStatus("ACTIVE");
        user.setAuthProvider("LOCAL");
        user.setPasswordHash(HASH);
        StaffMfaTestFixtures.verifiedMailbox(user);
        return user;
    }
}
