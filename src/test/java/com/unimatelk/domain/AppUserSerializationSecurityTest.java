package com.unimatelk.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.json.JsonTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

@JsonTest
@ContextConfiguration(classes = AppUserSerializationSecurityTest.JsonConfiguration.class)
class AppUserSerializationSecurityTest {
    private static final String PASSWORD_HASH = "SYNTHETIC_PASSWORD_HASH_SENTINEL";
    private static final String RESET_TOKEN = "SYNTHETIC_RESET_TOKEN_SENTINEL";
    private static final Instant RESET_EXPIRES_AT = Instant.parse("2099-08-07T06:05:04Z");
    private static final Instant CREATED_AT = Instant.parse("2026-01-02T03:04:05Z");
    private static final Instant LAST_ACTIVE_AT = Instant.parse("2026-02-03T04:05:06Z");
    private static final String SUBMITTED_USER_JSON = """
            {
              "id": 42,
              "email": "synthetic@example.invalid",
              "name": "Synthetic student",
              "pictureUrl": "/synthetic-avatar.png",
              "role": "STUDENT",
              "status": "ACTIVE",
              "authProvider": "LOCAL",
              "createdAt": "2026-01-02T03:04:05Z",
              "lastActiveAt": "2026-02-03T04:05:06Z",
              "passwordHash": "SYNTHETIC_SUBMITTED_PASSWORD_HASH",
              "resetTokenDigest": "SYNTHETIC_SUBMITTED_RESET_TOKEN",
              "resetTokenExpiresAt": "2098-07-06T05:04:03Z"
            }
            """;

    @Autowired
    private JsonMapper mapper;

    // Keep Boot's JSON auto-configuration without loading the application, JPA or a datasource.
    // The application has no custom Jackson beans or spring.jackson property overrides.
    @Configuration(proxyBeanMethods = false)
    static class JsonConfiguration {}

    @Test
    void googleBindingDoesNotSerializeOrAcceptJsonInput() {
        AppUser user = populatedUser();
        user.setGoogleIssuer("https://synthetic-issuer.example.invalid");
        user.setGoogleSubject("SYNTHETIC_SUBJECT_SENTINEL");
        String json = mapper.writeValueAsString(user);
        assertFalse(json.contains("googleIssuer"));
        assertFalse(json.contains("googleSubject"));
        assertFalse(json.contains(user.getGoogleIssuer()));
        assertFalse(json.contains(user.getGoogleSubject()));
        AppUser fromJson = mapper.readValue("""
                {"googleIssuer":"https://other.example.invalid","googleSubject":"other-subject"}
                """, AppUser.class);
        assertNull(fromJson.getGoogleIssuer());
        assertNull(fromJson.getGoogleSubject());
    }

    @Test
    void directSerializationExcludesSecretNamesAndValues() {
        String json = mapper.writeValueAsString(populatedUser());

        assertSecretFree(json, mapper.readTree(json));
    }

    @Test
    void profileSerializationExcludesNestedSecretsAndPreservesProfileFields() {
        Profile profile = new Profile();
        profile.setUser(populatedUser());
        profile.setCampus("Synthetic campus");
        profile.setDegree("Synthetic degree");
        profile.setYearOfStudy(3);
        profile.setBio("Synthetic biography");

        String json = mapper.writeValueAsString(profile);
        JsonNode tree = mapper.readTree(json);

        assertAll(
                () -> assertSecretFree(json, tree.path("user")),
                () -> assertEquals("Synthetic campus", tree.path("campus").asString()),
                () -> assertEquals("Synthetic degree", tree.path("degree").asString()),
                () -> assertEquals(3, tree.path("yearOfStudy").asInt()),
                () -> assertEquals("Synthetic biography", tree.path("bio").asString())
        );
    }

    @Test
    void preferenceSerializationExcludesNestedSecretsAndPreservesPreferenceFields() {
        Preference preference = new Preference();
        preference.setUser(populatedUser());
        preference.setSleepSchedule(2);
        preference.setCleanliness(5);
        preference.setSmokingOk(false);
        preference.setDrinkingOk(true);

        String json = mapper.writeValueAsString(preference);
        JsonNode tree = mapper.readTree(json);

        assertAll(
                () -> assertSecretFree(json, tree.path("user")),
                () -> assertEquals(2, tree.path("sleepSchedule").asInt()),
                () -> assertEquals(5, tree.path("cleanliness").asInt()),
                () -> assertFalse(tree.path("smokingOk").asBoolean(true)),
                () -> assertTrue(tree.path("drinkingOk").asBoolean())
        );
    }

    @Test
    void directDeserializationIgnoresSubmittedSecretsAndBindsLegitimateFields() {
        AppUser user = mapper.readValue(SUBMITTED_USER_JSON, AppUser.class);

        assertAll(() -> assertSecretsUnset(user), () -> assertLegitimateFields(user));
    }

    @Test
    void profileDeserializationIgnoresNestedSecretsAndBindsLegitimateFields() {
        Profile profile = mapper.readValue("""
                {"campus":"Synthetic campus","degree":"Synthetic degree","yearOfStudy":3,"user":%s}
                """.formatted(SUBMITTED_USER_JSON), Profile.class);

        assertAll(
                () -> assertSecretsUnset(profile.getUser()),
                () -> assertLegitimateFields(profile.getUser()),
                () -> assertEquals("Synthetic campus", profile.getCampus()),
                () -> assertEquals("Synthetic degree", profile.getDegree()),
                () -> assertEquals(3, profile.getYearOfStudy())
        );
    }

