package com.unimatelk.security;

import com.unimatelk.domain.AppUser;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AccountEvidenceTest {
    @Test
    void principalFormatZeroIsRejectedEvenWhenCredentialVersionIsZero() {
        var authorities = List.of(new SimpleGrantedAuthority("ROLE_STUDENT"));
        var previous = new LocalAccountPrincipal(authorities, Map.of("email", "synthetic@example.invalid"), 1L, 0, false);
        var session = new OAuth2AuthenticationToken(previous, authorities, "local");
        assertEquals(0L, AccountEvidence.from(session, false).version());
        assertEquals(401, assertThrows(ResponseStatusException.class,
                () -> AccountEvidence.from(session, true)).getStatusCode().value());
    }

    @Test
    void exactGoogleBindingStillRequiresTheVersionCarriedByThePrincipal() {
        var now = Instant.now();
        var token = new OidcIdToken("synthetic", now, now.plusSeconds(60),
                Map.of("sub", "fixture-subject", "iss", GoogleAccountPrincipal.ISSUER));
        var principal = new GoogleAccountPrincipal(11, token, 0);
        var session = new OAuth2AuthenticationToken(principal, principal.getAuthorities(), "google");
        var evidence = AccountEvidence.from(session, false);
        var account = new AppUser();
        account.setId(11L);
        account.setAuthProvider("GOOGLE");
        account.setGoogleIssuer(GoogleAccountPrincipal.ISSUER);
        account.setGoogleSubject("fixture-subject");
        account.setStatus("ACTIVE");
        assertDoesNotThrow(() -> evidence.check(account));
        account.changeStatus("BANNED");
        account.changeStatus("ACTIVE");
        account.changeStatus("ACTIVE");
        assertEquals(2, account.getCredentialVersion());
        assertEquals(401, assertThrows(ResponseStatusException.class, () -> evidence.check(account)).getStatusCode().value());
    }
}
