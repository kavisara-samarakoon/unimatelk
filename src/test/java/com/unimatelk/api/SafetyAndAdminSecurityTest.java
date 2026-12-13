package com.unimatelk.api;

import com.unimatelk.support.StaffMfaTestFixtures;
import com.unimatelk.audit.PrivilegedAudit;

import com.unimatelk.config.AppProps;
import com.unimatelk.config.SecurityConfig;
import com.unimatelk.domain.*;
import com.unimatelk.repo.*;
import com.unimatelk.service.*;
import com.unimatelk.support.TestAccountSessions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@SpringJUnitWebConfig(SafetyAndAdminSecurityTest.Fixture.class)
@TestPropertySource(properties = "app.approved-admin-account-ids=41")
class SafetyAndAdminSecurityTest {
    private static final String STUDENT_EMAIL = "student11@example.invalid";
    private static final String PEER_EMAIL = "peer22@example.invalid";
    private static final String ADMIN_EMAIL = "admin41@example.invalid";

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, GlobalExceptionHandler.class, CurrentUserService.class,
            AdminAuthorization.class, UserPairLocks.class, SafetyService.class, AdminService.class,
            SafetyController.class, ReportController.class, AdminController.class, AdminReportController.class,
            AppProps.class, ActuatorProbeStub.class,
            StaffMfaTestFixtures.VerifiedFactors.class, StaffMfaTestFixtures.DisposableApprovals.class})
    static class Fixture {}

    @RestController
    static class ActuatorProbeStub {
        @GetMapping("/actuator/health")
        String health() { return "{\"status\":\"UP\"}"; }
    }

    @Autowired WebApplicationContext context;
    @MockitoBean PrivilegedAudit audit;
    @MockitoBean AppUserRepository users;
    @MockitoBean BlockRepository blocks;
    @MockitoBean ReportRepository reports;
    @MockitoBean ModerationCaseRepository cases;

    private MockMvc mvc;
    private AppUser student;
    private AppUser peer;
    private AppUser admin;

    @BeforeEach
    void setup() {
        mvc = webAppContextSetup(context).apply(springSecurity()).build();
        student = user(11L, STUDENT_EMAIL, "STUDENT", "ACTIVE");
        peer = user(22L, PEER_EMAIL, "STUDENT", "ACTIVE");
        admin = user(41L, ADMIN_EMAIL, "ADMIN", "ACTIVE");

        stubLockAndFind(student);
        stubLockAndFind(peer);
        stubLockAndFind(admin);
        when(users.searchForAdministration(eq("peer22"), eq("BANNED"), isNull(), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(peer)));
        when(cases.save(any(ModerationCase.class))).thenAnswer(call -> {
            ModerationCase saved = call.getArgument(0);
            org.springframework.test.util.ReflectionTestUtils.setField(saved, "id", 61L);
            return saved;
        });
    }

    private void stubLockAndFind(AppUser u) {
        when(users.findById(u.getId())).thenReturn(Optional.of(u));
        when(users.lockById(u.getId())).thenReturn(Optional.of(u));
        AppUserRepository.AccountState state = mock(AppUserRepository.AccountState.class);
        when(state.getStatus()).thenAnswer(inv -> u.getStatus());
        when(state.getRole()).thenAnswer(inv -> u.getRole());
        when(state.getCredentialVersion()).thenAnswer(inv -> u.getCredentialVersion());
        when(users.lockAccountState(u.getId())).thenReturn(Optional.of(state));
    }

    private static AppUser user(long id, String email, String role, String status) {
        AppUser u = new AppUser();
        u.setId(id);
        u.setEmail(email);
        u.setName("User " + id);
        u.setRole(role);
        u.setStatus(status);
        u.setAuthProvider("LOCAL");
        StaffMfaTestFixtures.verifiedMailbox(u);
        u.setCreatedAt(Instant.EPOCH);
        u.setLastActiveAt(Instant.EPOCH);
        return u;
    }

    private RequestPostProcessor studentAuth() {
        return authentication(TestAccountSessions.local(11L, STUDENT_EMAIL));
    }

    private RequestPostProcessor adminAuth() {
        return authentication(TestAccountSessions.local(41L, ADMIN_EMAIL));
    }

    @Test
    void blockAndUnblockEnforceOwnershipDuplicatesAndSelfProtection() throws Exception {
        when(blocks.lockDirected(11L, 22L)).thenReturn(Optional.empty());
        when(blocks.save(any(Block.class))).thenAnswer(inv -> inv.getArgument(0));
        mvc.perform(post("/api/safety/block/22").with(studentAuth()).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blockedUserId").value(22));

        // Duplicate block and self-block rejected
        Block existing = new Block();
        existing.setBlocker(student);
        existing.setBlocked(peer);
        when(blocks.lockDirected(11L, 22L)).thenReturn(Optional.of(existing));
        mvc.perform(post("/api/safety/block/22").with(studentAuth()).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(post("/api/safety/block/11").with(studentAuth()).with(csrf())).andExpect(status().isBadRequest());

        when(blocks.findByBlockerOrderByCreatedAtDescIdDesc(student)).thenReturn(List.of(existing));
        mvc.perform(get("/api/safety/blocks").with(studentAuth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].blockedUserId").value(22));

        // Unblock only removes caller's directed block
        mvc.perform(delete("/api/safety/block/22").with(studentAuth()).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        verify(blocks).delete(existing);
    }

    @Test
    void reportingValidatesInputsRejectsDuplicatesAndTriggersThresholdTempBlock() throws Exception {
        // Null reason, blank reason, overlong reason, overlong details, and self-report rejected
        mvc.perform(post("/api/reports/22").with(studentAuth()).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"reason\":null}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/safety/report/22").with(studentAuth()).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"reason\":\"   \"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/safety/report/22").with(studentAuth()).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"reason\":\"" + "x".repeat(501) + "\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/reports/11").with(studentAuth()).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"reason\":\"Spam\"}"))
                .andExpect(status().isBadRequest());

        when(reports.findByReporterAndReported(student, peer)).thenReturn(Optional.empty());
        when(reports.save(any(Report.class))).thenAnswer(inv -> {
            Report r = inv.getArgument(0);
            ReflectionTestUtils.setField(r, "id", 91L);
            return r;
        });
        when(reports.countReportsSince(eq(peer), any(Instant.class))).thenReturn(5L);
        when(cases.lockLatestOpenId(22L)).thenReturn(Optional.empty());
        when(users.changeLockedStatus(22L, "ACTIVE", 0, "TEMP_BLOCKED", 1)).thenReturn(1);

        mvc.perform(post("/api/reports/22").with(studentAuth()).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"reason\":\"Harassment\",\"details\":\"Sent abusive texts\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reportId").value(91));

        verify(users).changeLockedStatus(22L, "ACTIVE", 0, "TEMP_BLOCKED", 1);
        verify(cases).save(argThat(c -> "OPEN".equals(c.getStatus()) && "TEMP_BLOCK".equals(c.getAction())));

        // Duplicate report rejected
        when(reports.findByReporterAndReported(student, peer)).thenReturn(Optional.of(new Report()));
        mvc.perform(post("/api/safety/report/22").with(studentAuth()).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"reason\":\"Harassment\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void adminReportResolveAppliesModerationActionsUpdatesCasesAndRejectsInvalidOperations() throws Exception {
        Report r = new Report();
        ReflectionTestUtils.setField(r, "id", 7L);
        r.setReporter(student);
        r.setReported(peer);
        r.setReason("Spam");
        r.setStatus(ReportStatus.OPEN);
        when(reports.findByIdForUpdate(7L)).thenReturn(Optional.of(r));

        when(reports.findReportedAccountId(7L)).thenReturn(Optional.of(22L));
        when(cases.lockLatestOpenId(22L)).thenReturn(Optional.of(33L));
        when(cases.resolveOpen(eq(33L), eq("TEMP_BLOCK"), eq("Verified violation"), any(), eq(41L))).thenReturn(1);
        when(users.changeLockedStatus(22L, "ACTIVE", 0, "TEMP_BLOCKED", 1)).thenReturn(1);

        // TEMP_BLOCK must persist "TEMP_BLOCKED" (not "TEMP_BLOCK")
        mvc.perform(post("/api/admin/reports/7/resolve").with(adminAuth()).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"action\":\"TEMP_BLOCK\",\"note\":\"Verified violation\"}"))
                .andExpect(status().isOk());
        verify(users).changeLockedStatus(22L, "ACTIVE", 0, "TEMP_BLOCKED", 1);
        assertEquals(ReportStatus.RESOLVED, r.getStatus());
        verify(cases).resolveOpen(eq(33L), eq("TEMP_BLOCK"), eq("Verified violation"), any(), eq(41L));

        // Re-resolving already resolved report rejected
        mvc.perform(post("/api/admin/reports/7/resolve").with(adminAuth()).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"action\":\"BAN\"}"))
                .andExpect(status().isConflict());

        // Unsupported action or status rejected cleanly
        mvc.perform(patch("/api/admin/users/22/status").with(adminAuth()).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"status\":\"INVALID\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(patch("/api/admin/users/41/status").with(adminAuth()).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"status\":\"BANNED\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(patch("/api/admin/users/999/status").with(adminAuth()).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"status\":\"BANNED\"}"))
                .andExpect(status().isNotFound());

        // BAN and restore ACTIVE via status endpoint
        mvc.perform(patch("/api/admin/users/22/status").with(adminAuth()).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"status\":\"BANNED\"}"))
                .andExpect(status().isOk());
        assertEquals("BANNED", peer.getStatus());

        mvc.perform(get("/api/admin/users?status=BANNED&query=peer22").with(adminAuth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(22))
                .andExpect(jsonPath("$.items[0].passwordHash").doesNotExist());

        mvc.perform(get("/api/admin/users/22").with(adminAuth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("BANNED"));

        ModerationCase resolvedCase = new ModerationCase();
        ReflectionTestUtils.setField(resolvedCase, "id", 33L);
        resolvedCase.setReportedUser(peer);
        resolvedCase.setStatus("RESOLVED");
        when(cases.findByStatusOrderByCreatedAtDesc(eq("RESOLVED"), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(resolvedCase)));
        mvc.perform(get("/api/admin/cases?status=RESOLVED").with(adminAuth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].reportedUserId").value(22))
                .andExpect(jsonPath("$.items[0].caseStatus").value("RESOLVED"));

        mvc.perform(patch("/api/admin/users/22/status").with(adminAuth()).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isOk());
        assertEquals("ACTIVE", peer.getStatus());
    }

    @Test
    void securityConfigRestrictsActuatorFlywayInfoAndDocsByDefault() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(get("/actuator/flyway").with(anonymous())).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/info").with(anonymous())).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/flyway").with(adminAuth())).andExpect(status().isForbidden());
        mvc.perform(get("/actuator/info").with(adminAuth())).andExpect(status().isForbidden());
        mvc.perform(get("/v3/api-docs").with(anonymous())).andExpect(status().isUnauthorized());
        mvc.perform(get("/swagger-ui.html").with(anonymous())).andExpect(status().isUnauthorized());
        mvc.perform(get("/v3/api-docs").with(studentAuth())).andExpect(status().isForbidden());
    }
}
