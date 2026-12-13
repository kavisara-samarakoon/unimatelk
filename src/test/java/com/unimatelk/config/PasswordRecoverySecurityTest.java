package com.unimatelk.config;

import com.unimatelk.api.CsrfController;
import com.unimatelk.api.PasswordRecoveryController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(
    controllers = {CsrfController.class, PasswordRecoveryController.class},
    excludeFilters = @ComponentScan.Filter(
        type = FilterType.ASSIGNABLE_TYPE,
        classes = StaticResourceConfig.class
    )
)
@Import(SecurityConfig.class)
class PasswordRecoverySecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void disabledAvailabilityIsPublic() throws Exception {
        mockMvc.perform(get("/api/auth/recovery-availability")).andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));
    }

    @Test
    void resetPageIsPublicAndCannotBeStoredOrSendReferrers() throws Exception {
        mockMvc.perform(get("/reset.html")).andExpect(status().isOk())
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
    }

    @Test
    @WithMockUser(username = "test-student", roles = "USER")
    void authenticatedUserCannotRequestPasswordReset() throws Exception {
        mockMvc.perform(post("/api/auth/forgot")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(username = "test-student", roles = "USER")
    void authenticatedUserCannotResetPassword() throws Exception {
        mockMvc.perform(post("/api/auth/reset")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden());
    }
}
