package com.unimatelk.integration;

import com.jayway.jsonpath.JsonPath;
import com.unimatelk.evidence.EvidenceReviewSweep;
import com.unimatelk.identity.VerificationMailer;
import com.unimatelk.recovery.RecoveryMailer;
import com.unimatelk.service.ChatMessageTime;
import com.unimatelk.service.ChatRetentionSweep;
import com.unimatelk.staff.StaffSession;
import com.unimatelk.support.StaffMfaTestFixtures;
import com.unimatelk.support.TestAccountSessions;
import com.unimatelk.support.UploadTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@SpringBootTest(properties = {
        "app.identity.mode=enforcing",
        "app.identity.base-url=https://synthetic.example.invalid",
        "app.identity.reenrollment.active-key=1",
        "app.identity.reenrollment.keys=1:c3ludGhldGljLWFjYy1jLXRlc3Qta2V5LW9ubHktMzItYnl0ZXM=",
        "app.moderation-evidence.enabled=true",
        "app.approved-admin-account-ids=5",
        "spring.datasource.hikari.data-source-properties.connectionTimeZone=UTC",
        "spring.datasource.hikari.data-source-properties.forceConnectionTimeZoneToSession=true",
        "spring.jpa.show-sql=false"
})
@ContextConfiguration(initializers = B02MySqlIntegrationTest.DisposableDatabaseGuard.class)
@Import({EvidenceGovernanceMySqlIntegrationTest.CutoverFixture.class, StaffMfaTestFixtures.VerifiedFactors.class})
@EnabledIfEnvironmentVariable(named = "UNIMATELK_DISPOSABLE_MYSQL_TEST", matches = "true")
class EvidenceGovernanceMySqlIntegrationTest {
    private static final String TEXT = "Synthetic original only for the assigned evidence reader";
    private static final String PASSWORD_HASH = new BCryptPasswordEncoder().encode("Synthetic-evidence-fixture");
    private static final JsonMapper JSON = new JsonMapper();

    @Autowired WebApplicationContext context;
    @Autowired Environment environment;
    @Autowired JdbcTemplate jdbc;
    @Autowired StaffSession staffSession;
    @Autowired ChatRetentionSweep purge;
    @Autowired EvidenceReviewSweep reviews;
    @Autowired PlatformTransactionManager manager;
    @MockitoBean ChatMessageTime time;
    @MockitoBean(name = "verificationMailer") VerificationMailer verificationMailer;
    @MockitoBean(name = "recoveryMailer") RecoveryMailer recoveryMailer;
    @MockitoSpyBean JdbcClient auditJdbc;

    private final AtomicReference<Instant> now = new AtomicReference<>();
    private final ThreadLocal<Instant> threadTime = new ThreadLocal<>();
    private MockMvc mvc;

    @TestConfiguration(proxyBeanMethods = false)
    static class CutoverFixture {
        @Bean
        FlywayMigrationStrategy evidenceDisposableCutover() {
            return flyway -> {
                var jdbc = new JdbcTemplate(flyway.getConfiguration().getDataSource());
                if (!"unimatelk_p04_evidence_disposable".equals(jdbc.queryForObject("SELECT DATABASE()", String.class))) {
                    throw new IllegalStateException("Expected the dedicated disposable governance schema");
                }
                flyway.migrate();
                jdbc.update("update auth_identity_cutover set enforcement_at=UTC_TIMESTAMP(3) where id=1 and enforcement_at is null");
                jdbc.update("""
                        insert ignore into users(id,email,name,role,status,auth_provider,password_hash,
                        verified_email,email_verified_at,email_verification_method)
                        values (5,'evidence-main-admin@example.invalid','Synthetic Owner','ADMIN','ACTIVE','LOCAL',
                        ?,'evidence-main-admin@example.invalid',utc_timestamp(3),'MAILBOX')
                        """, PASSWORD_HASH);
                jdbc.update("insert ignore into auth_staff_approval(account_id) values (5)");
            };
        }
    }

