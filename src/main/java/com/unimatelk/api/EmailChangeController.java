package com.unimatelk.api;

import com.unimatelk.identity.EmailChange;
import com.unimatelk.identity.IdentityRollout;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@RestController
@RequestMapping("/api/auth/email-change")
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
public class EmailChangeController {
    private final EmailChange emailChange;
    private final SecurityContextLogoutHandler logout = new SecurityContextLogoutHandler();

    EmailChangeController(EmailChange emailChange) { this.emailChange = emailChange; }

    public record RequestLink(String newEmail, String currentPassword) {
        @Override public String toString() { return "Email-change request"; }
    }

    public record ResendLink(Instant issuedAt, String currentPassword) {
        @Override public String toString() { return "Email-change resend"; }
    }

    public record CancelLink(Instant issuedAt) {}

    public record ConfirmLink(String token, String currentPassword) {
        @Override public String toString() { return "Email-change confirmation"; }
    }

    @GetMapping
    public EmailChange.Settings settings(Authentication auth) { return emailChange.settings(auth); }

    @PostMapping("/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public EmailChange.Settings request(@RequestBody RequestLink body, Authentication auth, HttpServletRequest request) {
        return emailChange.request(auth, request.getRemoteAddr(), body.newEmail(), body.currentPassword());
    }

    @PostMapping("/resend")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public EmailChange.Settings resend(@RequestBody ResendLink body, Authentication auth, HttpServletRequest request) {
        return emailChange.resend(auth, request.getRemoteAddr(), body.issuedAt(), body.currentPassword());
    }

    @PostMapping("/cancel")
    public EmailChange.Settings cancel(@RequestBody CancelLink body, Authentication auth) {
        return emailChange.cancel(auth, body.issuedAt());
    }

    @PostMapping("/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void confirm(@RequestBody ConfirmLink body, Authentication auth,
                        HttpServletRequest request, HttpServletResponse response) {
        emailChange.confirm(auth, request.getRemoteAddr(), body.token(), body.currentPassword());
        logout.logout(request, response, auth);
    }
}
