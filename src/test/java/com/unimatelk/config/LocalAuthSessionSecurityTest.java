package com.unimatelk.config;

import com.unimatelk.api.AuthBodyExceptionHandler;
import com.unimatelk.api.CsrfController;
import com.unimatelk.api.GlobalExceptionHandler;
import com.unimatelk.api.LocalAuthController;
import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.OptimisticLockingFailureException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.json.JsonMapper;

import java.security.Principal;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringJUnitWebConfig(LocalAuthSessionSecurityTest.Fixture.class)
@ExtendWith(OutputCaptureExtension.class)
class LocalAuthSessionSecurityTest {
    private static final String EMAIL = "synthetic-local@example.invalid";
    private static final String PASSWORD = "Synthetic-password-123";
    private static final String PASSWORD_HASH = new BCryptPasswordEncoder().encode(PASSWORD);
    private static final String COOKIE_NAME = "XSRF-TOKEN";
    private static final String LOGIN_BODY = """
            {"email":"%s","password":"%s"}
            """.formatted(EMAIL, PASSWORD);
    private static final String SIGNUP_BODY = """
            {"name":"Synthetic student","email":"%s","password":"%s"}
            """.formatted(EMAIL, PASSWORD);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, LocalAuthController.class, CsrfController.class, GlobalExceptionHandler.class, AuthBodyExceptionHandler.class, SessionProbe.class})
    static class Fixture {}

    @RestController
    static class SessionProbe {
        @PostMapping("/api/test/session")
        String currentUser(Principal principal) {
            return principal.getName();
        }
    }

    @Autowired private WebApplicationContext context;
    @MockitoBean private AppUserRepository users;
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"login", "signup"})
    void successfulAuthenticationRotatesSessionPreservesAttributesAndRenewsCsrf(String endpoint) throws Exception {
        var session = new MockHttpSession();
        var marker = new Object();
        session.setAttribute("syntheticAttribute", marker);
        String previousId = session.getId();
        var before = csrf(session);
        if (endpoint.equals("login")) {
            when(users.findByEmail(EMAIL)).thenReturn(Optional.of(user(EMAIL, "ACTIVE")));
        }

        String body = endpoint.equals("login") ? LOGIN_BODY : SIGNUP_BODY;
        var result = mvc.perform(auth(endpoint, body, session, before))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"ok\":true}", JsonCompareMode.STRICT))
                .andReturn();

        assertSame(session, result.getRequest().getSession(false));
        assertNotEquals(previousId, session.getId());
        assertSame(marker, session.getAttribute("syntheticAttribute"));
        var principal = assertInstanceOf(OAuth2AuthenticationToken.class, authentication(session));
        assertTrue(principal.isAuthenticated());
        assertEquals("local", principal.getAuthorizedClientRegistrationId());
        assertEquals(EMAIL, principal.getPrincipal().getAttribute("email"));
        assertTrue(principal.getAuthorities().stream().anyMatch(role -> role.getAuthority().equals("ROLE_STUDENT")));

        Cookie removed = result.getResponse().getCookie(COOKIE_NAME);
        assertNotNull(removed);
        assertEquals(0, removed.getMaxAge());
        assertEquals("", removed.getValue());
        var after = csrf(session);
        assertNotEquals(before.cookie().getValue(), after.cookie().getValue());
        mvc.perform(post("/api/test/session").session(session).cookie(after.cookie()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/test/session").session(session).cookie(after.cookie()).header(before.header(), before.token()))
                .andExpect(status().isForbidden());
        mvc.perform(after.apply(post("/api/test/session").session(session)))
                .andExpect(status().isOk()).andExpect(content().string(EMAIL));

        var binding = ChatHttpSessionBinding.bind(session);
        assertTrue(binding.active(principal));
        Runnable closeSocket = mock(Runnable.class);
        assertTrue(binding.register(mock(WebSocketSession.class), closeSocket));
        mvc.perform(after.apply(post("/logout").session(session))).andExpect(status().is3xxRedirection());
        assertTrue(session.isInvalid());
        assertFalse(binding.active(principal));
        verify(closeSocket).run();
    }

    @Test
    void loginWithoutExistingSessionCreatesAuthenticatedSession() throws Exception {
        when(users.findByEmail(EMAIL)).thenReturn(Optional.of(user(EMAIL, "ACTIVE")));
        var result = mvc.perform(auth("login", LOGIN_BODY, null, csrf(null)))
                .andExpect(status().isOk()).andReturn();
        var session = (MockHttpSession) result.getRequest().getSession(false);
        assertNotNull(session);
        mvc.perform(csrf(session).apply(post("/api/test/session").session(session)))
                .andExpect(status().isOk()).andExpect(content().string(EMAIL));
    }

    @Test
    void incorrectCredentialsDoNotChangeSession() throws Exception {
        when(users.findByEmail(EMAIL)).thenReturn(Optional.of(user(EMAIL, "ACTIVE")));
        assertRejected("login", LOGIN_BODY.replace(PASSWORD, "Synthetic-incorrect-password"), 401);
        verify(users, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"BANNED", "TEMP_BLOCKED"})
    void blockedAccountsDoNotChangeSession(String accountStatus) throws Exception {
        when(users.findByEmail(EMAIL)).thenReturn(Optional.of(user(EMAIL, accountStatus)));
        assertRejected("login", LOGIN_BODY, 403);
        verify(users, never()).save(any());
    }

    @Test
    void invalidSignupDoesNotChangeSession() throws Exception {
        assertRejected("signup", SIGNUP_BODY.replace(PASSWORD, "short"), 400);
        verifyNoInteractions(users);
    }

    @Test
    void validationRejectsOverlongUtf8AndDoesNotExposeCredentials(CapturedOutput output) throws Exception {
        String sentinel = "SYNTHETIC_CREDENTIAL_SENTINEL";
        var session = new MockHttpSession();
        var token = csrf(session);
        var invalid = mvc.perform(auth("signup", SIGNUP_BODY.replace(PASSWORD, sentinel + "é".repeat(37)), session, token))
                .andExpect(status().isBadRequest()).andReturn();
        assertFalse(invalid.getResponse().getContentAsString().contains(sentinel));

        var bean = mvc.perform(auth("signup", SIGNUP_BODY.replace(EMAIL, "invalid-email"), session, token))
                .andExpect(status().isBadRequest()).andReturn();
        assertFalse(bean.getResponse().getContentAsString().contains(PASSWORD));

        var malformed = mvc.perform(auth("login", LOGIN_BODY.replace("\"" + PASSWORD + "\"", sentinel), session, token))
                .andExpect(status().isBadRequest()).andReturn();
        assertFalse(malformed.getResponse().getContentAsString().contains(sentinel));
        assertFalse(output.getAll().contains(sentinel));
        assertFalse(output.getAll().contains(PASSWORD));
        verifyNoInteractions(users);
    }

    @Test
    void oldPasswordLoginCannotAuthenticateWhenResetWonTheOptimisticLock() throws Exception {
        var account = user(EMAIL, "ACTIVE");
        when(users.findByEmail(EMAIL)).thenReturn(Optional.of(account));
        doThrow(new OptimisticLockingFailureException("Synthetic reset won")).when(users).save(account);
        assertRejected("login", LOGIN_BODY, 401);
    }

    @Test
    void loginWithoutCsrfDoesNotChangeSession() throws Exception {
        var session = new MockHttpSession();
        String id = session.getId();
        mvc.perform(post("/api/auth/login").session(session).contentType(APPLICATION_JSON).content(LOGIN_BODY))
                .andExpect(status().isForbidden());
        assertEquals(id, session.getId());
        assertNull(session.getAttribute(SPRING_SECURITY_CONTEXT_KEY));
        verifyNoInteractions(users);
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "google"})
    void signedInSessionCannotLogInAgainOrSignUpWithItsChatBinding(String registration) throws Exception {
        var principal = ChatChannelInterceptorTest.session(registration);
        var session = ChatSessionTestSupport.http(principal);
        var binding = ChatHttpSessionBinding.bind(session);
        var context = session.getAttribute(SPRING_SECURITY_CONTEXT_KEY);
        String id = session.getId();
        var token = csrf(session);
        assertNotEquals(EMAIL, principal.getName());
        when(users.findByEmail(EMAIL)).thenReturn(Optional.of(user(EMAIL, "ACTIVE")));

        mvc.perform(auth("login", LOGIN_BODY, session, token))
                .andExpect(status().isConflict()).andExpect(cookie().doesNotExist(COOKIE_NAME));
        mvc.perform(auth("signup", SIGNUP_BODY, session, token))
                .andExpect(status().isConflict()).andExpect(cookie().doesNotExist(COOKIE_NAME));
        String principalEmail = principal.getPrincipal().getAttribute("email");
        mvc.perform(auth("login", LOGIN_BODY.replace(EMAIL, principalEmail), session, token))
                .andExpect(status().isConflict()).andExpect(cookie().doesNotExist(COOKIE_NAME));

        assertEquals(id, session.getId());
        assertSame(context, session.getAttribute(SPRING_SECURITY_CONTEXT_KEY));
        assertSame(binding, session.getAttribute(ChatHttpSessionBinding.ATTRIBUTE));
        assertTrue(binding.active(principal));
        mvc.perform(token.apply(post("/api/test/session").session(session)))
                .andExpect(status().isOk()).andExpect(content().string(principal.getName()));
        verifyNoInteractions(users);
    }

    @Test
    void overlappingLoginCannotReplaceAuthenticationAlreadySavedInTheSession() throws Exception {
        String otherEmail = "synthetic-second@example.invalid";
        var waitingInLookup = new CountDownLatch(1);
        var releaseLookup = new CountDownLatch(1);
        var first = user(EMAIL, "ACTIVE");
        var other = user(otherEmail, "ACTIVE");
        when(users.findByEmail(EMAIL)).thenReturn(Optional.of(first));
        when(users.findByEmail(otherEmail)).thenAnswer(invocation -> {
            waitingInLookup.countDown();
            assertTrue(releaseLookup.await(5, TimeUnit.SECONDS));
            return Optional.of(other);
        });
        var session = new MockHttpSession();
        var token = csrf(session);

        try (var executor = Executors.newSingleThreadExecutor()) {
            var overlapping = executor.submit(() -> mvc.perform(auth("login", LOGIN_BODY.replace(EMAIL, otherEmail), session, token))
                    .andReturn().getResponse());
            try {
                assertTrue(waitingInLookup.await(5, TimeUnit.SECONDS));
                mvc.perform(auth("login", LOGIN_BODY, session, token)).andExpect(status().isOk());
                String rotatedId = session.getId();
                releaseLookup.countDown();
                var rejected = overlapping.get(5, TimeUnit.SECONDS);
                assertEquals(409, rejected.getStatus());
                assertNull(rejected.getCookie(COOKIE_NAME));
                assertEquals(rotatedId, session.getId());
                assertEquals(EMAIL, authentication(session).getName());
                verify(users).save(first);
                verify(users, never()).save(other);
            } finally {
                releaseLookup.countDown();
            }
        }
    }

    private void assertRejected(String endpoint, String body, int expectedStatus) throws Exception {
        var session = new MockHttpSession();
        String id = session.getId();
        var token = csrf(session);
        mvc.perform(auth(endpoint, body, session, token)).andExpect(status().is(expectedStatus))
                .andExpect(cookie().doesNotExist(COOKIE_NAME));
        assertEquals(id, session.getId());
        assertNull(session.getAttribute(SPRING_SECURITY_CONTEXT_KEY));
        mvc.perform(token.apply(post("/api/test/session").session(session))).andExpect(status().isUnauthorized());
    }

    private Csrf csrf(MockHttpSession session) throws Exception {
        var request = get("/api/csrf");
        if (session != null) request.session(session);
        var response = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse();
        var json = JSON.readTree(response.getContentAsString());
        var cookie = response.getCookie(COOKIE_NAME);
        assertNotNull(cookie);
        assertFalse(cookie.getValue().isBlank());
        assertEquals("X-XSRF-TOKEN", json.path("headerName").asString());
        assertFalse(json.path("token").asString().isBlank());
        return new Csrf(cookie, json.path("headerName").asString(), json.path("token").asString());
    }

    private static MockHttpServletRequestBuilder auth(String endpoint, String body, MockHttpSession session, Csrf csrf) {
        var request = post("/api/auth/" + endpoint).contentType(APPLICATION_JSON).content(body);
        if (session != null) {
            request.session(session).with(incoming -> {
                incoming.setRequestedSessionId(session.getId());
                incoming.setRequestedSessionIdValid(true);
                return incoming;
            });
        }
        return csrf.apply(request);
    }

    private static Authentication authentication(MockHttpSession session) {
        return assertInstanceOf(SecurityContext.class, session.getAttribute(SPRING_SECURITY_CONTEXT_KEY)).getAuthentication();
    }

    private static AppUser user(String email, String status) {
        var user = new AppUser();
        user.setEmail(email);
        user.setAuthProvider("LOCAL");
        user.setName("Synthetic student");
        user.setRole("STUDENT");
        user.setStatus(status);
        user.setPasswordHash(PASSWORD_HASH);
        return user;
    }

    private record Csrf(Cookie cookie, String header, String token) {
        MockHttpServletRequestBuilder apply(MockHttpServletRequestBuilder request) {
            return request.cookie(cookie).header(header, token);
        }
    }
}
