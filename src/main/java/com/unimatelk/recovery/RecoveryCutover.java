package com.unimatelk.recovery;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.Instant;

@Component
class RecoveryCutover {
    private final JdbcClient jdbc;

    RecoveryCutover(JdbcClient jdbc) { this.jdbc = jdbc; }

    boolean active() {
        return jdbc.sql("SELECT enforcement_at IS NOT NULL FROM auth_identity_cutover WHERE id = 1")
                .query(Boolean.class).single();
    }

    /** Lock before any account row so a cutover waits for admitted reset transactions. */
    Instant lock() {
        return jdbc.sql("SELECT enforcement_at FROM auth_identity_cutover WHERE id = 1 FOR SHARE")
                .query((row, index) -> {
                    var value = row.getTimestamp(1, java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")));
                    return value == null ? null : value.toInstant();
                }).list().getFirst();
    }
}
