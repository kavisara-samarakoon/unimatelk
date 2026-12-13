package com.unimatelk.api;

import com.unimatelk.support.StaffMfaTestFixtures;
import com.unimatelk.config.SecurityConfig;
import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.repo.MatchRequestRepository;
import com.unimatelk.service.AdminAuthorization;
import com.unimatelk.service.CurrentUserService;
import com.unimatelk.service.SafetyService;
import com.unimatelk.support.TestAccountSessions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.time.Instant;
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

@SpringJUnitWebConfig(CurrentUserSecurityTest.Fixture.class)
@TestPropertySource(properties = "app.approved-admin-account-ids=41")
class CurrentUserSecurityTest {
    private static final String EMAIL = "synthetic-viewer@example.invalid";

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, AuthController.class, FriendController.class, ReportController.class,
            CurrentUserService.class, AdminAuthorization.class, GlobalExceptionHandler.class,
            StaffMfaTestFixtures.VerifiedFactors.class, StaffMfaTestFixtures.DisposableApprovals.class})
    static class Fixture {}

    @Autowired WebApplicationContext context;
    @MockitoBean AppUserRepository users;
    @MockitoBean MatchRequestRepository requests;
    @MockitoBean SafetyService safety;
    private MockMvc mvc;
    private AppUser account;

    @BeforeEach
    void setup() {
        mvc = webAppContextSetup(context).apply(springSecurity()).build();
        account = new AppUser();
        account.setId(41L);
        account.setEmail(EMAIL);
        account.setAuthProvider("LOCAL");
        account.setName("Saved profile name");
        account.setPictureUrl("/uploads/saved-profile.png");
        account.setRole("STUDENT");
        StaffMfaTestFixtures.verifiedMailbox(account);
        account.setStatus("ACTIVE");
        account.setLastActiveAt(Instant.EPOCH);
        account.setPasswordHash("synthetic-internal-hash");
        when(users.findById(41L)).thenReturn(Optional.of(account));
        when(users.findByEmail(EMAIL)).thenReturn(Optional.of(account));
    }

    @Test
    void accountInformationAndOtherRequestsUseTrustedIdAndPreserveProfile() throws Exception {
        var login = authentication(TestAccountSessions.local(41L, EMAIL));
        mvc.perform(get("/api/me").with(login)).andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.id").value(41)).andExpect(jsonPath("$.userId").value(41))
                .andExpect(jsonPath("$.name").value("Saved profile name"))
                .andExpect(jsonPath("$.picture").value("/uploads/saved-profile.png"))
                .andExpect(jsonPath("$.role").value("STUDENT")).andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.approvedAdmin").value(false))
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
        mvc.perform(get("/api/friends").with(login)).andExpect(status().isOk());
        verify(requests).findAcceptedForUser(41L);
        verify(users, times(2)).findById(41L);
        verify(users, never()).findByEmail(anyString());
        verify(users, never()).save(any());
        assertEquals("Saved profile name", account.getName());
        assertEquals("/uploads/saved-profile.png", account.getPictureUrl());
        assertEquals("STUDENT", account.getRole());
        assertEquals("LOCAL", account.getAuthProvider());
        assertEquals(Instant.EPOCH, account.getLastActiveAt());
    }

    @Test
    void effectiveAdminReflectsApprovalAndCurrentDatabaseRole() throws Exception {
        var login = authentication(TestAccountSessions.local(41L, EMAIL));
        account.setRole("ADMIN");
        mvc.perform(get("/api/me").with(login)).andExpect(status().isOk())
                .andExpect(jsonPath("$.approvedAdmin").value(true));

        account.setRole("STUDENT");
        mvc.perform(get("/api/me").with(login)).andExpect(status().isOk())
                .andExpect(jsonPath("$.approvedAdmin").value(false));

        account.setId(42L);
        account.setRole("ADMIN");
        when(users.findById(42L)).thenReturn(Optional.of(account));
        mvc.perform(get("/api/me").with(authentication(TestAccountSessions.local(42L, EMAIL))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("ADMIN"))
                .andExpect(jsonPath("$.approvedAdmin").value(false));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"BANNED", "TEMP_BLOCKED", "UNKNOWN", "active"})
    void inactiveAccountsCannotReadOrWrite(String status) throws Exception {
        account.setStatus(status);
        denyReadsAndWrite(TestAccountSessions.local(41L, EMAIL), 403);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "replacement", "mismatched-id", "mismatched-email", "wrong-provider"})
    void invalidDatabaseIdentityNeverFallsBackOrRecreates(String scenario) throws Exception {
        switch (scenario) {
            case "missing" -> {
                when(users.findById(41L)).thenReturn(Optional.empty());
                when(users.findByEmail(EMAIL)).thenReturn(Optional.empty());
                when(users.save(any(AppUser.class))).thenAnswer(call -> call.getArgument(0));
            }
            case "replacement" -> {
                when(users.findById(41L)).thenReturn(Optional.empty());
                account.setId(42L);
            }
            case "mismatched-id" -> account.setId(42L);
            case "mismatched-email" -> account.setEmail("different@example.invalid");
            case "wrong-provider" -> account.setAuthProvider("GOOGLE");
            default -> fail(scenario);
        }
        denyReadsAndWrite(TestAccountSessions.local(41L, EMAIL), 401);
        verify(users, never()).findByEmail(anyString());
    }

    @Test
    void malformedUnsupportedAndAnonymousSessionsFailClosed() throws Exception {
        var authorities = List.of(new SimpleGrantedAuthority("ROLE_ADMIN"));
        var attributes = Map.<String, Object>of("email", EMAIL);
        var legacy = new OAuth2AuthenticationToken(new DefaultOAuth2User(authorities, attributes, "email"),
                authorities, "local");
        denyReadsAndWrite(legacy, 401);
        denyReadsAndWrite(TestAccountSessions.local(null, EMAIL), 401);
        denyReadsAndWrite(TestAccountSessions.local(-1L, EMAIL), 401);
        denyReadsAndWrite(TestAccountSessions.local(41L, " "), 401);
        mvc.perform(get("/api/me").with(authentication(
                UsernamePasswordAuthenticationToken.authenticated(EMAIL, null, authorities))))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me").with(anonymous())).andExpect(status().isUnauthorized());
        verifyNoInteractions(users);
    }

    @Test
    void verifiedGoogleSessionCannotResolveLocalAccountOrRecreateDeletedAccount() throws Exception {
        var google = TestAccountSessions.google(41L, EMAIL);
        denyReadsAndWrite(google, 401);
        when(users.findById(41L)).thenReturn(Optional.empty());
        denyReadsAndWrite(google, 401);
        verify(users, never()).findByEmail(anyString());
    }

    @Test
    void existingBoundGoogleAccountsHaveNoAdminAccessAndOldSessionsAreRejected() throws Exception {
        TestAccountSessions.bindGoogle(account);
        account.setRole("ADMIN");
        mvc.perform(get("/api/me").with(authentication(TestAccountSessions.google(41L, EMAIL))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Saved profile name"))
                .andExpect(jsonPath("$.approvedAdmin").value(false));
        denyReadsAndWrite(TestAccountSessions.legacyGoogle(EMAIL, true), 401);
        verify(users, never()).findByEmail(EMAIL);
    }

    @Test
    void googleSessionRejectsReboundAccountEvenIfApplicationIdAndEmailMatch() throws Exception {
        TestAccountSessions.bindGoogle(account);
        var session = TestAccountSessions.google(41L, EMAIL);
        account.setGoogleSubject("synthetic-replacement-subject");
        denyReadsAndWrite(session, 401);
        verify(users, never()).findByEmail(anyString());
    }

    private void denyReadsAndWrite(OAuth2AuthenticationToken token, int status) throws Exception {
        var login = authentication(token);
        mvc.perform(get("/api/me").with(login)).andExpect(status().is(status));
        mvc.perform(get("/api/friends").with(login)).andExpect(status().is(status));
        mvc.perform(post("/api/reports/42").with(login).with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"reason\":\"synthetic reason\"}"))
                .andExpect(status().is(status));
        verifyNoInteractions(requests, safety);
        verify(users, never()).save(any());
    }
}
