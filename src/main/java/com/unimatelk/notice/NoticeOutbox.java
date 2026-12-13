package com.unimatelk.notice;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Optional;
import java.util.UUID;

@Repository
@ConditionalOnProperty(name = "app.security-notice.enabled", havingValue = "true")
class NoticeOutbox {
    private final JdbcClient jdbc;
    private final NoticeCipher cipher;

    NoticeOutbox(JdbcClient jdbc, NoticeCipher cipher) {
        this.jdbc = jdbc;
        this.cipher = cipher;
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(SecurityNotice notice) {
        if (notice.destination() == null || notice.destination().isBlank()) return;
        byte[] id = eventId(notice);
        try {
            jdbc.sql("""
                    INSERT INTO security_notice_outbox (event_key,template,destination,key_version,expires_at)
                    VALUES (?,?,?,?,UTC_TIMESTAMP(6)+INTERVAL 24 HOUR)
                    """).params(id, notice.template().name(), cipher.seal(id, notice.destination()), cipher.activeVersion()).update();
        } catch (DuplicateKeyException alreadyRecorded) {
            // event_key is the only unique key. Replays neither change nor extend the original receipt.
        }
    }

    static byte[] eventId(SecurityNotice notice) {
        String key = notice.template().name() + ":" + notice.account() + ":" + notice.transition();
        try {
            return MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, timeout = 5)
    public Optional<Claim> claim() {
        String lease = UUID.randomUUID().toString();
        var next = jdbc.sql("""
                SELECT event_key,template,destination,key_version,attempts
                FROM security_notice_outbox
                WHERE state='PENDING' AND available_at<=UTC_TIMESTAMP(6) AND expires_at>UTC_TIMESTAMP(6)
                ORDER BY available_at,event_key LIMIT 1 FOR UPDATE SKIP LOCKED
                """).query((r, i) -> new Claim(r.getBytes(1), SecurityNotice.Template.valueOf(r.getString(2)),
                    r.getBytes(3), r.getString(4), r.getInt(5), lease)).optional();
        next.ifPresent(item -> jdbc.sql("""
                UPDATE security_notice_outbox SET state='CLAIMED',lease_id=UUID_TO_BIN(?),
                    lease_until=UTC_TIMESTAMP(6)+INTERVAL 60 SECOND WHERE event_key=?
                """).params(lease, item.id()).update());
        return next;
    }

    public boolean begin(Claim claim) {
        return jdbc.sql("""
                UPDATE security_notice_outbox SET state='SUBMITTING',attempts=attempts+1,
                    lease_until=UTC_TIMESTAMP(6)+INTERVAL 120 SECOND
                WHERE event_key=? AND lease_id=UUID_TO_BIN(?) AND state='CLAIMED'
                    AND lease_until>UTC_TIMESTAMP(6) AND expires_at>UTC_TIMESTAMP(6)
                """).params(claim.id(), claim.lease()).update() == 1;
    }

    void retry(Claim claim) {
        int delay = switch (claim.previousAttempts()) {
            case 0 -> 60;
            case 1 -> 300;
            default -> 1800;
        };
        jdbc.sql("""
                UPDATE security_notice_outbox SET state='PENDING',lease_id=NULL,lease_until=NULL,
                    available_at=UTC_TIMESTAMP(6)+INTERVAL ? SECOND
                WHERE event_key=? AND lease_id=UUID_TO_BIN(?) AND state='SUBMITTING' AND lease_until>UTC_TIMESTAMP(6)
                """).params(delay, claim.id(), claim.lease()).update();
    }

    void complete(Claim claim, State state, Result reason) {
        jdbc.sql("""
                UPDATE security_notice_outbox SET state=?,result=?,destination=NULL,key_version=NULL,
                    lease_id=NULL,lease_until=NULL,completed_at=UTC_TIMESTAMP(6)
                WHERE event_key=? AND lease_id=UUID_TO_BIN(?) AND state IN ('CLAIMED','SUBMITTING')
                    AND lease_until>UTC_TIMESTAMP(6)
                """).params(state.name(), reason.name(), claim.id(), claim.lease()).update();
    }

    void maintain() {
        jdbc.sql("""
                UPDATE security_notice_outbox SET state='UNCERTAIN',result='SUBMISSION_UNKNOWN',
                    lease_id=NULL,lease_until=NULL,destination=NULL,key_version=NULL,completed_at=UTC_TIMESTAMP(6)
                WHERE state='SUBMITTING' AND (lease_until<=UTC_TIMESTAMP(6) OR expires_at<=UTC_TIMESTAMP(6))
                LIMIT 200
                """).update();
        jdbc.sql("""
                UPDATE security_notice_outbox SET state='EXPIRED',result='DEADLINE',
                    lease_id=NULL,lease_until=NULL,destination=NULL,key_version=NULL,completed_at=UTC_TIMESTAMP(6)
                WHERE state IN ('PENDING','CLAIMED') AND expires_at<=UTC_TIMESTAMP(6) LIMIT 200
                """).update();
        jdbc.sql("""
                UPDATE security_notice_outbox SET state='PENDING',lease_id=NULL,lease_until=NULL
                WHERE state='CLAIMED' AND lease_until<=UTC_TIMESTAMP(6) AND expires_at>UTC_TIMESTAMP(6) LIMIT 200
                """).update();
    }

    record Claim(byte[] id, SecurityNotice.Template template, byte[] sealed, String keyVersion,
                 int previousAttempts, String lease) {}
    enum State { ACCEPTED, FAILED, UNCERTAIN }
    enum Result { SMTP_ACCEPTED, SMTP_REFUSED, RETRIES_EXHAUSTED, SUBMISSION_UNKNOWN, DESTINATION_UNAVAILABLE }
}
