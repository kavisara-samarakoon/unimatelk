package com.unimatelk.config;

import com.unimatelk.api.AuthController;
import com.unimatelk.api.CsrfController;
import com.unimatelk.api.LocalAuthController;
import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.GoogleAccountPrincipal;
import com.unimatelk.service.AdminAuthorization;
import com.unimatelk.service.CurrentUserService;
import com.unimatelk.support.TestAccountSessions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoderFactory;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.unimatelk.config.GoogleOidcUserServiceTest.*;
import static com.unimatelk.security.GoogleAccountPrincipal.ISSUER;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.security.web.WebAttributes.AUTHENTICATION_EXCEPTION;
import static org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@SpringJUnitWebConfig(GoogleOidcFlowSecurityTest.Fixture.class)
class GoogleOidcFlowSecurityTest {
    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, GoogleOidcUserService.class, CurrentUserService.class,
            AdminAuthorization.class, AuthController.class, CsrfController.class, LocalAuthController.class})
    static class Fixture {
        @Bean
        InMemoryClientRegistrationRepository registrations() {
            return new InMemoryClientRegistrationRepository(registration("google", "openid", "email"),
                    registration("plain", "email"));
        }
    }

    @Autowired WebApplicationContext context;
    @MockitoBean AppUserRepository users;
    @MockitoBean OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> tokenExchange;
    @MockitoBean JwtDecoderFactory<ClientRegistration> decoderFactory;
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = webAppContextSetup(context).apply(springSecurity()).build();
        when(tokenExchange.getTokenResponse(any())).thenReturn(tokenResponse());
    }

    @Test
    void oidcCallbackSelectsBindingServiceAndKeepsSpringSessionAndCsrfBehavior() throws Exception {
        var anonymousCsrf = mvc.perform(get("/api/csrf")).andExpect(status().isOk()).andReturn().getResponse();
        var csrf = anonymousCsrf.getCookie("XSRF-TOKEN");
        assertNotNull(csrf);
        var start = begin("google");
        String oldId = start.session().getId();
        decode(start.nonce());
        assignGoogleAccountId();

        var result = mvc.perform(callback("google", start).cookie(csrf)).andReturn();
        assertEquals("/home.html", result.getResponse().getRedirectedUrl(),
                () -> String.valueOf(start.session().getAttribute(AUTHENTICATION_EXCEPTION)));
        cookie().maxAge("XSRF-TOKEN", 0).match(result);
        assertNotEquals(oldId, start.session().getId());
        var security = (org.springframework.security.core.context.SecurityContext)
                start.session().getAttribute(SPRING_SECURITY_CONTEXT_KEY);
        var principal = assertInstanceOf(GoogleAccountPrincipal.class, security.getAuthentication().getPrincipal());
        assertEquals(41L, principal.accountId());
        verify(users).findByGoogleIssuerAndGoogleSubject(ISSUER, SUBJECT);
        verify(users).saveAndFlush(argThat(user -> SUBJECT.equals(user.getGoogleSubject())
                && "STUDENT".equals(user.getRole())));

        mvc.perform(get("/api/me").session(start.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(41))
                .andExpect(jsonPath("$.approvedAdmin").value(false))
                .andExpect(jsonPath("$.googleSubject").doesNotExist());
        var refreshed = mvc.perform(get("/api/csrf").session(start.session()))
                .andExpect(status().isOk()).andReturn().getResponse();
        var refreshedCookie = refreshed.getCookie("XSRF-TOKEN");
        assertNotNull(refreshedCookie);
        assertNotEquals(csrf.getValue(), refreshedCookie.getValue());
        var mapper = JsonMapper.builder().build();
        var oldToken = mapper.readTree(anonymousCsrf.getContentAsString());
        var newToken = mapper.readTree(refreshed.getContentAsString());
        mvc.perform(post("/logout").session(start.session()).cookie(refreshedCookie)
                        .header(oldToken.path("headerName").asString(), oldToken.path("token").asString()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/logout").session(start.session()).cookie(refreshedCookie)
                        .header(newToken.path("headerName").asString(), newToken.path("token").asString()))
                .andExpect(redirectedUrl("/index.html"));
        assertTrue(start.session().isInvalid());
    }

    @Test
    void springNonceCheckRejectsCallbackBeforeProvisioning() throws Exception {
        var start = begin("google");
        decode("wrong-nonce");
        mvc.perform(callback("google", start)).andExpect(redirectedUrl("/login?error"));
        assertNull(start.session().getAttribute(SPRING_SECURITY_CONTEXT_KEY));
        verifyNoInteractions(users);
    }

    @Test
    void springStateCheckRejectsCallbackBeforeTokenExchange() throws Exception {
        var start = begin("google");
        mvc.perform(get("/login/oauth2/code/google").session(start.session())
                        .param("code", "synthetic-code").param("state", "wrong-state"))
                .andExpect(redirectedUrl("/login?error"));
        verifyNoInteractions(users, tokenExchange, decoderFactory);
    }

    @Test
    void signedInSessionCannotStartOrCompleteGoogleSignIn() throws Exception {
        var start = begin("google");
        var local = new SecurityContextImpl(TestAccountSessions.local(7L, "synthetic-local@example.invalid"));
        start.session().setAttribute(SPRING_SECURITY_CONTEXT_KEY, local);
        String id = start.session().getId();
        mvc.perform(get("/oauth2/authorization/google").session(start.session())).andExpect(status().isConflict());
        mvc.perform(callback("google", start)).andExpect(status().isConflict());
        assertEquals(id, start.session().getId());
        assertSame(local, start.session().getAttribute(SPRING_SECURITY_CONTEXT_KEY));
        verifyNoInteractions(users, tokenExchange, decoderFactory);
    }

    @Test
    void plainOauthCallbackCannotCreateAnAccountOrAuthenticate() throws Exception {
        var start = begin("plain");
        mvc.perform(callback("plain", start)).andExpect(redirectedUrl("/login?error"));
        assertNull(start.session().getAttribute(SPRING_SECURITY_CONTEXT_KEY));
        verify(tokenExchange).getTokenResponse(any());
        verifyNoInteractions(users, decoderFactory);
    }

    @Test
    void overlappingLocalLoginCannotReplaceSuccessfulGoogleCallback() throws Exception {
        var start = begin("google");
        decode(start.nonce());
        assignGoogleAccountId();
        var exchanging = new CountDownLatch(1);
        var allowExchange = new CountDownLatch(1);
        var checkingLocalCredentials = new CountDownLatch(1);
        when(tokenExchange.getTokenResponse(any())).thenAnswer(call -> {
            exchanging.countDown();
            assertTrue(allowExchange.await(5, TimeUnit.SECONDS));
            return tokenResponse();
        });
        var local = new AppUser();
        local.setId(7L);
        local.setEmail("synthetic-local@example.invalid");
        local.setAuthProvider("LOCAL");
        local.setStatus("ACTIVE");
        local.setPasswordHash(new BCryptPasswordEncoder(4).encode("Synthetic-password-123"));
        when(users.findByEmail(local.getEmail())).thenAnswer(call -> {
            checkingLocalCredentials.countDown();
            return Optional.of(local);
        });

        try (var workers = Executors.newFixedThreadPool(2)) {
            var google = workers.submit(() -> mvc.perform(callback("google", start))
                    .andExpect(redirectedUrl("/home.html")).andReturn());
            try {
                assertTrue(exchanging.await(5, TimeUnit.SECONDS));
                var competingLogin = workers.submit(() -> mvc.perform(post("/api/auth/login").session(start.session())
                                .with(csrf()).contentType(APPLICATION_JSON).content("""
                                {"email":"synthetic-local@example.invalid","password":"Synthetic-password-123"}
                                """))
                        .andExpect(status().isConflict()).andReturn());
                assertTrue(checkingLocalCredentials.await(5, TimeUnit.SECONDS));
                allowExchange.countDown();
                google.get(10, TimeUnit.SECONDS);
                competingLogin.get(10, TimeUnit.SECONDS);
            } finally {
                allowExchange.countDown();
            }
        }
        verify(users, never()).save(any());
        mvc.perform(get("/api/me").session(start.session())).andExpect(jsonPath("$.id").value(41));
    }

    private void assignGoogleAccountId() {
        when(users.saveAndFlush(any(AppUser.class))).thenAnswer(call -> {
            var account = call.getArgument(0, AppUser.class);
            account.setId(41L);
            when(users.findById(41L)).thenReturn(Optional.of(account));
            return account;
        });
    }

    private static OAuth2AccessTokenResponse tokenResponse() {
        return OAuth2AccessTokenResponse.withToken("synthetic-access")
                .tokenType(OAuth2AccessToken.TokenType.BEARER).expiresIn(300).scopes(Set.of("openid", "email"))
                .additionalParameters(Map.of("id_token", "synthetic-id-token")).build();
    }

    private void decode(String nonce) {
        var now = Instant.now();
        var claims = claims(SUBJECT, EMAIL);
        claims.put("aud", List.of("synthetic-client"));
        claims.put("nonce", nonce);
        var jwt = new Jwt("synthetic-id-token", now, now.plusSeconds(300), Map.of("alg", "RS256"), claims);
        when(decoderFactory.createDecoder(any(ClientRegistration.class))).thenReturn(value -> jwt);
    }

    private Flow begin(String registration) throws Exception {
        var result = mvc.perform(get("/oauth2/authorization/" + registration))
                .andExpect(status().is3xxRedirection()).andReturn();
        var query = UriComponentsBuilder.fromUriString(result.getResponse().getRedirectedUrl()).build().getQueryParams();
        assertNotNull(query.getFirst("state"));
        return new Flow((MockHttpSession) result.getRequest().getSession(false),
                decoded(query.getFirst("state")), decoded(query.getFirst("nonce")));
    }

    private static String decoded(String value) {
        return value == null ? null : UriUtils.decode(value, StandardCharsets.UTF_8);
    }

    private static MockHttpServletRequestBuilder callback(String registration, Flow start) {
        return get("/login/oauth2/code/" + registration).session(start.session())
                .param("state", start.state()).param("code", "synthetic-code").with(request -> {
                    request.setRequestedSessionId(start.session().getId());
                    request.setRequestedSessionIdValid(true);
                    return request;
                });
    }

    private record Flow(MockHttpSession session, String state, String nonce) {}
}
