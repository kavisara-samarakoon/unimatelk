package com.unimatelk.api;

import com.unimatelk.identity.AccountSecurity;
import com.unimatelk.identity.IdentityRollout;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
public class AccountSecurityController {
    private final AccountSecurity accounts;
    private final SecurityContextLogoutHandler logout = new SecurityContextLogoutHandler();

    AccountSecurityController(AccountSecurity accounts) {
        this.accounts = accounts;
    }

    public record PasswordChange(String currentPassword, String newPassword, String confirmPassword) {
        @Override public String toString() { return "Password change request"; }
    }

    @PostMapping("/change-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changePassword(@RequestBody PasswordChange body, Authentication auth,
                               HttpServletRequest request, HttpServletResponse response) {
        accounts.changePassword(auth, request.getRemoteAddr(), body.currentPassword(), body.newPassword(), body.confirmPassword());
        logout.logout(request, response, auth);
    }

    @PostMapping("/logout-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void signOutAll(Authentication auth, HttpServletRequest request, HttpServletResponse response) {
        accounts.signOutAll(auth);
        logout.logout(request, response, auth);
    }
}
