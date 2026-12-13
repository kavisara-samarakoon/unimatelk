package com.unimatelk.config;

import com.unimatelk.domain.AppUser;
import com.unimatelk.identity.IdentityRollout;
import com.unimatelk.identity.IdentityRegistrationLock;
import com.unimatelk.identity.ReenrollmentHolds;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.GoogleAccountPrincipal;
import com.unimatelk.security.SignInEmail;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URL;
import java.time.Instant;
import java.util.regex.Pattern;

@Service
public class GoogleOidcUserService implements OAuth2UserService<OidcUserRequest, OidcUser> {
    private static final Pattern SUBJECT = Pattern.compile("[!-~]{1,255}");
    private final AppUserRepository users;
    private boolean enforcing;
    private IdentityRegistrationLock registration;
    private ReenrollmentHolds holds;

    public GoogleOidcUserService(AppUserRepository users) {
        this.users = users;
    }

    @Value("${app.identity.mode:compatibility}")
    void identityMode(String mode) {
        enforcing = IdentityRollout.ENFORCING.equals(mode);
    }

    @Autowired(required = false)
    void registrationPolicy(IdentityRegistrationLock registration, ReenrollmentHolds holds) {
        this.registration = registration;
        this.holds = holds;
    }

    @Override
    @Transactional(timeout = 5)
    public OidcUser loadUser(OidcUserRequest request) {
        // The OIDC authentication provider has already validated the token and nonce.
        var token = request.getIdToken();
        var claims = token.getClaims();
        Object issuer = claims.get("iss");
        String email = claims.get("email") instanceof String value ? SignInEmail.normalize(value) : null;
        if (!GoogleAccountPrincipal.REGISTRATION_ID.equals(request.getClientRegistration().getRegistrationId())
                || !GoogleAccountPrincipal.ISSUER.equals(issuer instanceof URL url ? url.toExternalForm() : issuer)
                || !(claims.get("sub") instanceof String subject) || !SUBJECT.matcher(subject).matches()
                || !Boolean.TRUE.equals(claims.get("email_verified"))
                || email == null) {
            throw denied();
        }

        // The hosted-domain claim comes from the validated ID token. An email suffix has no Workspace meaning.
        boolean authoritativeMailbox = email.endsWith("@gmail.com")
                || claims.get("hd") instanceof String hostedDomain
                && SignInEmail.normalize("host@" + hostedDomain) != null;
        long generation = registration == null ? -1 : registration.lock();
        var bound = users.findByGoogleIssuerAndGoogleSubject(GoogleAccountPrincipal.ISSUER, subject);
        if (bound.isEmpty()) {
            if (registration != null && !Long.valueOf(generation).equals(OidcSignedOutFilter.callbackGeneration())) throw denied();
            if (enforcing && !authoritativeMailbox) {
                throw new OAuth2AuthenticationException("google_mailbox_required");
            }
            if (holds != null && holds.blocks(email, subject)) throw denied();
            var created = onboard(subject, email, claims.get("name"));
            if (!validBinding(created, subject)) throw denied();
            return new GoogleAccountPrincipal(created.getId(), token, created.getCredentialVersion(), enforcing);
        }

        var account = bound.get();
        if (!validBinding(account, subject)) throw denied();
        if (enforcing && !account.isEmailVerified()) {
            // An older exact binding can establish its existing mailbox from the same authoritative proof.
            if (!authoritativeMailbox || account.isIdentityHeld() || !email.equals(account.getSignInEmail())) throw denied();
            users.verifyBoundGoogleMailbox(account.getId(), GoogleAccountPrincipal.ISSUER, subject, email, Instant.now());
            account = users.findById(account.getId()).orElseThrow(GoogleOidcUserService::denied);
        }
        if (enforcing && (!validBinding(account, subject) || account.isIdentityHeld() || !account.isEmailVerified())) throw denied();
        // The current claim may have changed. Continue using the stored identity and canonical mailbox.
        return new GoogleAccountPrincipal(account.getId(), token, account.getCredentialVersion(), enforcing);
    }

    private static boolean validBinding(AppUser account, String subject) {
        return account.getId() != null && account.getId() > 0
                && "GOOGLE".equals(account.getAuthProvider()) && "ACTIVE".equals(account.getStatus())
                && GoogleAccountPrincipal.ISSUER.equals(account.getGoogleIssuer())
                && subject.equals(account.getGoogleSubject());
    }

    private AppUser onboard(String subject, String normalizedEmail, Object nameClaim) {
        if (users.existsByEmailIgnoreCase(normalizedEmail) || users.findBySignInEmail(normalizedEmail).isPresent()) {
            throw new OAuth2AuthenticationException("google_account_collision");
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
        if (enforcing) account.verifyMailbox(normalizedEmail, now);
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
