package com.unimatelk.api;

import com.unimatelk.support.StaffMfaTestFixtures;
import com.unimatelk.audit.PrivilegedAudit;

import com.unimatelk.config.SecurityConfig;
import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Preference;
import com.unimatelk.domain.Profile;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.repo.BlockRepository;
import com.unimatelk.repo.PreferenceRepository;
import com.unimatelk.repo.ProfileRepository;
import com.unimatelk.service.*;
import com.unimatelk.support.TestAccountSessions;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Query;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@SpringJUnitWebConfig(PreferenceAndProfileValidationTest.Fixture.class)
@TestPropertySource(properties = "app.approved-admin-account-ids=41")
class PreferenceAndProfileValidationTest {
    private static final String EMAIL = "student11@example.invalid";

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, GlobalExceptionHandler.class, CurrentUserService.class,
            AdminAuthorization.class, PreferenceService.class, ProfileService.class, ProfileVisibility.class,
            PreferenceController.class, ProfileController.class, PublicProfileController.class,
            StaffMfaTestFixtures.VerifiedFactors.class, StaffMfaTestFixtures.DisposableApprovals.class})
    static class Fixture {
        @Bean
        MyPreferencesController myPreferencesController(CurrentUserService current) {
            return new MyPreferencesController(current);
        }

        @Bean
        MyProfileController myProfileController(CurrentUserService current, ProfilePhotoService photos) {
            return new MyProfileController(current, photos);
        }

        @Bean
        UsersController usersController(CurrentUserService current, AdminAuthorization authorization, PrivilegedAudit audit) {
            return new UsersController(current, authorization, audit);
        }
    }

    @Autowired WebApplicationContext context;
    @MockitoBean PrivilegedAudit audit;
    @MockitoBean AppUserRepository users;
    @MockitoBean PreferenceRepository prefs;
    @MockitoBean ProfileRepository profiles;
    @MockitoBean MatchRequestService matchRequests;
    @MockitoBean ProfilePhotoService photos;
    @MockitoBean BlockRepository blocks;
    @MockitoBean EntityManager entityManager;
    @MockitoBean EntityManagerFactory entityManagerFactory;

    private MockMvc mvc;
    private AppUser student;
    private Query nativeQuery;

    @BeforeEach
    void setup() {
        mvc = webAppContextSetup(context).apply(springSecurity()).build();
        student = user(11L, EMAIL, "STUDENT", "ACTIVE");
        when(users.findById(11L)).thenReturn(Optional.of(student));
        when(entityManagerFactory.createEntityManager()).thenReturn(entityManager);
        when(entityManagerFactory.createEntityManager(anyMap())).thenReturn(entityManager);

        nativeQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString())).thenReturn(nativeQuery);
        when(nativeQuery.setParameter(anyInt(), any())).thenReturn(nativeQuery);
        when(nativeQuery.executeUpdate()).thenReturn(1);
    }

    private RequestPostProcessor studentAuth() {
        return authentication(TestAccountSessions.local(11L, EMAIL));
    }

    private static AppUser user(long id, String email, String role, String status) {
        AppUser u = new AppUser();
        u.setId(id);
        u.setEmail(email);
        u.setName("Synthetic User " + id);
        u.setRole(role);
        u.setStatus(status);
        u.setAuthProvider("LOCAL");
        StaffMfaTestFixtures.verifiedMailbox(u);
        u.setCreatedAt(Instant.EPOCH);
        u.setLastActiveAt(Instant.EPOCH);
        return u;
    }

    // -------- Preference validation --------

    @ParameterizedTest
    @ValueSource(strings = {"sleepSchedule", "cleanliness", "noiseTolerance", "guests", "introvert"})
    void myPrefsRejectsOutOfRangeValuesBeforeAnyDatabaseWrite(String field) throws Exception {
        for (int bad : new int[]{0, -1, 6, 128, 999}) {
            String myPrefsBody = "sleepSchedule".equals(field)
                    ? "{\"sleepSchedule\":%d,\"cleanliness\":3}".formatted(bad)
                    : "{\"sleepSchedule\":3,\"%s\":%d}".formatted(field, bad);
            mvc.perform(put("/api/my/prefs").with(studentAuth()).with(csrf())
                            .contentType(APPLICATION_JSON).content(myPrefsBody))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("Validation failed"))
                    .andExpect(jsonPath("$.errors." + field).exists());

            String prefMeBody = """
                    {"sleepSchedule":%d,"cleanliness":%d,"noiseTolerance":%d,"guests":%d,"smokingOk":false,"drinkingOk":false,"introvert":%d}
                    """.formatted(
                    "sleepSchedule".equals(field) ? bad : 3,
                    "cleanliness".equals(field) ? bad : 3,
                    "noiseTolerance".equals(field) ? bad : 3,
                    "guests".equals(field) ? bad : 3,
                    "introvert".equals(field) ? bad : 3);
            mvc.perform(put("/api/preferences/me").with(studentAuth()).with(csrf())
                            .contentType(APPLICATION_JSON).content(prefMeBody))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors." + field).exists());
        }
        verifyNoInteractions(entityManager, prefs);
    }

    @Test
    void myPrefsAcceptsBoundaryValuesAndPreservesNullableSemantics() throws Exception {
        when(nativeQuery.getResultList()).thenReturn(List.<Object[]>of(new Object[]{1, 5, null, null, true, null, null}));

        mvc.perform(put("/api/my/prefs").with(studentAuth()).with(csrf())
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"sleepSchedule":1,"cleanliness":5,"smokingOk":true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sleepSchedule").value(1))
                .andExpect(jsonPath("$.cleanliness").value(5))
                .andExpect(jsonPath("$.smokingOk").value(true));

        verify(entityManager).createNativeQuery(contains("SET sleep_schedule=?"));
        verify(entityManager).createNativeQuery(contains("SET cleanliness=?"));
        verify(entityManager).createNativeQuery(contains("SET smoking_ok=?"));
        verify(entityManager, never()).createNativeQuery(contains("SET noise_tolerance=?"));
    }

    @Test
    void preferencesEndpointsRejectAnonymousInactiveAndStaleSessionsAndIgnoreBodyUserId() throws Exception {
        mvc.perform(put("/api/my/prefs").with(csrf()).with(anonymous())
                        .contentType(APPLICATION_JSON).content("{\"sleepSchedule\":3}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(put("/api/my/prefs").with(studentAuth())
                        .contentType(APPLICATION_JSON).content("{\"sleepSchedule\":3}"))
                .andExpect(status().isForbidden());

        student.replacePassword("new-hash", Instant.EPOCH);
        mvc.perform(put("/api/my/prefs").with(studentAuth()).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"sleepSchedule\":3}"))
                .andExpect(status().isUnauthorized());

        student = user(11L, EMAIL, "STUDENT", "BANNED");
        when(users.findById(11L)).thenReturn(Optional.of(student));
        mvc.perform(put("/api/my/prefs").with(studentAuth()).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"sleepSchedule\":3}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(entityManager, prefs);

        // Even if payload contains another user's id, queries bind the authenticated user's id (11L)
        student.setStatus("ACTIVE");
        when(nativeQuery.getResultList()).thenReturn(List.<Object[]>of(new Object[]{3, null, null, null, null, null, null}));
        mvc.perform(put("/api/my/prefs").with(studentAuth()).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"userId\":99,\"sleepSchedule\":3}"))
                .andExpect(status().isOk());
        verify(nativeQuery, atLeastOnce()).setParameter(2, 11L);
        verify(nativeQuery, never()).setParameter(anyInt(), eq(99L));
    }

    // -------- Profile validation & persistence --------

    @Test
    void profileUpdatesRejectInvalidYearOverlongStringsAndUnsafeUrlsBeforeWriting() throws Exception {
        String overlongCampus = "C".repeat(121);
        for (String endpoint : new String[]{"/api/my/profile", "/api/profile/me"}) {
            mvc.perform(put(endpoint).with(studentAuth()).with(csrf())
                            .contentType(APPLICATION_JSON).content("{\"yearOfStudy\":0}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.yearOfStudy").exists());

            mvc.perform(put(endpoint).with(studentAuth()).with(csrf())
                            .contentType(APPLICATION_JSON).content("{\"yearOfStudy\":11}"))
                    .andExpect(status().isBadRequest());

            mvc.perform(put(endpoint).with(studentAuth()).with(csrf())
                            .contentType(APPLICATION_JSON).content("{\"campus\":\"" + overlongCampus + "\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.campus").exists());

            mvc.perform(put(endpoint).with(studentAuth()).with(csrf())
                            .contentType(APPLICATION_JSON).content("{\"facebookUrl\":\"javascript:alert(1)\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.facebookUrl").exists());

            mvc.perform(put(endpoint).with(studentAuth()).with(csrf())
                            .contentType(APPLICATION_JSON).content("{\"instagramUrl\":\"data:text/html,hi\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.instagramUrl").exists());
        }
        verifyNoInteractions(entityManager, profiles);
    }

    @Test
    void bothProfileEndpointsRejectInvalidPlatformDestinationsBeforeWriting() throws Exception {
        var hosts = java.util.Map.of("facebookUrl", "facebook.com", "instagramUrl", "instagram.com");
        for (String endpoint : List.of("/api/my/profile", "/api/profile/me")) {
            for (var platform : hosts.entrySet()) {
                String host = platform.getValue();
                for (String url : List.of(
                        "https://example.invalid/profile",
                        "https://" + host + ".example.invalid/profile",
                        "https://not" + host + "/profile",
                        "https://mobile." + host + "/profile",
                        "https://" + host + "./profile",
                        "https://user@" + host + "/profile",
                        "https://" + host + ":443/profile",
                        "https://" + host + ":/profile",
                        "http://" + host + "/profile",
                        "data:text/plain,fixture",
                        "https:/" + host + "/profile",
                        "https://" + host + "/bad%path",
                        "https://" + host + "/pro\\u0009file",
                        "https://" + host + "/" + "a".repeat(300))) {
                    mvc.perform(put(endpoint).with(studentAuth()).with(csrf()).contentType(APPLICATION_JSON)
                                    .content("{\"" + platform.getKey() + "\":\"" + url + "\"}"))
                            .andExpect(status().isBadRequest())
                            .andExpect(jsonPath("$.errors." + platform.getKey()).exists());
                }
            }
        }
        verifyNoInteractions(entityManager, profiles);
    }

    @Test
    void myProfileUpdatePersistsGenderMoveInAndSocialFields() throws Exception {
        when(nativeQuery.getResultList())
                .thenReturn(List.<Object[]>of(new Object[]{"Updated Name", null}))
                .thenReturn(List.<Object[]>of(new Object[]{
                        "Colombo", "Computing", "SE", 2, "MALE", "ANY", "2026-06",
                        "Quiet", null, null, true, "0771234567", "https://facebook.com/u", "https://instagram.com/u"
                }));

        mvc.perform(put("/api/my/profile").with(studentAuth()).with(csrf())
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {
                                  "name":"Updated Name",
                                  "campus":"Colombo",
                                  "faculty":"Computing",
                                  "degree":"SE",
                                  "yearOfStudy":2,
                                  "gender":"MALE",
                                  "genderPreference":"ANY",
                                  "moveInMonth":"2026-06",
                                  "bio":"Quiet",
                                  "phone":"0771234567",
                                  "facebookUrl":"https://facebook.com/u",
                                  "instagramUrl":"https://instagram.com/u",
                                  "contactVisible":true
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gender").value("MALE"))
                .andExpect(jsonPath("$.genderPreference").value("ANY"))
                .andExpect(jsonPath("$.moveInMonth").value("2026-06"))
                .andExpect(jsonPath("$.facebookUrl").value("https://facebook.com/u"))
                .andExpect(jsonPath("$.instagramUrl").value("https://instagram.com/u"))
                .andExpect(jsonPath("$.contactVisible").value(true));

        verify(entityManager).createNativeQuery(contains("SET gender = ?"));
        verify(entityManager).createNativeQuery(contains("SET gender_preference = ?"));
        verify(entityManager).createNativeQuery(contains("SET move_in_month = ?"));
        verify(entityManager).createNativeQuery(contains("SET facebook_url = ?"));
        verify(entityManager).createNativeQuery(contains("SET instagram_url = ?"));
        verify(entityManager).createNativeQuery(contains("SET contact_visible = ?"));
    }

    @Test
    void profileAndPreferenceServicesSerializeOnUserRowAndResolveViaLockingReadWithoutDuplicateInsert() {
        Profile existingProfile = new Profile();
        existingProfile.setUser(student);
        when(users.lockById(11L)).thenReturn(Optional.of(student));
        when(profiles.findByUser(student)).thenReturn(Optional.empty());
        when(profiles.lockByUser(student)).thenReturn(Optional.of(existingProfile));

        ProfileService profileService = new ProfileService(profiles, users);
        assertSame(existingProfile, profileService.getOrCreate(student));
        verify(profiles, never()).save(any());

        Preference existingPref = new Preference();
        existingPref.setUser(student);
        when(prefs.findByUser(student)).thenReturn(Optional.empty());
        when(prefs.lockByUser(student)).thenReturn(Optional.of(existingPref));

        PreferenceService prefService = new PreferenceService(prefs, users);
        assertSame(existingPref, prefService.getOrCreate(student));
        verify(prefs, never()).save(any());

        verify(users, times(2)).lockById(11L);
    }

    // -------- Authorization and privacy --------

    @Test
    void publicProfileProtectsContactDetailsAndHidesBlockedOrInactiveAccounts() throws Exception {
        AppUser other = user(22L, "other22@example.invalid", "STUDENT", "ACTIVE");
        Profile p = new Profile();
        p.setUser(other);
        p.setCampus("Colombo");
        p.setPhone("0779999999");
        p.setFacebookUrl("https://facebook.com/other");
        p.setInstagramUrl("https://instagram.com/other");
        p.setContactVisible(true);
        when(profiles.findByUserId(22L)).thenReturn(Optional.of(p));
        when(profiles.findByUserId(11L)).thenAnswer(inv -> {
            Profile self = new Profile();
            self.setUser(student);
            self.setPhone("0770001111");
            self.setContactVisible(false);
            return Optional.of(self);
        });

        // Owner always sees own contact details regardless of contactVisible opt-out
        mvc.perform(get("/api/profiles/11").with(studentAuth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contactVisible").value(true))
                .andExpect(jsonPath("$.phone").value("0770001111"));

        // Unmatched active user: even when target enabled contactVisible, sees profile WITHOUT contact info
        mvc.perform(get("/api/profiles/22").with(studentAuth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contactVisible").value(false))
                .andExpect(jsonPath("$.phone").doesNotExist())
                .andExpect(jsonPath("$.facebookUrl").doesNotExist())
                .andExpect(jsonPath("$.instagramUrl").doesNotExist());

        // Matched active user with contactVisible=false: contact info MUST remain suppressed
        p.setContactVisible(false);
        when(matchRequests.isMatched(student, other)).thenReturn(true);
        mvc.perform(get("/api/profiles/22").with(studentAuth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contactVisible").value(false))
                .andExpect(jsonPath("$.phone").doesNotExist())
                .andExpect(jsonPath("$.facebookUrl").doesNotExist())
                .andExpect(jsonPath("$.instagramUrl").doesNotExist());

        // Matched active user with contactVisible=true: sees contact info
        p.setContactVisible(true);
        mvc.perform(get("/api/profiles/22").with(studentAuth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contactVisible").value(true))
                .andExpect(jsonPath("$.phone").value("0779999999"))
                .andExpect(jsonPath("$.facebookUrl").value("https://facebook.com/other"))
                .andExpect(jsonPath("$.instagramUrl").value("https://instagram.com/other"));

        // Matched active user after owner toggles contactVisible back to false: hidden again immediately
        p.setContactVisible(false);
        mvc.perform(get("/api/profiles/22").with(studentAuth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contactVisible").value(false))
                .andExpect(jsonPath("$.phone").doesNotExist())
                .andExpect(jsonPath("$.facebookUrl").doesNotExist())
                .andExpect(jsonPath("$.instagramUrl").doesNotExist());

        // Blocked user (even if previously matched): hidden from student
        when(blocks.existsEitherDirection(student, other)).thenReturn(true);
        mvc.perform(get("/api/profiles/22").with(studentAuth()))
                .andExpect(status().isBadRequest());

        // Inactive user: hidden from student
        when(blocks.existsEitherDirection(student, other)).thenReturn(false);
        other.setStatus("BANNED");
        mvc.perform(get("/api/profiles/22").with(studentAuth()))
                .andExpect(status().isBadRequest());

        // Approved admin (41L) can inspect blocked/inactive profile
        AppUser admin = user(41L, "admin41@example.invalid", "ADMIN", "ACTIVE");
        when(users.findById(41L)).thenReturn(Optional.of(admin));
        mvc.perform(get("/api/profiles/22").with(authentication(TestAccountSessions.local(41L, "admin41@example.invalid"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contactVisible").value(true))
                .andExpect(jsonPath("$.phone").value("0779999999"));
    }

    @Test
    void usersEndpointHidesInactiveAndBlockedUsersFromStudents() throws Exception {
        when(nativeQuery.getResultList()).thenReturn(List.<Object[]>of(new Object[]{22L, "Other", null, "BANNED"}));
        mvc.perform(get("/api/users/22").with(studentAuth())).andExpect(status().isNotFound());

        when(nativeQuery.getResultList()).thenReturn(List.<Object[]>of(new Object[]{22L, "Other", null, "ACTIVE"}));
        when(nativeQuery.getSingleResult()).thenReturn(1L);
        mvc.perform(get("/api/users/22").with(studentAuth())).andExpect(status().isNotFound());

        when(nativeQuery.getResultList())
                .thenReturn(List.<Object[]>of(new Object[]{22L, "Other", null, "ACTIVE"}))
                .thenReturn(List.<Object[]>of(new Object[]{"Colombo", "Computing", "SE", 2, "Hi"}));
        when(nativeQuery.getSingleResult()).thenReturn(0L);
        mvc.perform(get("/api/users/22").with(studentAuth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(22))
                .andExpect(jsonPath("$.email").doesNotExist())
                .andExpect(jsonPath("$.phone").doesNotExist());
    }
}
