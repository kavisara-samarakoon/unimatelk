package com.unimatelk.service;

import com.unimatelk.api.MatchDtos;
import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Preference;
import com.unimatelk.domain.Profile;
import com.unimatelk.repo.BlockRepository;
import com.unimatelk.repo.PreferenceRepository;
import com.unimatelk.repo.ProfileRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MatchingServiceTest {
    private ProfileRepository profileRepo;
    private PreferenceRepository prefRepo;
    private BlockRepository blockRepo;
    private MatchingService matching;

    private AppUser me;
    private Profile myProfile;

    @BeforeEach
    void setup() {
        profileRepo = mock(ProfileRepository.class);
        prefRepo = mock(PreferenceRepository.class);
        blockRepo = mock(BlockRepository.class);
        matching = new MatchingService(profileRepo, prefRepo, blockRepo);

        me = user(1L, "Me", "ACTIVE");
        myProfile = profile(me, "Colombo", "SE", 2, "MALE", "ANY", "Likes quiet study");
        when(profileRepo.findByUser(me)).thenReturn(Optional.of(myProfile));
    }

    @Test
    void identicalAndMaximallyDifferingPreferencesProduceValidScoresIn0To100() {
        AppUser identicalUser = user(2L, "Identical", "ACTIVE");
        AppUser oppositeUser = user(3L, "Opposite", "ACTIVE");
        Profile p2 = profile(identicalUser, "Colombo", "CS", 2, "MALE", "ANY", "Code");
        Profile p3 = profile(oppositeUser, "Colombo", "CS", 2, "MALE", "ANY", "Party");

        Preference myPref = pref(me, 1, 5, 1, 1, false, false, 5);
        Preference samePref = pref(identicalUser, 1, 5, 1, 1, false, false, 5);
        Preference diffPref = pref(oppositeUser, 5, 1, 5, 5, true, true, 1);

        when(prefRepo.findByUser(me)).thenReturn(Optional.of(myPref));
        when(prefRepo.findByUser(identicalUser)).thenReturn(Optional.of(samePref));
        when(prefRepo.findByUser(oppositeUser)).thenReturn(Optional.of(diffPref));
        when(profileRepo.findAll()).thenReturn(List.of(myProfile, p2, p3));

        MatchDtos.FeedResponse feed = matching.getFeed(me, null, null, null, null, null, 0, 10);
        assertEquals(2, feed.total());
        assertEquals(2L, feed.items().get(0).userId());
        assertEquals(100, feed.items().get(0).matchPercent());
        assertEquals(3L, feed.items().get(1).userId());
        assertEquals(0, feed.items().get(1).matchPercent());
        assertEquals(3, feed.items().get(0).whyMatched().size());
    }

    @Test
    void excludesSelfInactiveBlockedAndOrdersTiesDeterministically() {
        AppUser banned = user(2L, "Banned", "BANNED");
        AppUser tempBlocked = user(3L, "TempBlocked", "TEMP_BLOCKED");
        AppUser lowercaseStatus = user(4L, "Lower", "active");
        AppUser iBlocked = user(5L, "IBlocked", "ACTIVE");
        AppUser blockedMe = user(6L, "BlockedMe", "ACTIVE");
        AppUser okHigherId = user(30L, "Ok30", "ACTIVE");
        AppUser okLowerId = user(20L, "Ok20", "ACTIVE");

        when(blockRepo.findBlockedIdsByBlocker(me)).thenReturn(List.of(5L));
        when(blockRepo.findBlockerIdsWhoBlocked(me)).thenReturn(List.of(6L));

        Profile orphan = new Profile(); // null user guard
        when(profileRepo.findAll()).thenReturn(List.of(
                orphan,
                myProfile,
                profile(banned, "Colombo", "SE", 2, "MALE", "ANY", ""),
                profile(tempBlocked, "Colombo", "SE", 2, "MALE", "ANY", ""),
                profile(lowercaseStatus, "Colombo", "SE", 2, "MALE", "ANY", ""),
                profile(iBlocked, "Colombo", "SE", 2, "MALE", "ANY", ""),
                profile(blockedMe, "Colombo", "SE", 2, "MALE", "ANY", ""),
                profile(okHigherId, "Colombo", "SE", 2, "MALE", "ANY", ""),
                profile(okLowerId, "Colombo", "SE", 2, "MALE", "ANY", "")
        ));

        // Missing preferences -> both score identically and must sort deterministically by userId ASC
        MatchDtos.FeedResponse feed = matching.getFeed(me, null, null, null, null, null, 0, 10);
        assertEquals(2, feed.total());
        assertEquals(List.of(20L, 30L), feed.items().stream().map(MatchDtos.MatchCard::userId).toList());
        assertTrue(feed.items().get(0).matchPercent() >= 0 && feed.items().get(0).matchPercent() <= 100);
    }

    @Test
    void filtersByCampusDegreeYearGenderPrefAndKeywordAndHandlesEmptyAndOverflowPages() {
        AppUser femaleAny = user(10L, "Nethmi", "ACTIVE");
        AppUser femaleFemaleOnly = user(11L, "Kavindi", "ACTIVE");
        AppUser kandyStudent = user(12L, "Kasun", "ACTIVE");

        Profile p10 = profile(femaleAny, "Colombo", "Data Science", 3, "FEMALE", "ALL", "Reads books");
        Profile p11 = profile(femaleFemaleOnly, "Colombo", "Software Engineering", 2, "FEMALE", "FEMALE", "Quiet");
        Profile p12 = profile(kandyStudent, "Peradeniya", "Software Engineering", 2, "MALE", "ANY", "Music");

        when(profileRepo.findAll()).thenReturn(List.of(myProfile, p10, p11, p12));

        // femaleFemaleOnly rejects MALE me; default campus Colombo excludes Peradeniya
        var defaultFeed = matching.getFeed(me, null, null, null, null, null, 0, 10);
        assertEquals(List.of(10L), defaultFeed.items().stream().map(MatchDtos.MatchCard::userId).toList());

        // Missing caller profile still respects genderPref filter & candidate's genderPreference
        when(profileRepo.findByUser(me)).thenReturn(Optional.empty());
        var noMyProfileFeed = matching.getFeed(me, "Colombo", null, null, "FEMALE", null, 0, 10);
        assertEquals(List.of(10L), noMyProfileFeed.items().stream().map(MatchDtos.MatchCard::userId).toList());

        // Restore myProfile; explicit campus, degree, year, keyword (matches user name)
        when(profileRepo.findByUser(me)).thenReturn(Optional.of(myProfile));
        var kandyFeed = matching.getFeed(me, "Peradeniya", "software", 2, "male", "kasun", -5, 100);
        assertEquals(0, kandyFeed.page());
        assertEquals(10, kandyFeed.size());
        assertEquals(List.of(12L), kandyFeed.items().stream().map(MatchDtos.MatchCard::userId).toList());

        // Huge page number does not overflow
        var overflow = matching.getFeed(me, null, null, null, null, null, Integer.MAX_VALUE, 10);
        assertTrue(overflow.items().isEmpty());
        assertEquals(1, overflow.total());
    }

    @Test
    void explainRejectsSelfInactiveAndBlockedUsers() {
        assertThrows(IllegalArgumentException.class, () -> matching.explain(me, myProfile));

        AppUser blocked = user(20L, "Blocked", "ACTIVE");
        Profile blockedProfile = profile(blocked, "Colombo", "SE", 2, "MALE", "ANY", "");
        when(blockRepo.existsEitherDirection(me, blocked)).thenReturn(true);
        assertThrows(IllegalArgumentException.class, () -> matching.explain(me, blockedProfile));

        AppUser inactive = user(21L, "Banned", "BANNED");
        Profile inactiveProfile = profile(inactive, "Colombo", "SE", 2, "MALE", "ANY", "");
        assertThrows(IllegalArgumentException.class, () -> matching.explain(me, inactiveProfile));

        AppUser active = user(22L, "Valid", "ACTIVE");
        Profile activeProfile = profile(active, "Colombo", "SE", 2, "MALE", "ANY", "");
        MatchDtos.ExplainResponse explain = matching.explain(me, activeProfile);
        assertEquals(22L, explain.userId());
        assertTrue(explain.matchPercent() >= 0 && explain.matchPercent() <= 100);
    }

    private static AppUser user(long id, String name, String status) {
        AppUser u = new AppUser();
        u.setId(id);
        u.setName(name);
        u.setEmail("user" + id + "@example.invalid");
        u.setStatus(status);
        u.setRole("STUDENT");
        return u;
    }

    private static Profile profile(AppUser u, String campus, String degree, int year,
                                   String gender, String genderPref, String bio) {
        Profile p = new Profile();
        p.setUser(u);
        p.setCampus(campus);
        p.setDegree(degree);
        p.setYearOfStudy(year);
        p.setGender(gender);
        p.setGenderPreference(genderPref);
        p.setBio(bio);
        return p;
    }

    private static Preference pref(AppUser u, int sleep, int clean, int noise, int guests,
                                   boolean smoke, boolean drink, int intro) {
        Preference p = new Preference();
        p.setUser(u);
        p.setSleepSchedule(sleep);
        p.setCleanliness(clean);
        p.setNoiseTolerance(noise);
        p.setGuests(guests);
        p.setSmokingOk(smoke);
        p.setDrinkingOk(drink);
        p.setIntrovert(intro);
        return p;
    }
}
