package com.unimatelk.identity;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
public class StaffApprovals {
    private final JdbcClient jdbc;

    StaffApprovals(JdbcClient jdbc) { this.jdbc = jdbc; }

    public boolean contains(long id) {
        return jdbc.sql("SELECT account_id FROM auth_staff_approval WHERE account_id = ?")
                .param(id).query(Long.class).optional().isPresent();
    }

    public void verifyMainAdminConfiguration(boolean configured, long mainAdminId) {
        if (contains(mainAdminId) != configured) {
            throw new IllegalStateException("Main administrator configuration and durable approval disagree. Use maintenance mode.");
        }
    }

    public boolean grant(long id) {
        if (contains(id)) return false;
        return jdbc.sql("INSERT INTO auth_staff_approval (account_id) VALUES (?)").param(id).update() == 1;
    }

    public boolean revoke(long id) {
        return jdbc.sql("DELETE FROM auth_staff_approval WHERE account_id=?").param(id).update() == 1;
    }
}