    @BeforeEach
    void setUp() {
        mvc = webAppContextSetup(context).apply(springSecurity()).build();
        now.set(Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
        when(time.now()).thenAnswer(call -> threadTime.get() == null ? now.get() : threadTime.get());
        when(staffSession.authorizedSensitive(anyLong(), anyLong(), anyList())).thenReturn(true);
    }

    @Test
    void originalsAndAttachmentsRequireTheirOwnCurrentCaseAndFreshAssertion() throws Exception {
        Fixture f = fixture(true);
        Account reader = grant(f.scope, "READER");
        Account expiredReader = grant(f.scope, "READER");
        Account otherOfficer = grant(f.scope, "HOLD_AUTHORIZER");
        Account ordinary = account(true);
        Account student = account(false);
        Account owner = lookup(5);
        Scope otherCase = link(f.message, student.id());
        Scope unknown = new Scope(f.scope.caseId(), UUID.randomUUID());

        mvc.perform(as(reader, get(f.scope.path()))).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.text").value(TEXT))
                .andExpect(jsonPath("$.attachmentUrl").doesNotExist());
        mvc.perform(as(reader, get(f.scope.path() + "/attachment"))).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Disposition", "attachment"))
                .andExpect(content().bytes(UploadTestSupport.image("png")));
        mvc.perform(as(reader, head(f.scope.path() + "/attachment"))).andExpect(status().isOk())
                .andExpect(content().bytes(new byte[0]));
        for (Account unassigned : List.of(owner, ordinary, student, otherOfficer)) {
            mvc.perform(as(unassigned, get(f.scope.path()))).andExpect(status().isNotFound());
            mvc.perform(as(unassigned, get(f.scope.path() + "/attachment"))).andExpect(status().isNotFound());
        }
        mvc.perform(get(f.scope.path())).andExpect(status().isUnauthorized());
        mvc.perform(as(reader, get(otherCase.path()))).andExpect(status().isNotFound());
        mvc.perform(as(reader, get(unknown.path()))).andExpect(status().isNotFound());
        mvc.perform(as(reader, get(new Scope(f.scope.caseId(), otherCase.ref()).path()))).andExpect(status().isNotFound());
        when(staffSession.authorizedSensitive(eq(reader.id()), anyLong(), anyList())).thenReturn(false);
        mvc.perform(as(reader, get(f.scope.path()))).andExpect(status().isNotFound());
        when(staffSession.authorizedSensitive(eq(reader.id()), anyLong(), anyList())).thenReturn(true);

        jdbc.update("update chat_evidence_case_grant set revoked_at=? where case_id=? and account_id=?",
                utc(now.get()), f.scope.caseId(), reader.id());
        mvc.perform(as(reader, get(f.scope.path()))).andExpect(status().isNotFound());
        jdbc.update("update chat_evidence_case_grant set valid_until=? where case_id=? and account_id=?",
                utc(now.get()), f.scope.caseId(), expiredReader.id());
        mvc.perform(as(expiredReader, get(f.scope.path()))).andExpect(status().isNotFound());

        jdbc.update("update users set credential_version=credential_version+1 where id=?", expiredReader.id());
        jdbc.update("update chat_evidence_case_grant set valid_until=? where case_id=? and account_id=?",
                utc(now.get().plus(Duration.ofDays(10))), f.scope.caseId(), expiredReader.id());
        mvc.perform(as(lookup(expiredReader.id()), get(f.scope.path()))).andExpect(status().isNotFound());

        mvc.perform(as(f.sender, get(f.attachmentUrl))).andExpect(status().isNotFound());
        mvc.perform(as(f.sender, get("/api/chat/rooms/" + f.room + "/messages/" + f.message)))
                .andExpect(status().isNotFound());
        mvc.perform(as(f.sender, get("/api/chat/rooms/" + f.room + "/messages")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].type").value("DELETED"))
                .andExpect(content().string(not(containsString(TEXT))));
        assertEquals(1, auditCount(f.scope, reader, "READ_TEXT", "DISCLOSURE_INITIATED"));
        assertEquals(2, auditCount(f.scope, reader, "READ_ATTACHMENT", "DISCLOSURE_INITIATED"));
        assertEquals(1, auditCount(f.scope, owner, "READ_TEXT", "DENIED"));
        assertEquals(1, auditCount(otherCase, reader, "READ_TEXT", "DENIED"));
    }

    @Test
    void authorizationSeparationReviewEscalationReleaseAndOriginalPurgeSchedule() throws Exception {
        Fixture f = fixture(true);
        var requester = grant(f.scope, "HOLD_AUTHORIZER");
        var first = grant(f.scope, "HOLD_AUTHORIZER");
        var second = grant(f.scope, "HOLD_AUTHORIZER");
        var reviewer = grant(f.scope, "HOLD_REVIEWER");
        var reader = grant(f.scope, "READER");
        Scope otherCase = link(f.message, f.sender.id());
        grant(otherCase, reader, "READER");
        grant(otherCase, reviewer, "HOLD_REVIEWER");

        mvc.perform(as(reader, post(f.scope.path() + "/holds").with(csrf())
                        .contentType(APPLICATION_JSON).content(proposal())))
                .andExpect(status().isNotFound());
        mvc.perform(as(requester, post(f.scope.path() + "/holds")
                        .contentType(APPLICATION_JSON).content(proposal())))
                .andExpect(status().isForbidden());
        UUID hold = propose(f.scope, requester);
        assertEquals(409, decision(f.scope, hold, requester, "approve"));
        assertEquals(404, decision(f.scope, hold, reader, "approve"));
        assertEquals(404, decision(f.scope, hold, reviewer, "approve"));
        mvc.perform(as(first, get(f.scope.hold(hold))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.justification").value("Synthetic case preservation rationale"))
                .andExpect(content().string(not(containsString(TEXT))));
        assertEquals(200, decision(f.scope, hold, first, "approve"));
        assertEquals(409, decision(f.scope, hold, first, "approve"));
        assertEquals("PENDING", state(hold));
        assertEquals(200, decision(f.scope, hold, second, "approve"));
        assertEquals("ACTIVE", state(hold));
        assertEquals(409, decision(f.scope, hold, second, "approve"));
        assertEquals(404, decision(f.scope, hold, second, "release"));
        assertEquals(404, decision(otherCase, hold, reviewer, "review"));

        // A historical approver who changes assignments still cannot act as independent reviewer.
        jdbc.update("update chat_evidence_case_grant set authority='HOLD_REVIEWER' where case_id=? and account_id=?",
                f.scope.caseId(), first.id());
        assertEquals(409, decision(f.scope, hold, first, "review"));
        assertEquals(409, decision(f.scope, hold, first, "release"));

        Instant activated = now.get();
        now.set(activated.plus(Duration.ofDays(30)).minusMillis(1));
        reviews.sweep();
        assertEquals("ACTIVE", state(hold));
        now.set(activated.plus(Duration.ofDays(30)));
        reviews.sweep();
        reviews.sweep();
        assertEquals("OVERDUE", state(hold));
        assertEquals(1, auditCount(f.scope, null, "HOLD_OVERDUE", "SUCCESS"));
        assertEquals(200, decision(f.scope, hold, reviewer, "review"));
        assertEquals("ACTIVE", state(hold));

        now.set(f.expires);
        reviews.sweep();
        purge.sweep();
        assertTrue(Files.isRegularFile(f.attachment));
        assertEquals(1, retained(f.message));
        mvc.perform(as(reader, get(otherCase.path()))).andExpect(status().isNotFound());
        mvc.perform(as(reader, get(f.scope.path()))).andExpect(status().isNotFound());
        assertEquals("OVERDUE", state(hold));

        assertEquals(200, decision(f.scope, hold, reviewer, "review"));
        mvc.perform(as(reader, get(f.scope.path()))).andExpect(status().isOk());
        assertEquals(200, decision(f.scope, hold, reviewer, "release"));
        assertEquals("RELEASED", state(hold));
        mvc.perform(as(reader, get(f.scope.path()))).andExpect(status().isNotFound());
        purge.sweep();
        assertEquals(0, retained(f.message));
        assertFalse(Files.exists(f.attachment));
        assertEquals(1, auditCount(f.scope, second, "HOLD_ACTIVATE", "SUCCESS"));
        assertEquals(2, auditCount(f.scope, reviewer, "HOLD_REVIEW", "SUCCESS"));
        assertEquals(1, auditCount(f.scope, reviewer, "HOLD_RELEASE", "SUCCESS"));
    }

    @Test
    void expiredPendingAndRevokedFirstVotesCannotBecomeActive() throws Exception {
        Fixture f = fixture(false);
        var requester = grant(f.scope, "HOLD_AUTHORIZER");
        var first = grant(f.scope, "HOLD_AUTHORIZER");
        var second = grant(f.scope, "HOLD_AUTHORIZER");
        var reviewer = grant(f.scope, "HOLD_REVIEWER");
        UUID stale = propose(f.scope, requester);
        assertEquals(200, decision(f.scope, stale, first, "approve"));
        jdbc.update("update chat_evidence_case_grant set revoked_at=? where case_id=? and account_id=?",
                utc(now.get()), f.scope.caseId(), first.id());
        assertEquals(409, decision(f.scope, stale, second, "approve"));
        assertEquals(200, decision(f.scope, stale, reviewer, "release"));
        assertEquals("WITHDRAWN", state(stale));
        UUID pending = propose(f.scope, requester);
        now.set(f.expires);
        assertEquals(409, decision(f.scope, pending, second, "approve"));
        reviews.sweep();
        assertEquals("EXPIRED", state(pending));
        purge.sweep();
        assertEquals(0, retained(f.message));
        assertEquals(1, auditCount(f.scope, null, "HOLD_EXPIRE", "SUCCESS"));
    }

    @Test
    void overdueReviewAndReleaseBeforeSweepEachRecordOneMissedDeadline() throws Exception {
        Fixture f = fixture(false);
        UUID hold = propose(f.scope, grant(f.scope, "HOLD_AUTHORIZER"));
        var reviewer = grant(f.scope, "HOLD_REVIEWER");
        assertEquals(200, decision(f.scope, hold, grant(f.scope, "HOLD_AUTHORIZER"), "approve"));
        assertEquals(200, decision(f.scope, hold, grant(f.scope, "HOLD_AUTHORIZER"), "approve"));
        now.set(now.get().plus(Duration.ofDays(30)));
        assertEquals(200, decision(f.scope, hold, reviewer, "review"));
        reviews.sweep();
        assertEquals(1, auditCount(f.scope, null, "HOLD_OVERDUE", "SUCCESS"));
        now.set(now.get().plus(Duration.ofDays(30)));
        assertEquals(200, decision(f.scope, hold, reviewer, "release"));
        reviews.sweep();
        assertEquals(2, auditCount(f.scope, null, "HOLD_OVERDUE", "SUCCESS"));
        assertEquals("RELEASED", state(hold));
    }

    @Test
    void activationWaitsForFirstVoterApprovalWithdrawal() throws Exception {
        Fixture f = fixture(false);
        var first = grant(f.scope, "HOLD_AUTHORIZER");
        var second = grant(f.scope, "HOLD_AUTHORIZER");
        UUID hold = propose(f.scope, grant(f.scope, "HOLD_AUTHORIZER"));
        assertEquals(200, decision(f.scope, hold, first, "approve"));
        var locked = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var retiring = pool.submit(() -> new TransactionTemplate(manager).executeWithoutResult(tx -> {
                jdbc.update("delete from auth_staff_approval where account_id=?", first.id());
                locked.countDown();
                try {
                    assertTrue(finish.await(6, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    throw new AssertionError(interrupted);
                }
            }));
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            var approving = pool.submit(() -> decision(f.scope, hold, second, "approve"));
            try {
                assertThrows(TimeoutException.class, () -> approving.get(300, TimeUnit.MILLISECONDS));
            } finally {
                finish.countDown();
            }
            retiring.get(5, TimeUnit.SECONDS);
            assertEquals(409, approving.get(5, TimeUnit.SECONDS));
        }
        assertEquals("PENDING", state(hold));
        assertEquals(0, auditCount(f.scope, second, "HOLD_ACTIVATE", "SUCCESS"));
    }

    @Test
    void concurrentApproversOnlyActivateOnce() throws Exception {
        Fixture f = fixture(false);
        var requester = grant(f.scope, "HOLD_AUTHORIZER");
        var first = grant(f.scope, "HOLD_AUTHORIZER");
        var second = grant(f.scope, "HOLD_AUTHORIZER");
        UUID hold = propose(f.scope, requester);
        assertEquals(200, decision(f.scope, hold, first, "approve"));
        var go = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> { await(go); return decision(f.scope, hold, second, "approve"); });
            var b = pool.submit(() -> { await(go); return decision(f.scope, hold, second, "approve"); });
            go.countDown();
            assertEquals(List.of(200, 409), List.of(a.get(8, TimeUnit.SECONDS), b.get(8, TimeUnit.SECONDS)).stream().sorted().toList());
        }
        assertEquals(1, auditCount(f.scope, second, "HOLD_ACTIVATE", "SUCCESS"));
    }

    @Test
    void purgeRechecksProtectionAfterWaitingForTheHoldingTransaction() throws Exception {
        Fixture f = fixture(true);
        var requester = grant(f.scope, "HOLD_AUTHORIZER");
        var first = grant(f.scope, "HOLD_AUTHORIZER");
        var second = grant(f.scope, "HOLD_AUTHORIZER");
        UUID hold = propose(f.scope, requester);
        assertEquals(200, decision(f.scope, hold, first, "approve"));

        var approved = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var approval = pool.submit(() -> transaction.execute(status -> {
                threadTime.set(f.expires.minusMillis(1));
                try {
                    assertEquals(200, decision(f.scope, hold, second, "approve"));
                    approved.countDown();
                    await(finish);
                    return true;
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                } finally {
                    threadTime.remove();
                }
            }));
            try {
                await(approved);
                var sweep = pool.submit(() -> {
                    threadTime.set(f.expires);
                    try { purge.sweep(); } finally { threadTime.remove(); }
                });
                assertThrows(TimeoutException.class, () -> sweep.get(250, TimeUnit.MILLISECONDS));
                finish.countDown();
                assertEquals(Boolean.TRUE, approval.get(5, TimeUnit.SECONDS));
                sweep.get(5, TimeUnit.SECONDS);
                assertEquals("ACTIVE", state(hold));
                assertEquals(1, retained(f.message));
                assertTrue(Files.isRegularFile(f.attachment));
            } finally {
                finish.countDown();
            }
        }
    }

    @Test
    void auditStoreFailurePreventsDisclosureAndRollsBackApproval() throws Exception {
        Fixture f = fixture(false);
        var reader = grant(f.scope, "READER");
        var requester = grant(f.scope, "HOLD_AUTHORIZER");
        var first = grant(f.scope, "HOLD_AUTHORIZER");
        UUID hold = propose(f.scope, requester);
        doThrow(new DataAccessResourceFailureException("Synthetic audit outage"))
                .when(auditJdbc).sql(contains("insert into chat_evidence_audit"));
        try {
            mvc.perform(as(reader, get(f.scope.path()))).andExpect(status().isServiceUnavailable())
                    .andExpect(content().string(not(containsString(TEXT))));
            assertEquals(503, decision(f.scope, hold, first, "approve"));
            assertNull(jdbc.queryForObject("select first_approver from chat_evidence_hold where hold_id=uuid_to_bin(?)",
                    Long.class, hold.toString()));
        } finally {
            doCallRealMethod().when(auditJdbc).sql(contains("insert into chat_evidence_audit"));
        }
        assertEquals(200, decision(f.scope, hold, first, "approve"));
        assertEquals(1, auditCount(f.scope, first, "HOLD_APPROVE", "SUCCESS"));
    }

    private record Account(long id, String email, long version) {}
    private record Scope(long caseId, UUID ref) {
        String path() { return "/api/moderation/evidence/cases/" + caseId + "/items/" + ref; }
        String hold(UUID hold) { return path() + "/holds/" + hold; }
    }
    private record Fixture(Scope scope, long room, long message, Account sender, Instant expires,
                           String attachmentUrl, Path attachment) {}

    private Fixture fixture(boolean image) throws Exception {
        Account sender = account(false), peer = account(false);
        jdbc.update("insert into chat_rooms (created_at) values (utc_timestamp())");
        long room = jdbc.queryForObject("select max(id) from chat_rooms", Long.class);
        jdbc.update("""
                insert into chat_members(room_id,user_id,joined_at) values (?,?,utc_timestamp()),(?,?,utc_timestamp())
                """, room, sender.id(), room, peer.id());
        jdbc.update("insert into messages (room_id,sender_user_id,type) values (?,?,'DELETED')", room, sender.id());
        long message = jdbc.queryForObject("select max(id) from messages where room_id=?", Long.class, room);
        String path = "chat/" + room + "/u" + sender.id() + "-" + UUID.randomUUID() + ".png";
        Path attachment = Path.of(environment.getRequiredProperty("app.uploads-dir")).resolve(path);
        if (image) {
            Files.createDirectories(attachment.getParent());
            Files.write(attachment, UploadTestSupport.image("png"));
        }
        String url = image ? "/uploads/" + path : null;
        Instant expires = now.get().plus(Duration.ofDays(60));
        var expiration = BigDecimal.valueOf(expires.toEpochMilli(), 3);
        jdbc.update("""
                insert into chat_message_retention (message_id,room_id,original_type,original_content,attachment_url,expires_at,retry_after)
                values (?,?,?,?,?,from_unixtime(?),from_unixtime(?))
                """, message, room, image ? "IMAGE" : "TEXT", TEXT, url, expiration, expiration);
        return new Fixture(link(message, sender.id()), room, message, sender, expires, url, attachment);
    }

    private Scope link(long message, long subject) {
        jdbc.update("insert into moderation_cases(reported_user_id,status) values (?,'OPEN')", subject);
        long caseId = jdbc.queryForObject("select max(id) from moderation_cases", Long.class);
        UUID ref = UUID.randomUUID();
        jdbc.update("""
                insert into chat_evidence_case_item(evidence_ref,case_id,message_id,approved_by_operator,approved_at)
                values (uuid_to_bin(?),?,?,1000,?)
                """, ref.toString(), caseId, message, utc(now.get().minusSeconds(10)));
        return new Scope(caseId, ref);
    }

    private Account grant(Scope scope, String role) {
        Account actor = account(true);
        grant(scope, actor, role);
        return actor;
    }

    private void grant(Scope scope, Account actor, String role) {
        jdbc.update("""
                insert into chat_evidence_case_grant(case_id,account_id,credential_version,authority,
                    approved_by_operator,approved_at,valid_until) values (?,?,?,?,1000,?,?)
                """, scope.caseId(), actor.id(), actor.version(), role,
                utc(now.get().minusSeconds(10)), utc(now.get().plus(Duration.ofDays(365))));
    }

    private Account account(boolean staff) {
        String email = "governance-" + UUID.randomUUID() + "@example.invalid";
        jdbc.update("""
                insert into users(email,name,role,status,auth_provider,password_hash,verified_email,
                    email_verified_at,email_verification_method)
                values (?,'Synthetic Evidence QA',?,'ACTIVE','LOCAL',?,?,utc_timestamp(3),'MAILBOX')
                """, email, staff ? "ADMIN" : "STUDENT", PASSWORD_HASH, email);
        long id = jdbc.queryForObject("select id from users where email=?", Long.class, email);
        if (staff) jdbc.update("insert into auth_staff_approval(account_id) values (?)", id);
        return lookup(id);
    }

    private Account lookup(long id) {
        return jdbc.queryForObject("select id,email,credential_version from users where id=?", (rs, ignored) ->
                new Account(rs.getLong(1), rs.getString(2), rs.getLong(3)), id);
    }

    private static MockHttpServletRequestBuilder as(Account actor, MockHttpServletRequestBuilder request) {
        return request.with(authentication(TestAccountSessions.local(actor.id(), actor.email(), actor.version())));
    }

    private UUID propose(Scope scope, Account actor) throws Exception {
        MvcResult response = mvc.perform(as(actor, post(scope.path() + "/holds").with(csrf())
                        .contentType(APPLICATION_JSON).content(proposal())))
                .andExpect(status().isOk()).andReturn();
        return UUID.fromString(JsonPath.read(response.getResponse().getContentAsString(), "$.holdId"));
    }

    private static String proposal() {
        return JSON.writeValueAsString(Map.of("kind", "SAFETY", "justification", "Synthetic case preservation rationale"));
    }

    private int decision(Scope scope, UUID hold, Account actor, String action) throws Exception {
        return mvc.perform(as(actor, post(scope.hold(hold) + "/" + action).with(csrf())))
                .andReturn().getResponse().getStatus();
    }

    private String state(UUID hold) {
        return jdbc.queryForObject("select state from chat_evidence_hold where hold_id=uuid_to_bin(?)", String.class, hold.toString());
    }

    private int retained(long id) {
        return jdbc.queryForObject("select count(*) from chat_message_retention where message_id=?", Integer.class, id);
    }

    private int auditCount(Scope scope, Account actor, String action, String outcome) {
        return jdbc.queryForObject("""
                select count(*) from chat_evidence_audit where case_id=? and evidence_ref=uuid_to_bin(?)
                    and actor_account_id <=> ? and action=? and outcome=?
                """, Integer.class, scope.caseId(), scope.ref().toString(), actor == null ? null : actor.id(), action, outcome);
    }

    private static LocalDateTime utc(Instant instant) { return LocalDateTime.ofInstant(instant, ZoneOffset.UTC); }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(5, TimeUnit.SECONDS));
    }
}
