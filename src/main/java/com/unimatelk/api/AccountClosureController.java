package com.unimatelk.api;

import com.unimatelk.identity.AccountClosure;
import com.unimatelk.identity.DeletionMailboxProof;
import com.unimatelk.identity.IdentityRollout;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.WebUtils;

@RestController
@RequestMapping("/api/auth/account-deletion")
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
public class AccountClosureController {
    private final AccountClosure closure;
    private final DeletionMailboxProof mailbox;
    private final SecurityContextLogoutHandler logout = new SecurityContextLogoutHandler();

    AccountClosureController(AccountClosure closure, DeletionMailboxProof mailbox) {
        this.closure = closure;
        this.mailbox = mailbox;
    }

    record Local(String currentPassword, String acknowledgement) {
        @Override public String toString() { return "Local account closure"; }
    }
    record MailboxRequest(String acknowledgement) {}
    record Google(String token, String acknowledgement) {
        @Override public String toString() { return "Google account closure"; }
    }

    @PostMapping("/local")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void local(@RequestBody Local body, Authentication auth, HttpServletRequest request, HttpServletResponse response) {
        closure.local(auth, request.getRemoteAddr(), body.currentPassword(), body.acknowledgement());
        logout.logout(request, response, auth);
    }

    @PostMapping("/google/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void request(@RequestBody MailboxRequest body, Authentication auth, HttpServletRequest request) {
        var session = session(request);
        synchronized (WebUtils.getSessionMutex(session)) {
            mailbox.request(auth, request.getRemoteAddr(), session, body.acknowledgement());
        }
    }

    @PostMapping("/google/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void google(@RequestBody Google body, Authentication auth, HttpServletRequest request, HttpServletResponse response) {
        var session = session(request);
        synchronized (WebUtils.getSessionMutex(session)) {
            closure.google(auth, body.acknowledgement(), mailbox.confirmation(auth, request.getRemoteAddr(), session, body.token()));
            logout.logout(request, response, auth);
        }
    }

    private static HttpSession session(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return session;
    }
}
