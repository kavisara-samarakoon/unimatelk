package com.unimatelk.api;

import com.unimatelk.recovery.PasswordRecovery;
import com.unimatelk.security.LocalAccountPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
@ConditionalOnProperty(name = "app.recovery.enabled", havingValue = "true")
public class PasswordRecoveryController {
    private static final String CONFIRMATION =
            "If an eligible account exists, password reset instructions will be sent to its registered email address.";
    private final PasswordRecovery recovery;

    public PasswordRecoveryController(PasswordRecovery recovery) {
        this.recovery = recovery;
    }

    public record ForgotRequest(@NotBlank @Email @Size(max = 255) String email) {
        @Override public String toString() { return "Password recovery request"; }
    }

    public record ResetRequest(String token, String newPassword) {
        @Override public String toString() { return "Password reset request"; }
    }

    @PostMapping("/forgot")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, Object> forgot(@Valid @RequestBody ForgotRequest body, HttpServletRequest request) {
        recovery.request(body.email(), request.getRemoteAddr());
        return Map.of("message", CONFIRMATION);
    }

    @PostMapping("/reset")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reset(@RequestBody ResetRequest body, HttpServletRequest request) {
        long recoveredId = recovery.reset(body.token(), body.newPassword(), request.getRemoteAddr());
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof LocalAccountPrincipal local
                && Long.valueOf(recoveredId).equals(local.accountId())) {
            var session = request.getSession(false);
            if (session != null) session.invalidate();
            SecurityContextHolder.clearContext();
        }
    }
}
