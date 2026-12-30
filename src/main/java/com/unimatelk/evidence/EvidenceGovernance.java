package com.unimatelk.evidence;

import com.unimatelk.domain.AppUser;
import com.unimatelk.service.AdminAuthorization;
import com.unimatelk.service.ChatMessageTime;
import com.unimatelk.service.CurrentUserService;
import com.unimatelk.service.PrivateImageStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static com.unimatelk.evidence.EvidenceAudit.Action;
import static com.unimatelk.evidence.EvidenceAudit.Outcome;
import static org.springframework.http.HttpStatus.*;

@Service
public class EvidenceGovernance {
    static final Duration REVIEW_INTERVAL = Duration.ofDays(30);
    private static final Logger LOG = LoggerFactory.getLogger(EvidenceGovernance.class);
    private final JdbcClient jdbc;
    private final CurrentUserService current;
    private final AdminAuthorization staff;
    private final PrivateImageStorage storage;
    private final ChatMessageTime clock;
    private final EvidenceAudit audit;
    private final TransactionTemplate operation;
    private final TransactionTemplate failedAudit;
    private final boolean enabled;

    enum Authority { READER, HOLD_AUTHORIZER, HOLD_REVIEWER }
    public enum HoldKind { LEGAL, SAFETY }
    enum State { PENDING, ACTIVE, OVERDUE, RELEASED, EXPIRED, WITHDRAWN }

    public record Original(UUID evidenceRef, String type, String text, boolean hasAttachment) {}
    public record HoldStatus(UUID holdId, String status, Instant proposalDeadline, Instant reviewDueAt) {}
    public record HoldDetails(HoldStatus hold, HoldKind kind, String justification,
                              long proposer, Long firstApprover, Long secondApprover) {}
    private record Scope(long caseId, UUID ref, UUID holdId) {}
    private record Retained(long roomId, Instant originalExpiry) {}
    private record Actor(long id, long version) {}
    private record Hold(State state, long proposer, Long first, Instant firstAt, Long second,
                        Instant deadline, Instant due) {
        boolean independent(long actor) {
            return actor != proposer && !Long.valueOf(actor).equals(first) && !Long.valueOf(actor).equals(second);
        }
    }

    EvidenceGovernance(JdbcClient jdbc, CurrentUserService current, AdminAuthorization staff,
                       PrivateImageStorage storage, ChatMessageTime clock, EvidenceAudit audit,
                       PlatformTransactionManager manager,
                       @Value("${app.moderation-evidence.enabled:false}") boolean switchOn,
                       @Value("${app.identity.mode:compatibility}") String mode) {
        this.jdbc = jdbc;
        this.current = current;
        this.staff = staff;
        this.storage = storage;
        this.clock = clock;
        this.audit = audit;
        this.enabled = switchOn && "enforcing".equals(mode);
        operation = new TransactionTemplate(manager);
        operation.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        operation.setTimeout(5);
        failedAudit = new TransactionTemplate(manager);
        failedAudit.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        failedAudit.setTimeout(2);
    }

    public Original read(Authentication auth, long caseId, UUID ref) {
        var scope = new Scope(caseId, ref, null);
        return execute(auth, scope, Action.READ_TEXT, Set.of(Authority.READER), actor -> {
            long message = scopedMessage(scope);
            var row = retained(message, false);
            requireReadable(scope, row);
            var original = jdbc.sql("""
                    select original_type,original_content,attachment_url is not null from chat_message_retention
                    where message_id=?
                    """).param(message).query((rs, ignored) ->
                    new Original(ref, rs.getString(1), rs.getString(2), rs.getBoolean(3))).single();
            audit.append(actor.id(), caseId, ref, null, Action.READ_TEXT, Outcome.DISCLOSURE_INITIATED);
            return original;
        });
    }

    public PrivateImageStorage.Image attachment(Authentication auth, long caseId, UUID ref) {
        var scope = new Scope(caseId, ref, null);
        return execute(auth, scope, Action.READ_ATTACHMENT, Set.of(Authority.READER), actor -> {
            long message = scopedMessage(scope);
            var row = retained(message, false);
            requireReadable(scope, row);
            String url = jdbc.sql("""
                    select attachment_url from chat_message_retention
                    where message_id=? and original_type='IMAGE' and attachment_url is not null
                    """).param(message).query(String.class).optional().orElseThrow(EvidenceGovernance::unavailable);
            var image = storage.readRetainedChatImage(row.roomId(), url);
            audit.append(actor.id(), caseId, ref, null, Action.READ_ATTACHMENT, Outcome.DISCLOSURE_INITIATED);
            return image;
        });
    }

