package com.unimatelk.identity;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
public class IdentityRegistrationLock {
    private final JdbcClient jdbc;

    IdentityRegistrationLock(JdbcClient jdbc) { this.jdbc = jdbc; }

    public long generation() {
        return jdbc.sql("SELECT closure_epoch FROM auth_mail_admission WHERE id=1").query(Long.class).single();
    }

    // Acquire before any account, verification address or hold rows.
    @Transactional(propagation = Propagation.MANDATORY)
    public long lock() {
        return jdbc.sql("SELECT closure_epoch FROM auth_mail_admission WHERE id=1 FOR UPDATE").query(Long.class).single();
    }

    void advance() {
        jdbc.sql("UPDATE auth_mail_admission SET closure_epoch=closure_epoch+1 WHERE id=1").update();
    }
}
