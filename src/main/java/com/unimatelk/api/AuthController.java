package com.unimatelk.api;

import com.unimatelk.identity.AccountSecurity;
import com.unimatelk.service.AdminAuthorization;
import com.unimatelk.service.CurrentUserService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
public class AuthController {

    private final CurrentUserService current;
    private final AdminAuthorization authorization;
    private final ObjectProvider<AccountSecurity> accountSecurity;

    public AuthController(CurrentUserService current, AdminAuthorization authorization,
                          ObjectProvider<AccountSecurity> accountSecurity) {
        this.current = current;
        this.authorization = authorization;
        this.accountSecurity = accountSecurity;
    }

    @GetMapping("/api/me")
    public Map<String, Object> me(Authentication auth) {
        var dbUser = current.requireUser(auth);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("authenticated", true);
        out.put("id", dbUser.getId());
        out.put("userId", dbUser.getId());
        out.put("name", dbUser.getName());
        out.put("email", dbUser.getEmail());
        out.put("picture", dbUser.getPictureUrl());
        out.put("role", AdminAuthorization.roleOf(dbUser));
        out.put("status", dbUser.getStatus());
        out.put("approvedAdmin", authorization.inspectApprovedAdmin(auth, dbUser));
        if (authorization.isStaffIdentity(auth, dbUser)) out.put("staffMfa", true);
        var security = accountSecurity.getIfAvailable();
        if (security != null && security.eligible(dbUser)) out.put("accountSecurity", dbUser.getAuthProvider());
        return out;
    }
}
