package com.unimatelk.config;

import com.unimatelk.api.AuthBodyExceptionHandler;
import com.unimatelk.api.GlobalExceptionHandler;
import com.unimatelk.api.PasswordRecoveryController;
import com.unimatelk.recovery.PasswordRecovery;
import com.unimatelk.support.TestAccountSessions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@SpringJUnitWebConfig(EnabledPasswordRecoverySecurityTest.Fixture.class)
@TestPropertySource(properties = "app.recovery.enabled=true")
class EnabledPasswordRecoverySecurityTest {
    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, GlobalExceptionHandler.class, AuthBodyExceptionHandler.class,
            PasswordRecoveryController.class})
    static class Fixture {}

    @Autowired WebApplicationContext context;
    @MockitoBean PasswordRecovery recovery;
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void publicAvailabilityReportsOnlyEnabledState() throws Exception {
        mvc.perform(get("/api/auth/recovery-availability"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"enabled\":true}", org.springframework.test.json.JsonCompareMode.STRICT));
    }

    @Test
    void admittedAndIneligibleRequestsHaveSameGenericResponseAndForwardedAddressIsIgnored() throws Exception {
        var first = mvc.perform(post("/api/auth/forgot").with(csrf()).header("X-Forwarded-For", "192.0.2.19")
                        .contentType(APPLICATION_JSON).content("{\"email\":\"eligible@example.invalid\",\"modern\":true}"))
                .andExpect(status().isAccepted()).andReturn();
        var second = mvc.perform(post("/api/auth/forgot").with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"email\":\"unknown@example.invalid\"}"))
                .andExpect(status().isAccepted()).andReturn();
        assertEquals(first.getResponse().getContentAsString(), second.getResponse().getContentAsString());
        assertFalse(first.getResponse().getContentAsString().contains("token"));
        verify(recovery).request("eligible@example.invalid", first.getRequest().getRemoteAddr(), true);
        assertNotEquals("192.0.2.19", first.getRequest().getRemoteAddr());
    }

    @Test
    void bothEnabledEndpointsRequireCsrf() throws Exception {
        for (String path : new String[]{"forgot", "reset"}) {
            mvc.perform(post("/api/auth/" + path).contentType(APPLICATION_JSON).content("{}"))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(recovery);
    }

    @Test
    void resetDoesNotAuthenticateAndInvalidatesOnlyMatchingBrowserSession() throws Exception {
        when(recovery.reset(anyString(), anyString(), anyString())).thenReturn(41L);
        var response = mvc.perform(post("/api/auth/reset").with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"token\":\"synthetic-token\",\"newPassword\":\"synthetic-password\"}"))
                .andExpect(status().isNoContent()).andReturn();
        var session = response.getRequest().getSession(false);
        assertNull(session == null ? null : session.getAttribute(SPRING_SECURITY_CONTEXT_KEY));

        for (long id : new long[]{41L, 42L}) {
            var authenticated = new MockHttpSession();
            authenticated.setAttribute(SPRING_SECURITY_CONTEXT_KEY,
                    new SecurityContextImpl(TestAccountSessions.local(id, "synthetic@example.invalid")));
            mvc.perform(post("/api/auth/reset").session(authenticated).with(csrf()).contentType(APPLICATION_JSON)
                            .content("{\"token\":\"synthetic-token\",\"newPassword\":\"synthetic-password\"}"))
                    .andExpect(status().isNoContent());
            assertEquals(id == 41L, authenticated.isInvalid());
        }
    }
}
