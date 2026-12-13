package com.unimatelk.service;

import com.unimatelk.identity.IdentityRollout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;

@Component
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
class ClosedAccountMediaCleanup {
    private static final Logger LOG = LoggerFactory.getLogger(ClosedAccountMediaCleanup.class);
    private final JdbcClient jdbc;
    private final StorageService storage;
    private final TransactionTemplate transaction;

    ClosedAccountMediaCleanup(JdbcClient jdbc, StorageService storage, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.storage = storage;
        transaction = new TransactionTemplate(manager);
        transaction.setTimeout(5);
    }

    @Scheduled(fixedDelay = 5_000, initialDelay = 5_000)
    public void sweep() {
        for (int attempt = 0; attempt < 8; attempt++) {
            if (!Boolean.TRUE.equals(transaction.execute(status -> cleanNext()))) break;
        }
    }

    private boolean cleanNext() {
        var pending = jdbc.sql("""
                SELECT id FROM users WHERE profile_cleanup_after <= UTC_TIMESTAMP(3) AND BINARY status='DELETED'
                ORDER BY profile_cleanup_after, id LIMIT 1 FOR UPDATE SKIP LOCKED
                """).query(Long.class).optional();
        if (pending.isEmpty()) return false;
        long id = pending.get();
        boolean complete = false;
        try {
            complete = storage.removeProfileImages(id, this::referenced);
        } catch (IOException | RuntimeException failure) {
            LOG.warn("Closed account profile media cleanup deferred");
        }
        jdbc.sql("""
                UPDATE users SET profile_cleanup_after=IF(?, NULL, UTC_TIMESTAMP(3)+INTERVAL 30 SECOND)
                WHERE id=? AND BINARY status='DELETED'
                """).params(complete, id).update();
        return true;
    }

    private boolean referenced(String path) {
        return jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM users WHERE BINARY picture_url=:path)
                    OR EXISTS(SELECT 1 FROM profiles WHERE BINARY profile_photo_path=:path OR BINARY cover_photo_path=:path)
                    OR EXISTS(SELECT 1 FROM messages WHERE BINARY attachment_url=:path)
                """).param("path", path).query(Boolean.class).single();
    }
}