    public HoldStatus propose(Authentication auth, long caseId, UUID ref, HoldKind kind, String justification) {
        UUID holdId = UUID.randomUUID();
        var scope = new Scope(caseId, ref, holdId);
        return execute(auth, scope, Action.HOLD_PROPOSE, Set.of(Authority.HOLD_AUTHORIZER), actor -> {
            if (kind == null || justification == null || justification.isBlank()
                    || justification.codePointCount(0, justification.length()) > 1000) {
                throw new ResponseStatusException(BAD_REQUEST, "A hold type and justification are required");
            }
            var row = retained(scopedMessage(scope), true);
            Instant now = clock.now();
            if (!now.isBefore(row.originalExpiry()) || openHold(scope.ref(), now)) throw conflict();
            jdbc.sql("""
                    insert into chat_evidence_hold
                        (hold_id,evidence_ref,kind,justification,state,proposed_by,proposed_at,proposal_deadline)
                    values (uuid_to_bin(?),uuid_to_bin(?),?,?,'PENDING',?,?,?)
                    """).params(holdId.toString(), ref.toString(), kind.name(), justification.strip(), actor.id(),
                    utc(now), utc(row.originalExpiry())).update();
            audit.append(actor.id(), caseId, ref, holdId, Action.HOLD_PROPOSE, Outcome.SUCCESS);
            return status(holdId, State.PENDING, row.originalExpiry(), null);
        });
    }

    public HoldStatus approve(Authentication auth, long caseId, UUID ref, UUID holdId) {
        var scope = new Scope(caseId, ref, holdId);
        return execute(auth, scope, Action.HOLD_APPROVE, Set.of(Authority.HOLD_AUTHORIZER), actor -> {
            var row = retained(scopedMessage(scope), true);
            Hold hold = lockHold(scope);
            Instant now = clock.now();
            if (hold.state() != State.PENDING || !now.isBefore(hold.deadline()) ||
                    !now.isBefore(row.originalExpiry()) || !hold.independent(actor.id())) throw conflict();
            if (hold.first() == null) {
                jdbc.sql("""
                        update chat_evidence_hold set first_approver=?,first_approved_at=?
                        where hold_id=uuid_to_bin(?)
                        """).params(actor.id(), utc(now), holdId.toString()).update();
                audit.append(actor.id(), caseId, ref, holdId, Action.HOLD_APPROVE, Outcome.SUCCESS);
                return status(holdId, State.PENDING, hold.deadline(), null);
            }
            Instant validUntil = firstVoteExpiry(caseId, hold.first(), hold.firstAt());
            // Lock waits can cross the end of an assignment or the retention deadline.
            now = clock.now();
            if (!now.isBefore(validUntil) || !now.isBefore(hold.deadline())
                    || !now.isBefore(row.originalExpiry())) throw conflict();

            Instant reviewDue = now.plus(REVIEW_INTERVAL);
            jdbc.sql("""
                    update chat_evidence_hold set state='ACTIVE',second_approver=?,activated_at=?,review_due_at=?
                    where hold_id=uuid_to_bin(?)
                    """).params(actor.id(), utc(now), utc(reviewDue), holdId.toString()).update();
            audit.append(actor.id(), caseId, ref, holdId, Action.HOLD_APPROVE, Outcome.SUCCESS);
            audit.append(actor.id(), caseId, ref, holdId, Action.HOLD_ACTIVATE, Outcome.SUCCESS);
            return status(holdId, State.ACTIVE, hold.deadline(), reviewDue);
        });
    }

    public HoldDetails inspect(Authentication auth, long caseId, UUID ref, UUID holdId) {
        var scope = new Scope(caseId, ref, holdId);
        return execute(auth, scope, Action.HOLD_INSPECT, Set.of(Authority.HOLD_AUTHORIZER, Authority.HOLD_REVIEWER), actor -> {
            scopedMessage(scope);
            var details = jdbc.sql("""
                    select state,proposal_deadline,review_due_at,kind,justification,proposed_by,first_approver,second_approver
                    from chat_evidence_hold where hold_id=uuid_to_bin(?) and evidence_ref=uuid_to_bin(?)
                    """).params(holdId.toString(), ref.toString()).query((rs, ignored) -> {
                State state = State.valueOf(rs.getString(1));
                Instant due = utcInstant(rs, 3);
                Instant now = clock.now();
                Instant proposalDeadline = utcInstant(rs, 2);
                if (state == State.ACTIVE && !now.isBefore(due)) state = State.OVERDUE;
                if (state == State.PENDING && !now.isBefore(proposalDeadline)) state = State.EXPIRED;
                return new HoldDetails(status(holdId, state, proposalDeadline, due),
                        HoldKind.valueOf(rs.getString(4)), rs.getString(5), rs.getLong(6),
                        rs.getObject(7, Long.class), rs.getObject(8, Long.class));
            }).optional().orElseThrow(EvidenceGovernance::unavailable);
            audit.append(actor.id(), caseId, ref, holdId, Action.HOLD_INSPECT, Outcome.DISCLOSURE_INITIATED);
            return details;
        });
    }

