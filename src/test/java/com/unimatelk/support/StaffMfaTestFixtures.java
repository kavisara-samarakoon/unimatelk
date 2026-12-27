package com.unimatelk.support;

import com.unimatelk.domain.AppUser;
import com.unimatelk.identity.StaffApprovals;
import com.unimatelk.staff.StaffCredentialStore;
import com.unimatelk.staff.StaffSession;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Preverified staff context for regressions whose focus is downstream of the WebAuthn ceremony. */
public final class StaffMfaTestFixtures {
    private StaffMfaTestFixtures() {}

    public static void verifiedMailbox(AppUser user) {
        ReflectionTestUtils.setField(user, "signInEmail", user.getEmail());
        user.verifyMailbox(user.getEmail(), Instant.EPOCH);
    }

    @TestConfiguration(proxyBeanMethods = false)
    public static class VerifiedFactors {
        @Bean @Primary
        StaffSession verifiedStaffSession() {
            StaffSession sessions = mock(StaffSession.class);
            when(sessions.authorized(anyLong(), anyLong(), anyBoolean(), anyList())).thenReturn(true);
            when(sessions.authorizedSensitive(anyLong(), anyLong(), anyList())).thenReturn(true);
            when(sessions.inspectAuthority(anyLong(), anyLong(), anyList())).thenReturn(true);
            return sessions;
        }

        @Bean @Primary
        StaffCredentialStore verifiedStaffCredentials() {
            StaffCredentialStore credentials = mock(StaffCredentialStore.class);
            when(credentials.verifiedCredentialIds(anyLong())).thenReturn(List.of(new byte[]{1}, new byte[]{2}));
            return credentials;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    public static class DisposableApprovals {
        @Bean @Primary
        StaffApprovals approvedFixtureStaff(@Value("${app.approved-admin-account-ids:}") String configured) {
            StaffApprovals approvals = mock(StaffApprovals.class);
            Arrays.stream(configured.split(",")).map(String::trim).filter(id -> !id.isEmpty())
                    .mapToLong(Long::parseLong).forEach(id -> when(approvals.contains(id)).thenReturn(true));
            return approvals;
        }
    }
}
