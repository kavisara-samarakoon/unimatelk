package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.support.TestAccountSessions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class AdminApprovalConfigTest {
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = " ")
    void absentConfigurationApprovesNobody(String ids) {
        var admin = new AppUser();
        admin.setId(41L);
        admin.setEmail("synthetic-admin@example.invalid");
        admin.setRole("ADMIN");
        admin.setStatus("ACTIVE");
        admin.setAuthProvider("LOCAL");
        var authorization = new AdminAuthorization(mock(CurrentUserService.class), ids);
        assertFalse(authorization.isApprovedAdmin(TestAccountSessions.local(41L, admin.getEmail()), admin));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "41,invalid", "41,", "9223372036854775808"})
    void invalidConfigurationFailsClosed(String ids) {
        assertThrows(IllegalArgumentException.class, () -> new AdminAuthorization(mock(CurrentUserService.class), ids));
    }
}