    public HoldStatus review(Authentication auth, long caseId, UUID ref, UUID holdId) {
        return evaluate(auth, new Scope(caseId, ref, holdId), false);
    }

    public HoldStatus release(Authentication auth, long caseId, UUID ref, UUID holdId) {
        return evaluate(auth, new Scope(caseId, ref, holdId), true);
    }

    private HoldStatus evaluate(Authentication auth, Scope scope, boolean release) {
        Action action = release ? Action.HOLD_RELEASE : Action.HOLD_REVIEW;
        return execute(auth, scope, action, Set.of(Authority.HOLD_REVIEWER), actor -> {
            retained(scopedMessage(scope), true);
            Hold hold = lockHold(scope);
            if (!hold.independent(actor.id())) throw conflict();
            Instant now = clock.now();
            if (release && hold.state() == State.PENDING && now.isBefore(hold.deadline())) {
                jdbc.sql("update chat_evidence_hold set state='WITHDRAWN',released_at=? where hold_id=uuid_to_bin(?)")
                        .params(utc(now), scope.holdId().toString()).update();
                audit.append(actor.id(), scope.caseId(), scope.ref(), scope.holdId(), Action.HOLD_WITHDRAW, Outcome.SUCCESS);
                return status(scope.holdId(), State.WITHDRAWN, hold.deadline(), null);
            }
            if (hold.state() != State.ACTIVE && hold.state() != State.OVERDUE) throw conflict();
            // The row lock serializes this action with the sweep. Do not erase a missed
            // deadline when a reviewer acts before the next scheduled sweep.
            if (hold.state() == State.ACTIVE && !now.isBefore(hold.due())) {
                audit.append(null, scope.caseId(), scope.ref(), scope.holdId(), Action.HOLD_OVERDUE, Outcome.SUCCESS);
                LOG.warn("Evidence hold review overdue, caseId={}, holdId={}", scope.caseId(), scope.holdId());
            }
            State state;
            Instant due;
            if (release) {
                state = State.RELEASED;
                due = hold.due();
                jdbc.sql("update chat_evidence_hold set state='RELEASED',released_at=? where hold_id=uuid_to_bin(?)")
                        .params(utc(now), scope.holdId().toString()).update();
            } else {
                state = State.ACTIVE;
                due = now.plus(REVIEW_INTERVAL);
                jdbc.sql("update chat_evidence_hold set state='ACTIVE',review_due_at=? where hold_id=uuid_to_bin(?)")
                        .params(utc(due), scope.holdId().toString()).update();
            }
            audit.append(actor.id(), scope.caseId(), scope.ref(), scope.holdId(), action, Outcome.SUCCESS);
            return status(scope.holdId(), state, hold.deadline(), due);
        });
    }

    private long scopedMessage(Scope scope) {
        return jdbc.sql("""
                select message_id from chat_evidence_case_item
                where case_id=? and evidence_ref=uuid_to_bin(?) and approved_at<=? for share
                """).params(scope.caseId(), scope.ref().toString(), utc(clock.now()))
                .query(Long.class).optional().orElseThrow(EvidenceGovernance::unavailable);
    }

    private Retained retained(long message, boolean exclusive) {
        return jdbc.sql("""
                select room_id,unix_timestamp(expires_at) from chat_message_retention where message_id=?
                """ + (exclusive ? "for update" : "for share")).param(message)
                .query((rs, ignored) -> new Retained(rs.getLong(1), instant(rs.getBigDecimal(2))))
                .optional().orElseThrow(EvidenceGovernance::unavailable);
    }

    private void requireReadable(Scope scope, Retained row) {
        Instant now = clock.now();
        if (now.isBefore(row.originalExpiry())) return;
        boolean activeInThisCase = jdbc.sql("""
                select exists(select 1 from chat_evidence_hold where evidence_ref=uuid_to_bin(?)
                    and state='ACTIVE' and review_due_at>?)
                """).params(scope.ref().toString(), utc(now)).query(Boolean.class).single();
        if (!activeInThisCase) throw unavailable();
    }

    private boolean openHold(UUID ref, Instant now) {
        return jdbc.sql("""
                select exists(select 1 from chat_evidence_hold where evidence_ref=uuid_to_bin(?)
                    and (state in ('ACTIVE','OVERDUE') or (state='PENDING' and proposal_deadline>?)))
                """).params(ref.toString(), utc(now)).query(Boolean.class).single();
    }

