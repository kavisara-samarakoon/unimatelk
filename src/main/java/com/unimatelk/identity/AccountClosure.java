package com.unimatelk.identity;

import com.unimatelk.domain.AppUser;
import com.unimatelk.notice.SecurityNotice;
import com.unimatelk.notification.InboxEvent;
import com.unimatelk.security.AccountRevocation;
import com.unimatelk.service.CurrentUserService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@Service
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
public class AccountClosure {
    public static final String ACKNOWLEDGEMENT = "DELETE";
    private final JdbcClient jdbc;
    private final CurrentUserService current;
    private final AccountSecurity accounts;
    private final IdentityAttempts attempts;
    private final IdentityRegistrationLock registration;
    private final ApplicationEventPublisher events;

    AccountClosure(JdbcClient jdbc, CurrentUserService current, AccountSecurity accounts, IdentityAttempts attempts,
                   IdentityRegistrationLock registration, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.current = current;
        this.accounts = accounts;
        this.attempts = attempts;
        this.registration = registration;
        this.events = events;
    }

    @Transactional(timeout = 5)
    public void local(Authentication auth, String source, String password, String acknowledgement) {
        acknowledge(acknowledgement);
        var evidence = current.evidence(auth);
        requireProvider("LOCAL", evidence.provider());
        attempts.admitProof(source, Long.toString(evidence.accountId()));
        attempts.proofWork(() -> {
            registration.lock();
            var account = accounts.lockStudent(evidence);
            if (!attempts.matches(password, account.getPasswordHash())) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Current password is incorrect.");
            }
            close(account);
            return null;
        });
    }

    @Transactional(timeout = 5)
    public void google(Authentication auth, String acknowledgement, DeletionMailboxProof.Check proof) {
        acknowledge(acknowledgement);
        var evidence = current.evidence(auth);
        requireProvider("GOOGLE", evidence.provider());
        registration.lock();
        var account = accounts.lockStudent(evidence);
        proof.verify(account);
        close(account);
    }

    private void close(AppUser account) {
        long id = account.getId();
        String mailbox = account.isEmailVerified() ? account.getSignInEmail() : null;
        // Account writers take user locks before dependent rows. The final chat handoff
        // takes shared room locks, so no queued live frame crosses the archive commit.
        List<Long> rooms = jdbc.sql("""
                SELECT r.id FROM chat_rooms r JOIN chat_members m ON m.room_id=r.id
                WHERE m.user_id=? ORDER BY r.id FOR UPDATE OF r
                """).param(id).query(Long.class).list();
        if (!rooms.isEmpty()) {
            jdbc.sql("""
                    UPDATE chat_rooms r SET r.archived_at=UTC_TIMESTAMP(3),
                        r.history_blocked=EXISTS (
                          SELECT 1 FROM chat_members peer JOIN blocks b
                            ON (b.blocker_user_id=:id AND b.blocked_user_id=peer.user_id)
                            OR (b.blocker_user_id=peer.user_id AND b.blocked_user_id=:id)
                          WHERE peer.room_id=r.id AND peer.user_id<>:id)
                    WHERE r.id IN (:rooms) AND r.archived_at IS NULL
                    """).param("id", id).param("rooms", rooms).update();
            jdbc.sql("""
                    DELETE seen FROM chat_message_reads seen JOIN chat_members m ON m.id=seen.member_id WHERE m.user_id=?
                    """).param(id).update();
        }
        jdbc.sql("DELETE FROM match_requests WHERE from_user_id=? OR to_user_id=?").params(id, id).update();
        jdbc.sql("DELETE FROM blocks WHERE blocker_user_id=? OR blocked_user_id=?").params(id, id).update();
        jdbc.sql("DELETE FROM profiles WHERE user_id=?").param(id).update();
        jdbc.sql("DELETE FROM preferences WHERE user_id=?").param(id).update();
        jdbc.sql("DELETE FROM auth_email_change_intent WHERE account_id=?").param(id).update();
        jdbc.sql("DELETE FROM auth_verification_family WHERE account_id=?").param(id).update();
        jdbc.sql("DELETE FROM auth_migration_baseline WHERE account_id=?").param(id).update();
        jdbc.sql("DELETE FROM auth_legacy_recovery_barrier WHERE account_id=?").param(id).update();
        jdbc.sql("DELETE FROM auth_verification_address WHERE email=?").param(account.getSignInEmail()).update();
        registration.advance();
        long version = Math.incrementExact(account.getCredentialVersion());
        int changed = jdbc.sql("""
                UPDATE users SET status='DELETED', roommate_seeking=FALSE, deleted_at=UTC_TIMESTAMP(3), profile_cleanup_after=UTC_TIMESTAMP(3),
                    name='Deleted account', email=NULL, verified_email=NULL, email_verified_at=NULL,
                    email_verification_method=NULL, auth_provider=NULL, google_issuer=NULL, google_subject=NULL,
                    password_hash=NULL, reset_token=NULL, reset_token_expires_at=NULL, reset_token_digest=NULL,
                    reset_digest_expires_at=NULL, picture_url=NULL, created_at=NULL, last_active_at=NULL,
                    credentials_changed_at=NULL, credential_version=?, account_row_version=account_row_version+1
                WHERE id=? AND BINARY status='ACTIVE' AND BINARY role='STUDENT'
                """).params(version, id).update();
        if (changed != 1) throw new IllegalStateException("Account closure state changed under lock");
        events.publishEvent(new InboxEvent.CloseAccount(id));
        if (mailbox != null) {
            events.publishEvent(new SecurityNotice(SecurityNotice.Template.ACCOUNT_CLOSED, id, Long.toString(version), mailbox));
        }
        events.publishEvent(new AccountRevocation(id, version));
        if (!rooms.isEmpty()) events.publishEvent(new ArchivedRooms(List.copyOf(rooms)));
    }

    public static void acknowledge(String value) {
        if (!ACKNOWLEDGEMENT.equals(value)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Confirm permanent account deletion.");
        }
    }

    static void requireProvider(String required, String actual) {
        if (!required.equals(actual)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Account proof is unavailable.");
    }

    public record ArchivedRooms(List<Long> roomIds) {}
}
