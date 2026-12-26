package com.unimatelk.staff;

import com.unimatelk.integration.B02MySqlIntegrationTest;
import com.unimatelk.identity.VerificationMailer;
import com.webauthn4j.converter.util.ObjectConverter;
import com.webauthn4j.data.attestation.authenticator.EC2COSEKey;
import com.webauthn4j.data.attestation.statement.COSEAlgorithmIdentifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@SpringBootTest(properties = {
        "app.identity.mode=enforcing", "app.identity.base-url=https://synthetic.example.invalid",
        "app.identity.reenrollment.active-key=1",
        "app.identity.reenrollment.keys=1:c3ludGhldGljLWFjYy1jLXRlc3Qta2V5LW9ubHktMzItYnl0ZXM=",
        "app.approved-admin-account-ids=5", "app.staff.webauthn.rp-id=localhost",
        "app.staff.webauthn.origin=http://localhost", "app.staff.webauthn.disposable-loopback=true",
        "app.staff.main-admin.credential-sha256=4bf5122f344554c53bde2ebb8cd2b7e3d1600ad631c385a5d7cce23c7785459a",
        "app.staff.single-authenticator.expires-at=2000-01-01T00:00:00Z", "spring.jpa.show-sql=false",
        "app.report-threshold=1"
})
@ContextConfiguration(initializers = B02MySqlIntegrationTest.DisposableDatabaseGuard.class)
@EnabledIfEnvironmentVariable(named = "UNIMATELK_DISPOSABLE_MYSQL_TEST", matches = "true")
@EnabledIfEnvironmentVariable(named = "UNIMATELK_STAFF_POLICY_TEST", matches = "true")
@Import(StaffAuthenticatorMySqlTest.Fixture.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class StaffAuthenticatorMySqlTest {
    private static final String PASSWORD = "Synthetic-staff-policy-test-123";
    private static final String STAFF = "/api/auth/staff";
    private static final String USERS = "/api/admin/users";
    private static final String NETWORK_A = "192.0.2.81";
    private static final String NETWORK_B = "2001:db8::41";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ObjectConverter CBOR = new ObjectConverter();

    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean(name = "verificationMailer") VerificationMailer verificationMailer;
    private MockMvc mvc;

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixture {
        @Bean
        FlywayMigrationStrategy initializeDedicatedStaffPolicySchema() {
            return flyway -> {
                var jdbc = new JdbcTemplate(flyway.getConfiguration().getDataSource());
                String database = jdbc.queryForObject("SELECT DATABASE()", String.class);
                if (database == null || !database.matches("unimatelk_staff_policy_[a-z0-9]+_disposable")) {
                    throw new IllegalStateException("Expected a dedicated disposable staff policy schema");
                }
                flyway.migrate();
                jdbc.update("UPDATE auth_identity_cutover SET enforcement_at=UTC_TIMESTAMP(3) WHERE id=1");
                var hash = new BCryptPasswordEncoder(4).encode(PASSWORD);
                for (int id : new int[]{5, 41, 42, 43}) {
                    jdbc.update("""
                            INSERT INTO users (id,email,name,role,status,auth_provider,password_hash,last_active_at,
                                verified_email,email_verified_at,email_verification_method)
                            VALUES (?,?,'Synthetic Staff Policy',?,'ACTIVE','LOCAL',?,UTC_TIMESTAMP(3),?,UTC_TIMESTAMP(3),'MAILBOX')
                            """, id, email(id), id == 5 ? "ADMIN" : "STUDENT", hash, email(id));
                }
                jdbc.update("INSERT INTO auth_staff_approval (account_id) VALUES (5)");
                jdbc.update("""
                        INSERT INTO reports (reporter_user_id,reported_user_id,reason,status,created_at)
                        VALUES (42,5,'Synthetic owner report','OPEN',UTC_TIMESTAMP(3))
                        """);
            };
        }
    }

    @Test
    void permanentOwnerAndOnePasskeyAdminEnforceMembershipAcrossNetworks() throws Exception {
        mvc = webAppContextSetup(context).apply(springSecurity()).build();
        KeyPair appleFixture = keyPair();
        KeyPair otherOwnerKey = keyPair();
        seedVerified(5, 1, appleFixture);
        seedVerified(5, 3, otherOwnerKey);
        var owner = login(5, NETWORK_A);
        var student = login(41, NETWORK_B);
        perform(get("/api/me"), owner, NETWORK_A).andExpect(jsonPath("$.role").value("MAIN_ADMIN"))
                .andExpect(jsonPath("$.approvedAdmin").value(false));
        perform(get("/api/me"), student, NETWORK_B).andExpect(jsonPath("$.role").value("STUDENT"));
        perform(get(USERS).header("Forwarded", "for=" + NETWORK_A).header("X-Forwarded-For", NETWORK_A),
                student, NETWORK_B).andExpect(status().isForbidden());
        perform(role(41, "ADMIN"), owner, NETWORK_A).andExpect(status().isForbidden());

        var onlyApple = options(owner, NETWORK_B, "sign-in");
        assertEquals(1, onlyApple.get("allowCredentials").size());
        assertEquals("AQ", onlyApple.get("allowCredentials").get(0).get("id").asString());
        finish(owner, NETWORK_B, "sign-in", otherOwnerKey, 3, onlyApple.get("challenge").asString(), 1)
                .andExpect(status().isForbidden());
        assertKey(owner, NETWORK_B, "sign-in", appleFixture, 1, 1);
        perform(get(USERS).param("role", "MAIN_ADMIN"), owner, NETWORK_A)
                .andExpect(jsonPath("$.totalItems").value(1)).andExpect(jsonPath("$.items[0].role").value("MAIN_ADMIN"));
        perform(role(5, "STUDENT"), owner, NETWORK_A).andExpect(status().isForbidden());
        perform(post("/api/safety/report/5").with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"reason\":\"Synthetic threshold check\"}"), login(43, NETWORK_B), NETWORK_B).andExpect(status().isOk());
        assertEquals("ACTIVE", jdbc.queryForObject("SELECT status FROM users WHERE id=5", String.class));
        perform(post(STAFF + "/remove").with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"id\":\"AQ\",\"lost\":true}"), owner, NETWORK_A).andExpect(status().isForbidden());

        jdbc.execute("""
                CREATE TRIGGER fixture_membership_audit_failure BEFORE INSERT ON privileged_audit_event FOR EACH ROW
                BEGIN
                    IF NEW.action = 'STAFF_APPROVAL_GRANT' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Fixture'; END IF;
                END
                """);
        try {
            perform(role(41, "ADMIN"), owner, NETWORK_B).andExpect(status().isServiceUnavailable());
            assertEquals("STUDENT", jdbc.queryForObject("SELECT role FROM users WHERE id=41", String.class));
            assertEquals(0, approvals(41));
        } finally {
            jdbc.execute("DROP TRIGGER fixture_membership_audit_failure");
        }
        perform(role(41, "ADMIN"), owner, NETWORK_B).andExpect(status().isOk())
                .andExpect(jsonPath("$.eligibleForAdminAccess").value(true));
        assertEquals(1, approvals(41));
        perform(get("/api/me"), student, NETWORK_A).andExpect(status().isUnauthorized());
        var admin = login(41, NETWORK_B);
        perform(get("/api/me"), admin, NETWORK_A).andExpect(jsonPath("$.role").value("ADMIN"));
        perform(get(USERS), admin, NETWORK_A).andExpect(status().isForbidden());

        KeyPair adminKey = keyPair();
        register(admin, NETWORK_B, 41, 2, adminKey);
        perform(post(STAFF + "/sign-in/options").with(csrf()), admin, NETWORK_A).andExpect(status().isForbidden());
        verifyEnrollment(41, 2);
        assertKey(admin, NETWORK_A, "sign-in", adminKey, 2, 1);
        perform(get(USERS).param("role", "ADMIN").param("size", "1").param("page", "1000"),
                admin, NETWORK_B).andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(1));
        perform(role(42, "ADMIN"), admin, NETWORK_A).andExpect(status().isForbidden());
        perform(role(41, "STUDENT"), admin, NETWORK_A).andExpect(status().isForbidden());
        perform(statusChange(5), admin, NETWORK_B).andExpect(status().isForbidden());
        long report = jdbc.queryForObject("SELECT id FROM reports WHERE reported_user_id=5 AND reporter_user_id=42", Long.class);
        perform(patch(USERS + "/42/status").with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"status\":\"TEMP_BLOCKED\"}"), admin, NETWORK_A).andExpect(status().isOk());
        perform(post("/api/admin/reports/" + report + "/resolve").with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"action\":\"BAN\"}"), admin, NETWORK_B).andExpect(status().isForbidden());

        KeyPair replacement = keyPair();
        register(admin, NETWORK_A, 41, 4, replacement);
        verifyEnrollment(41, 4);
        assertKey(admin, NETWORK_B, "step-up", replacement, 4, 1);
        perform(post(STAFF + "/remove").with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"id\":\"Ag\",\"lost\":false}"), admin, NETWORK_A).andExpect(status().isNoContent());
        perform(get(USERS), admin, NETWORK_B).andExpect(status().isUnauthorized());
        var replacementSession = login(41, NETWORK_A);
        assertKey(replacementSession, NETWORK_B, "sign-in", replacement, 4, 2);
        long version = jdbc.queryForObject("SELECT credential_version FROM users WHERE id=41", Long.class);
        perform(role(41, "STUDENT"), owner, NETWORK_A).andExpect(status().isOk());
        assertEquals(0, approvals(41));
        assertTrue(jdbc.queryForObject("SELECT credential_version FROM users WHERE id=41", Long.class) > version);
        perform(get(USERS), replacementSession, NETWORK_B).andExpect(status().isUnauthorized());
        perform(role(41, "ADMIN"), owner, NETWORK_A).andExpect(status().isOk());
        perform(post(STAFF + "/sign-in/options").with(csrf()), login(41, NETWORK_B), NETWORK_A)
                .andExpect(status().isForbidden());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM staff_webauthn_credential WHERE account_id=41 AND revoked_at IS NOT NULL",
                Integer.class));
        assertEquals(3, jdbc.queryForObject("""
                SELECT COUNT(*) FROM privileged_audit_event WHERE actor_id=5 AND target_id=41
                AND action IN ('STAFF_APPROVAL_GRANT','STAFF_APPROVAL_REVOKE') AND outcome='SUCCESS'
                """, Integer.class));
        assertEquals(1, approvals(5));
    }

    private void register(MockHttpSession session, String network, int account, int id, KeyPair key) throws Exception {
        byte[] grant = new byte[32];
        grant[0] = (byte) id;
        jdbc.update("""
                INSERT INTO staff_mfa_enrollment (id,account_id,credential_version,authorization_digest,expires_at)
                SELECT ?,id,credential_version,?,UTC_TIMESTAMP(6)+INTERVAL 10 MINUTE FROM users WHERE id=?
                """, grantId(id), digest(grant), account);
        var options = perform(post(STAFF + "/register/options").with(csrf()).contentType(APPLICATION_JSON)
                .content(JSON.writeValueAsBytes(Map.of("authorization", StaffWebAuthn.encode(grant)))), session, network)
                .andExpect(status().isOk()).andExpect(jsonPath("$.authenticatorSelection.userVerification").value("required"));
        String challenge = JSON.readTree(options.andReturn().getResponse().getContentAsByteArray()).get("challenge").asString();
        byte[] cose = publicKey(key);
        byte[] authData = ByteBuffer.allocate(56 + cose.length).put(rpHash()).put((byte) 0x45).putInt(0)
                .put(new byte[16]).putShort((short) 1).put((byte) id).put(cose).array();
        byte[] attestation = CBOR.getCborConverter().writeValueAsBytes(Map.of("fmt", "none", "attStmt", Map.of(), "authData", authData));
        perform(post(STAFF + "/register/finish").with(csrf()).contentType(APPLICATION_JSON)
                .content(JSON.writeValueAsBytes(Map.of("id", StaffWebAuthn.encode(new byte[]{(byte) id}),
                        "attestationObject", StaffWebAuthn.encode(attestation),
                        "clientDataJSON", StaffWebAuthn.encode(clientData("webauthn.create", challenge))))),
                session, network).andExpect(status().isNoContent());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM staff_mfa_enrollment WHERE id=? AND consumed_at IS NOT NULL AND operator_verified_at IS NULL",
                Integer.class, grantId(id)));
    }

    // Only the fixture database represents the separately authorized operator's verification.
    private void verifyEnrollment(int account, int id) {
        assertEquals(1, jdbc.update("""
                UPDATE staff_mfa_enrollment SET operator_verified_at=UTC_TIMESTAMP(6)
                WHERE id=? AND account_id=? AND consumed_at IS NOT NULL AND expires_at>UTC_TIMESTAMP(6)
                """, grantId(id), account));
    }

    private void seedVerified(int account, int id, KeyPair key) throws Exception {
        jdbc.update("""
                INSERT INTO staff_mfa_enrollment (id,account_id,credential_version,authorization_digest,expires_at,consumed_at,operator_verified_at)
                SELECT ?,id,credential_version,?,UTC_TIMESTAMP(6)+INTERVAL 10 MINUTE,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6) FROM users WHERE id=?
                """, grantId(id), digest(new byte[]{(byte) id}), account);
        jdbc.update("""
                INSERT INTO staff_webauthn_credential (credential_id,account_id,enrollment_id,public_key,aaguid,
                    signature_count,backup_eligible,backed_up) VALUES (?,?,?,?,?,0,0,0)
                """, new byte[]{(byte) id}, account, grantId(id), publicKey(key), new byte[16]);
    }

    private MockHttpSession login(int id, String network) throws Exception {
        return (MockHttpSession) perform(post("/api/auth/login").with(csrf()).contentType(APPLICATION_JSON)
                .content(JSON.writeValueAsBytes(Map.of("email", email(id), "password", PASSWORD))), null, network)
                .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
    }

    private tools.jackson.databind.JsonNode options(MockHttpSession session, String network, String purpose) throws Exception {
        return JSON.readTree(perform(post(STAFF + "/" + purpose + "/options").with(csrf()), session, network)
                .andExpect(status().isOk()).andExpect(jsonPath("$.userVerification").value("required"))
                .andReturn().getResponse().getContentAsByteArray());
    }

    private void assertKey(MockHttpSession session, String network, String purpose, KeyPair key, int id, int counter) throws Exception {
        finish(session, network, purpose, key, id, options(session, network, purpose).get("challenge").asString(), counter)
                .andExpect(status().isNoContent());
    }

    private ResultActions finish(MockHttpSession session, String network, String purpose, KeyPair key,
                                 int id, String challenge, int counter) throws Exception {
        byte[] client = clientData("webauthn.get", challenge);
        byte[] authData = ByteBuffer.allocate(37).put(rpHash()).put((byte) 5).putInt(counter).array();
        var signature = Signature.getInstance("SHA256withECDSA");
        signature.initSign(key.getPrivate());
        signature.update(authData);
        signature.update(digest(client));
        return perform(post(STAFF + "/" + purpose + "/finish").with(csrf()).contentType(APPLICATION_JSON)
                .content(JSON.writeValueAsBytes(Map.of("id", StaffWebAuthn.encode(new byte[]{(byte) id}),
                        "clientDataJSON", StaffWebAuthn.encode(client), "authenticatorData", StaffWebAuthn.encode(authData),
                        "signature", StaffWebAuthn.encode(signature.sign())))), session, network);
    }

    private ResultActions perform(MockHttpServletRequestBuilder request, MockHttpSession session, String network) throws Exception {
        if (session != null && !session.isInvalid()) request.session(session);
        return mvc.perform(request.with(incoming -> {
            incoming.setRemoteAddr(network);
            return incoming;
        }));
    }

    private static MockHttpServletRequestBuilder role(int id, String role) {
        return patch(USERS + "/" + id + "/role").with(csrf()).contentType(APPLICATION_JSON)
                .content(JSON.writeValueAsBytes(Map.of("role", role)));
    }

    private static MockHttpServletRequestBuilder statusChange(int id) {
        return patch(USERS + "/" + id + "/status").with(csrf()).contentType(APPLICATION_JSON).content("{\"status\":\"BANNED\"}");
    }

    private int approvals(int id) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM auth_staff_approval WHERE account_id=?", Integer.class, id);
    }

    private static String email(int id) { return "staff-policy-" + id + "@example.invalid"; }
    private static byte[] grantId(int id) { return ByteBuffer.allocate(16).putLong(0).putLong(id).array(); }
    private static byte[] digest(byte[] bytes) throws Exception { return MessageDigest.getInstance("SHA-256").digest(bytes); }
    private static byte[] rpHash() throws Exception { return digest("localhost".getBytes(StandardCharsets.UTF_8)); }

    private static KeyPair keyPair() throws Exception {
        var generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    private static byte[] publicKey(KeyPair key) {
        return CBOR.getCborConverter().writeValueAsBytes(EC2COSEKey.create((ECPublicKey) key.getPublic(), COSEAlgorithmIdentifier.ES256));
    }

    private static byte[] clientData(String type, String challenge) {
        return JSON.writeValueAsBytes(Map.of("type", type, "challenge", challenge, "origin", "http://localhost"));
    }
}