    private Hold lockHold(Scope scope) {
        return jdbc.sql("""
                select state,proposed_by,first_approver,first_approved_at,second_approver,proposal_deadline,review_due_at
                from chat_evidence_hold where hold_id=uuid_to_bin(?) and evidence_ref=uuid_to_bin(?) for update
                """).params(scope.holdId().toString(), scope.ref().toString()).query((rs, ignored) ->
                new Hold(State.valueOf(rs.getString(1)), rs.getLong(2), rs.getObject(3, Long.class),
                        utcInstant(rs, 4), rs.getObject(5, Long.class), utcInstant(rs, 6), utcInstant(rs, 7)))
                .optional().orElseThrow(EvidenceGovernance::unavailable);
    }

    private Instant firstVoteExpiry(long caseId, long voter, Instant voteTime) {
        // Serialize activation with revocation of the grant, account or staff approval.
        return jdbc.sql("""
                select g.valid_until from chat_evidence_case_grant g
                join users u on u.id=g.account_id and u.credential_version=g.credential_version
                join auth_staff_approval a on a.account_id=u.id
                where g.case_id=? and g.account_id=? and g.authority='HOLD_AUTHORIZER'
                  and g.revoked_at is null and g.approved_at<=?
                  and binary u.status='ACTIVE' and binary u.auth_provider='LOCAL'
                  and binary u.role='ADMIN' and u.email_verified_at is not null and u.identity_hold=false
                for share
                """).params(caseId, voter, utc(voteTime))
                .query((rs, ignored) -> utcInstant(rs, 1)).optional().orElseThrow(EvidenceGovernance::conflict);
    }

    private Instant requireCaseAuthority(Actor actor, long caseId, Set<Authority> allowed) {
        Instant now = clock.now();
        return jdbc.sql("""
                select valid_until from chat_evidence_case_grant
                where case_id=:caseId and account_id=:actor and credential_version=:version and authority in (:allowed)
                  and revoked_at is null and approved_at<=:now and valid_until>:now for share
                """).param("caseId", caseId).param("actor", actor.id()).param("version", actor.version())
                .param("allowed", allowed.stream().map(Authority::name).toList()).param("now", utc(now))
                .query((rs, ignored) -> utcInstant(rs, 1)).optional().orElseThrow(EvidenceGovernance::unavailable);
    }

    private <T> T execute(Authentication auth, Scope scope, Action action, Set<Authority> allowed,
                          Function<Actor, T> work) {
        if (!enabled) throw unavailable();
        if (scope.caseId() <= 0) throw unavailable();
        Long actorId = null;
        try {
            actorId = current.evidence(auth).accountId();
            return operation.execute(status -> {
                AppUser user = current.requireWriter(auth);
                var actor = new Actor(user.getId(), user.getCredentialVersion());
                Instant validUntil = requireCaseAuthority(actor, scope.caseId(), allowed);
                if (!staff.hasFreshSensitiveAuthority(auth, user)) throw unavailable();
                T result = work.apply(actor);
                if (!clock.now().isBefore(validUntil)) throw unavailable();
                return result;
            });
        } catch (RuntimeException failure) {
            boolean denied = failure instanceof ResponseStatusException response && response.getStatusCode().is4xxClientError();
            recordFailure(actorId, scope, action, denied ? Outcome.DENIED : Outcome.FAILED);
            if (denied) throw failure;
            LOG.warn("Evidence operation failed, action={}, caseId={}, reference={}", action, scope.caseId(), scope.ref());
            throw new ResponseStatusException(SERVICE_UNAVAILABLE, "Evidence operation unavailable");
        }
    }

    private void recordFailure(Long actorId, Scope scope, Action action, Outcome outcome) {
        try {
            failedAudit.executeWithoutResult(status ->
                    audit.append(actorId, scope.caseId(), scope.ref(), scope.holdId(), action, outcome));
        } catch (RuntimeException failure) {
            LOG.warn("Evidence audit unavailable, action={}, caseId={}, reference={}", action, scope.caseId(), scope.ref());
        }
    }

    private static HoldStatus status(UUID id, State state, Instant deadline, Instant due) {
        return new HoldStatus(id, state.name(), deadline, due);
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(NOT_FOUND, "Evidence unavailable");
    }

    private static ResponseStatusException conflict() {
        return new ResponseStatusException(CONFLICT, "Hold action is unavailable");
    }

    static LocalDateTime utc(Instant instant) { return LocalDateTime.ofInstant(instant, ZoneOffset.UTC); }

    private static Instant utcInstant(ResultSet rs, int index) throws SQLException {
        var value = rs.getObject(index, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static Instant instant(BigDecimal epoch) {
        long seconds = epoch.longValue();
        return Instant.ofEpochSecond(seconds, epoch.subtract(BigDecimal.valueOf(seconds)).movePointRight(9).longValueExact());
    }
}
