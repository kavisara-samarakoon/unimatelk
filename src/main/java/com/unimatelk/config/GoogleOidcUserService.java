package com.unimatelk.config;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.GoogleAccountPrincipal;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;

import java.net.URL;
import java.time.Instant;
import java.util.Locale;
import java.util.regex.Pattern;

@Service
public class GoogleOidcUserService implements OAuth2UserService<OidcUserRequest, OidcUser> {
    private static final Pattern SUBJECT = Pattern.compile("[!-~]{1,255}");
    private static final Pattern EMAIL = Pattern.compile("[^\\s@\\p{Cntrl}]+@[^\\s@\\p{Cntrl}]+",
            Pattern.UNICODE_CHARACTER_CLASS);
    private final AppUserRepository users;

    public GoogleOidcUserService(AppUserRepository users) {
        this.users = users;
    }

    @Override
    public OidcUser loadUser(OidcUserRequest request) {
        // The OIDC authentication provider has already validated the token and nonce.
        var token = request.getIdToken();
        var claims = token.getClaims();
        Object issuer = claims.get("iss");
        if (!GoogleAccountPrincipal.REGISTRATION_ID.equals(request.getClientRegistration().getRegistrationId())
                || !GoogleAccountPrincipal.ISSUER.equals(issuer instanceof URL url ? url.toExternalForm() : issuer)
                || !(claims.get("sub") instanceof String subject) || !SUBJECT.matcher(subject).matches()
                || !Boolean.TRUE.equals(claims.get("email_verified"))
                || !(claims.get("email") instanceof String email) || email.length() > 255 || !EMAIL.matcher(email).matches()) {
            throw denied();
        }

        var account = users.findByGoogleIssuerAndGoogleSubject(GoogleAccountPrincipal.ISSUER, subject)
                .orElseGet(() -> onboard(subject, email, claims.get("name")));
        if (account.getId() == null || account.getId() <= 0
                || !"GOOGLE".equals(account.getAuthProvider()) || !"ACTIVE".equals(account.getStatus())
                || !GoogleAccountPrincipal.ISSUER.equals(account.getGoogleIssuer())
                || !subject.equals(account.getGoogleSubject())) {
            throw denied();
        }
        return new GoogleAccountPrincipal(account.getId(), token);
    }

    private AppUser onboard(String subject, String email, Object nameClaim) {
        String normalizedEmail = email.toLowerCase(Locale.ROOT);
        if (normalizedEmail.length() > 255 || users.existsByEmailIgnoreCase(normalizedEmail)) {
            throw denied();
        }

        var now = Instant.now();
        var account = new AppUser();
        account.setEmail(normalizedEmail);
        account.setName(nameClaim instanceof String name && !name.isBlank() && name.length() <= 200
                ? name.strip() : "Google user");
        account.setAuthProvider("GOOGLE");
        account.setRole("STUDENT");
        account.setStatus("ACTIVE");
        account.setCreatedAt(now);
        account.setLastActiveAt(now);
        account.setGoogleIssuer(GoogleAccountPrincipal.ISSUER);
        account.setGoogleSubject(subject);
        try {
            // One insert commits the account and binding. The unique indexes arbitrate concurrent attempts.
            return users.saveAndFlush(account);
        } catch (DataIntegrityViolationException conflict) {
            // A retry must perform a fresh provider lookup. Never recover by looking up the email.
            throw denied();
        }
    }

    private static OAuth2AuthenticationException denied() {
        return new OAuth2AuthenticationException("google_sign_in_denied");
    }
}