    @Test
    void preferenceDeserializationIgnoresNestedSecretsAndBindsLegitimateFields() {
        Preference preference = mapper.readValue("""
                {"sleepSchedule":2,"cleanliness":5,"smokingOk":false,"drinkingOk":true,"user":%s}
                """.formatted(SUBMITTED_USER_JSON), Preference.class);

        assertAll(
                () -> assertSecretsUnset(preference.getUser()),
                () -> assertLegitimateFields(preference.getUser()),
                () -> assertEquals(2, preference.getSleepSchedule()),
                () -> assertEquals(5, preference.getCleanliness()),
                () -> assertEquals(false, preference.getSmokingOk()),
                () -> assertEquals(true, preference.getDrinkingOk())
        );
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void jsonUpdatesCannotOverwriteOrClearExistingInternalSecrets(boolean submitNulls) {
        AppUser existing = populatedUser();
        existing.setName("Original synthetic name");
        String json = submitNulls ? """
                {"name":"Synthetic student","passwordHash":null,"resetTokenDigest":null,"resetTokenExpiresAt":null}
                """ : SUBMITTED_USER_JSON;

        AppUser updated = mapper.readerForUpdating(existing).readValue(json);

        assertAll(
                () -> assertSame(existing, updated),
                () -> assertInternalSecrets(existing),
                () -> assertEquals("Synthetic student", existing.getName()),
                () -> assertLegitimateFields(existing)
        );
    }

    @Test
    void internalJavaGettersAndSettersRemainFunctional() {
        AppUser user = populatedUser();

        assertInternalSecrets(user);
        user.setPasswordHash(null);
        user.setResetTokenDigest(null);
        user.setResetTokenExpiresAt(null);
        assertSecretsUnset(user);
        user.setPasswordHash(PASSWORD_HASH);
        user.setResetTokenDigest(RESET_TOKEN);
        user.setResetTokenExpiresAt(RESET_EXPIRES_AT);
        assertInternalSecrets(user);
    }

    private void assertSecretFree(String json, JsonNode user) {
        assertAll(
                () -> assertTrue(user.isObject(), "The user object must remain available"),
                () -> assertFalse(user.has("passwordHash")),
                () -> assertFalse(user.has("resetTokenDigest")),
                () -> assertFalse(user.has("resetTokenExpiresAt")),
                () -> assertFalse(json.contains("passwordHash")),
                () -> assertFalse(json.contains("resetTokenDigest")),
                () -> assertFalse(json.contains("resetTokenExpiresAt")),
                () -> assertFalse(json.contains(PASSWORD_HASH)),
                () -> assertFalse(json.contains(RESET_TOKEN)),
                () -> assertFalse(json.contains(mapper.writeValueAsString(RESET_EXPIRES_AT))),
                () -> assertEquals(42L, user.path("id").asLong()),
                () -> assertEquals("synthetic@example.invalid", user.path("email").asString()),
                () -> assertEquals("Synthetic student", user.path("name").asString()),
                () -> assertEquals("/synthetic-avatar.png", user.path("pictureUrl").asString()),
                () -> assertEquals("STUDENT", user.path("role").asString()),
                () -> assertEquals("ACTIVE", user.path("status").asString()),
                () -> assertEquals("LOCAL", user.path("authProvider").asString()),
                () -> assertEquals(mapper.valueToTree(CREATED_AT), user.path("createdAt")),
                () -> assertEquals(mapper.valueToTree(LAST_ACTIVE_AT), user.path("lastActiveAt"))
        );
    }

    private static void assertLegitimateFields(AppUser user) {
        assertNotNull(user);
        assertAll(
                () -> assertEquals(42L, user.getId()),
                () -> assertEquals("synthetic@example.invalid", user.getEmail()),
                () -> assertEquals("Synthetic student", user.getName()),
                () -> assertEquals("/synthetic-avatar.png", user.getPictureUrl()),
                () -> assertEquals("STUDENT", user.getRole()),
                () -> assertEquals("ACTIVE", user.getStatus()),
                () -> assertEquals("LOCAL", user.getAuthProvider()),
                () -> assertEquals(CREATED_AT, user.getCreatedAt()),
                () -> assertEquals(LAST_ACTIVE_AT, user.getLastActiveAt())
        );
    }

    private static void assertSecretsUnset(AppUser user) {
        assertNotNull(user);
        assertAll(
                () -> assertNull(user.getPasswordHash()),
                () -> assertNull(user.getResetTokenDigest()),
                () -> assertNull(user.getResetTokenExpiresAt())
        );
    }

    private static void assertInternalSecrets(AppUser user) {
        assertAll(
                () -> assertEquals(PASSWORD_HASH, user.getPasswordHash()),
                () -> assertEquals(RESET_TOKEN, user.getResetTokenDigest()),
                () -> assertEquals(RESET_EXPIRES_AT, user.getResetTokenExpiresAt())
        );
    }

    private static AppUser populatedUser() {
        AppUser user = new AppUser();
        user.setId(42L);
        user.setEmail("synthetic@example.invalid");
        user.setName("Synthetic student");
        user.setPictureUrl("/synthetic-avatar.png");
        user.setRole("STUDENT");
        user.setStatus("ACTIVE");
        user.setAuthProvider("LOCAL");
        user.setCreatedAt(CREATED_AT);
        user.setLastActiveAt(LAST_ACTIVE_AT);
        user.setPasswordHash(PASSWORD_HASH);
        user.setResetTokenDigest(RESET_TOKEN);
        user.setResetTokenExpiresAt(RESET_EXPIRES_AT);
        return user;
    }
}
