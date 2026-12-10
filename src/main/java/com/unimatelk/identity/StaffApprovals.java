package com.unimatelk.identity;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.Set;

@Component
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
public class StaffApprovals {
    private final JdbcClient jdbc;

    StaffApprovals(JdbcClient jdbc) { this.jdbc = jdbc; }

    public boolean contains(long id) {
        return jdbc.sql("SELECT account_id FROM auth_staff_approval WHERE account_id = ?")
                .param(id).query(Long.class).optional().isPresent();
    }

    public void verifyConfiguration(Set<Long> ids) {
        var approved = jdbc.sql("SELECT account_id FROM auth_staff_approval").query(Long.class).list();
        if (!Set.copyOf(approved).equals(ids)) {
            throw new IllegalStateException("Staff configuration and the durable approval set disagree. Use maintenance mode.");
        }
    }
}
