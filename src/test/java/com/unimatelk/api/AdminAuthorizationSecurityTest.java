package com.unimatelk.api;

import com.unimatelk.config.AppProps;
import com.unimatelk.config.CustomOAuth2UserService;
import com.unimatelk.config.SecurityConfig;
import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Profile;
import com.unimatelk.domain.Report;
import com.unimatelk.domain.ReportStatus;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.support.TestAccountSessions;
import com.unimatelk.repo.ProfileRepository;
import com.unimatelk.repo.ReportRepository;
import com.unimatelk.service.AdminService;
import com.unimatelk.service.CurrentUserService;
import com.unimatelk.service.MatchRequestService;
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
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.client.RestTemplate;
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
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@SpringJUnitWebConfig(AdminAuthorizationSecurityTest.Fixture.class)
@TestPropertySource(properties = {
        "app.admin-emails=synthetic-admin@example.invalid",
        "app.approved-admin-account-ids=41"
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
            PublicProfileController.class, CurrentUserService.class, CustomOAuth2UserService.class,
            GlobalExceptionHandler.class, AdminService.class, AppProps.class})
    @ComponentScan(basePackageClasses = CurrentUserService.class, useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(type = FilterType.REGEX,
                    pattern = "com[.]unimatelk[.]service[.]AdminAuthorization"))
    static class Fixture {}

    @Autowired WebApplicationContext context;
    @Autowired CurrentUserService current;
    @Autowired CustomOAuth2UserService oauthService;
    @MockitoBean AppUserRepository users;
    @MockitoBean ReportRepository reports;
    @MockitoBean ProfileRepository profiles;
    @MockitoBean MatchRequestService matches;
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
                () -> current.requireUser(TestAccountSessions.google(EMAIL, true)));
        verify(users, never()).save(any());
    }

    @Test
    void oauthProvisioningIgnoresAllowlistAndUnverifiedAttributes() {
        when(users.save(any(AppUser.class))).thenAnswer(call -> call.getArgument(0));
        String userInfoUri = "https://provider.example.invalid/userinfo";
        var registration = ClientRegistration.withRegistrationId("google")
                .clientId("synthetic-client").authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .authorizationUri("https://provider.example.invalid/authorize")
                .tokenUri("https://provider.example.invalid/token").userInfoUri(userInfoUri)
                .userNameAttributeName("email").build();
        var rest = new RestTemplate();
        var server = MockRestServiceServer.bindTo(rest).build();
        oauthService.setRestOperations(rest);
        server.expect(requestTo(userInfoUri)).andRespond(withSuccess("""
                {"email":"synthetic-admin@example.invalid","email_verified":false,"role":"ADMIN"}
                """, APPLICATION_JSON));

        var principal = oauthService.loadUser(new OAuth2UserRequest(registration,
                new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "synthetic-token", null, null)));

        verify(users).save(argThat(user -> "STUDENT".equals(user.getRole())));
        assertFalse(principal.getAuthorities().containsAll(ADMIN_AUTHORITY));
        server.verify();
    }

    @Test
    void approvedLocalAdminCanUseBothFamiliesButGrantedRoleAloneDoesNotConferAccess() throws Exception {
        var admin = account(41L, "ADMIN");
        var session = login(admin);
        when(users.findAll()).thenReturn(List.of(admin));
        when(reports.findByStatusFetched(eq(ReportStatus.OPEN), any())).thenReturn(Page.empty());
        mvc.perform(get("/api/admin/users").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(41));
        mvc.perform(get("/api/admin/reports").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray());
        var report = new Report();
        when(reports.findById(7L)).thenReturn(Optional.of(report));
        mvc.perform(post("/api/admin/reports/7/resolve").session(session).with(csrf())).andExpect(status().isOk());
        assertEquals(41L, report.getResolvedByUserId());
        verify(reports).save(report);

        var target = account(42L, "STUDENT");
        when(users.findById(42L)).thenReturn(Optional.of(target));
        mvc.perform(roleUpdate("ADMIN").session(session)).andExpect(status().isOk());
        assertEquals("ADMIN", target.getRole());
        var targetSession = login(target);
        mvc.perform(get("/api/admin/users").session(targetSession)).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/reports").session(targetSession)).andExpect(status().isForbidden());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "ROLE_ADMIN", "SUPERADMIN", "admin", "ADMIN STUDENT"})
    void rejectsInvalidRoleMutation(String role) throws Exception {
        var session = login(account(41L, "ADMIN"));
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
        verify(users, never()).findAll();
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
        return user;
    }
}
