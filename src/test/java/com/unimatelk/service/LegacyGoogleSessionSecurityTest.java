package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LegacyGoogleSessionSecurityTest {
    @Test
    void previouslyVerifiedEmailOnlyGoogleSessionCannotResolveAnAccount() {
        String email = "synthetic-google@example.invalid";
        var replacement = new AppUser();
        replacement.setId(42L);
        replacement.setEmail(email);
        replacement.setAuthProvider("GOOGLE");
        replacement.setStatus("ACTIVE");
        var users = mock(AppUserRepository.class);
        when(users.findByEmail(email)).thenReturn(Optional.of(replacement));
        var now = Instant.now();
        var oldIdToken = new OidcIdToken("synthetic-token", now, now.plusSeconds(300),
                Map.of("iss", "https://accounts.google.com", "sub", "synthetic-historical-subject",
                        "email", email, "email_verified", true));
        var authorities = List.of(new SimpleGrantedAuthority("ROLE_STUDENT"));
        var authentication = new OAuth2AuthenticationToken(new DefaultOidcUser(authorities, oldIdToken),
                authorities, "google");

        var denied = assertThrows(ResponseStatusException.class,
                () -> new CurrentUserService(users).requireUser(authentication));
        assertEquals(401, denied.getStatusCode().value());
        verifyNoInteractions(users);
    }
}
