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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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

        MatchDtos.FeedResponse feed = matching.getFeed(me, null, null, null, null, 0, 10);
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

        // Unscored candidates are ordered by user ID.
        MatchDtos.FeedResponse feed = matching.getFeed(me, null, null, null, null, 0, 10);
        assertEquals(2, feed.total());
        assertEquals(List.of(20L, 30L), feed.items().stream().map(MatchDtos.MatchCard::userId).toList());
        assertNull(feed.items().get(0).matchPercent());
        assertEquals(0, feed.items().get(0).comparablePreferenceCount());
        assertTrue(feed.items().get(0).whyMatched().isEmpty());
    }

    @Test
    void usesDeclaredGenderBeforeRankingCountingAndPagingAndIgnoresSavedPreferences() {
        Profile female = profile(user(10L, "Nethmi", "ACTIVE"), "Colombo", "Data Science", 3, "FEMALE", "ANY", "");
        Profile male = profile(user(11L, "Kasun", "ACTIVE"), "Colombo", "Software Engineering", 2, " male ", "FEMALE", "");
        Profile anotherMale = profile(user(12L, "Peer", "ACTIVE"), "Colombo", "Software Engineering", 2, "MALE", "ALL", "");
        Profile other = profile(user(13L, "Other", "ACTIVE"), "Colombo", "Software Engineering", 2, "OTHER", "ANY", "");
        Profile missing = profile(user(14L, "Missing", "ACTIVE"), "Colombo", "Software Engineering", 2, null, "ANY", "");
        myProfile.setGenderPreference("FEMALE");
        when(profileRepo.findAll()).thenReturn(List.of(female, anotherMale, missing, male, myProfile, other));

        var first = matching.getFeed(me, null, null, null, null, 0, 1);
        var second = matching.getFeed(me, null, null, null, null, 1, 1);
        var overflow = matching.getFeed(me, null, null, null, null, Integer.MAX_VALUE, 1);
        assertEquals(2, first.total());
        assertEquals(2, second.total());
        assertEquals(2, overflow.total());
        assertEquals(11L, first.items().getFirst().userId());
        assertEquals(12L, second.items().getFirst().userId());
        assertTrue(overflow.items().isEmpty());
        verify(prefRepo, never()).findByUser(female.getUser());
        verify(prefRepo, never()).findByUser(other.getUser());
        verify(prefRepo, never()).findByUser(missing.getUser());

        myProfile.setGender("FEMALE");
        myProfile.setGenderPreference("MALE");
        assertEquals(List.of(10L), matching.getFeed(me, null, null, null, null, 0, 10)
                .items().stream().map(MatchDtos.MatchCard::userId).toList());

        for (String unsupported : java.util.Arrays.asList(null, "", "OTHER", "Unknown")) {
            myProfile.setGender(unsupported);
            assertEquals(0, matching.getFeed(me, null, null, null, null, 0, 10).total());
        }
        when(profileRepo.findByUser(me)).thenReturn(Optional.empty());
        assertEquals(0, matching.getFeed(me, "Colombo", null, null, null, 0, 10).total());
    }

    @Test
    void keepsOtherSearchFiltersAndNormalizesPagingBounds() {
        Profile kandyPeer = profile(user(12L, "Kasun", "ACTIVE"), "Peradeniya", "Software Engineering", 2, "MALE", "ANY", "Music");
        Profile wrongYear = profile(user(13L, "Kasun", "ACTIVE"), "Peradeniya", "Software Engineering", 3, "MALE", "ANY", "Music");
        Profile wrongDegree = profile(user(14L, "Kasun", "ACTIVE"), "Peradeniya", "Chemistry", 2, "MALE", "ANY", "Music");
        Profile wrongKeyword = profile(user(15L, "Peer", "ACTIVE"), "Peradeniya", "Software Engineering", 2, "MALE", "ANY", "Music");
        when(profileRepo.findAll()).thenReturn(List.of(myProfile, kandyPeer, wrongYear, wrongDegree, wrongKeyword));

        assertEquals(0, matching.getFeed(me, null, null, null, null, 0, 10).total());
        var feed = matching.getFeed(me, "Peradeniya", "software", 2, "kasun", -5, 100);
        assertEquals(0, feed.page());
        assertEquals(10, feed.size());
        assertEquals(List.of(12L), feed.items().stream().map(MatchDtos.MatchCard::userId).toList());
    }

    @Test
    void explainRejectsSelfInactiveAndBlockedUsers() {
        assertThrows(IllegalArgumentException.class, () -> matching.explain(me, me.getId()));

        AppUser blocked = user(20L, "Blocked", "ACTIVE");
        Profile blockedProfile = profile(blocked, "Colombo", "SE", 2, "MALE", "ANY", "");
        when(profileRepo.findByUserId(blocked.getId())).thenReturn(Optional.of(blockedProfile));
        when(blockRepo.existsEitherDirection(me, blocked)).thenReturn(true);
        assertThrows(IllegalArgumentException.class, () -> matching.explain(me, blocked.getId()));

        AppUser inactive = user(21L, "Banned", "BANNED");
        Profile inactiveProfile = profile(inactive, "Colombo", "SE", 2, "MALE", "ANY", "");
        when(profileRepo.findByUserId(inactive.getId())).thenReturn(Optional.of(inactiveProfile));
        assertThrows(IllegalArgumentException.class, () -> matching.explain(me, inactive.getId()));

        AppUser active = user(22L, "Valid", "ACTIVE");
        Profile activeProfile = profile(active, "Colombo", "SE", 2, "MALE", "ANY", "");
        when(profileRepo.findByUserId(active.getId())).thenReturn(Optional.of(activeProfile));
        MatchDtos.ExplainResponse explain = matching.explain(me, active.getId());
        assertEquals(22L, explain.userId());
        assertNull(explain.matchPercent());
        assertEquals(0, explain.comparablePreferenceCount());
        activeProfile.setGender("FEMALE");
        assertThrows(IllegalArgumentException.class, () -> matching.explain(me, active.getId()));
        activeProfile.setGender("OTHER");
        assertThrows(IllegalArgumentException.class, () -> matching.explain(me, active.getId()));
        activeProfile.setGender("MALE");
        myProfile.setGender(null);
        assertThrows(IllegalArgumentException.class, () -> matching.explain(me, active.getId()));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6, 7})
    void publishesCoverageForEveryCountAndScoresFromThreeSharedAnswers(int count) {
        var peer = user(30L, "Peer", "ACTIVE");
        Preference mine = pref(me, 3, 3, 3, 3, false, false, 3);
        Preference theirs = pref(peer, count >= 1 ? 3 : null, count >= 2 ? 3 : null,
                count >= 3 ? 3 : null, count >= 4 ? 3 : null,
                count >= 5 ? false : null, count >= 6 ? false : null, count >= 7 ? 3 : null);

        var result = explainWith(peer, mine, theirs);
        assertEquals(count, result.comparablePreferenceCount());
        assertEquals(7, result.totalPreferenceCount());
        assertEquals(count >= 3 ? 100 : null, result.matchPercent());
        assertEquals(Math.min(count, 3), result.whyMatched().size());
        if (count > 0) assertEquals("✅ Similar sleep schedule", result.whyMatched().getFirst());
    }

    @Test
    void ignoresBothMissingOneSidedAndInvalidScalesButKeepsObservedBooleans() {
        var peer = user(30L, "Peer", "ACTIVE");
        var allUnset = explainWith(peer, new Preference(), new Preference());
        assertNull(allUnset.matchPercent());
        assertEquals(0, allUnset.comparablePreferenceCount());
        assertTrue(allUnset.whyMatched().isEmpty());

        Preference mine = pref(me, 3, 1, 5, null, false, false, null);
        Preference theirs = pref(peer, null, 0, 6, null, false, true, null);
        var two = explainWith(peer, mine, theirs);
        assertNull(two.matchPercent());
        assertEquals(2, two.comparablePreferenceCount());
        assertEquals(List.of("✅ Same smoking preference", "⚠️ Different drinking preference"), two.whyMatched());

        theirs.setSmokingOk(null);
        theirs.setDrinkingOk(null);
        var none = explainWith(peer, mine, theirs);
        assertNull(none.matchPercent());
        assertEquals(0, none.comparablePreferenceCount());
        assertTrue(none.whyMatched().isEmpty());
    }

    @Test
    void normalizesPartialWeightsAndRetainsHistoricalCompleteDataRounding() {
        var peer = user(30L, "Peer", "ACTIVE");
        var mine = pref(me, 1, 5, 2, 3, false, true, 5);
        var partial = explainWith(peer, mine, pref(peer, 1, 4, 5, null, null, null, null));
        assertEquals(71, partial.matchPercent()); // round(100 * (20 + 15 + 4) / 55)
        assertEquals(3, partial.comparablePreferenceCount());

        var complete = explainWith(peer, mine, pref(peer, 2, 3, 5, 3, false, false, 2));
        assertEquals(57, complete.matchPercent()); // 15 + 10 + 4 + 15 + 10 + 0 + 3
        assertEquals(7, complete.comparablePreferenceCount());
        assertEquals(List.of("✅ Similar sleep schedule", "✅ Similar guest frequency", "👍 Compatible cleanliness"),
                complete.whyMatched());

        var socialEnergy = explainWith(peer, mine, pref(peer, null, null, null, null, null, null, 5));
        assertNull(socialEnergy.matchPercent());
        assertEquals(List.of("✅ Similar social energy"), socialEnergy.whyMatched());
    }

    @Test
    void ranksByScoreThenScoredCoverageThenIdWithStableUnscoredPagination() {
        AppUser unset = user(2L, "No answers", "ACTIVE");
        AppUser limited = user(3L, "One answer", "ACTIVE");
        AppUser three = user(4L, "Three", "ACTIVE");
        AppUser fullHigherId = user(6L, "Full six", "ACTIVE");
        AppUser fullLowerId = user(5L, "Full five", "ACTIVE");
        AppUser zero = user(7L, "Zero", "ACTIVE");
        var candidates = List.of(zero, fullHigherId, unset, three, limited, fullLowerId);
        when(profileRepo.findAll()).thenReturn(candidates.stream()
                .map(u -> profile(u, "Colombo", "CS", 2, "MALE", "ANY", "")).toList());
        when(prefRepo.findByUser(me)).thenReturn(Optional.of(pref(me, 1, 1, 1, 1, false, false, 1)));
        when(prefRepo.findByUser(limited)).thenReturn(Optional.of(pref(limited, 1, null, null, null, null, null, null)));
        when(prefRepo.findByUser(three)).thenReturn(Optional.of(pref(three, 1, 1, 1, null, null, null, null)));
        when(prefRepo.findByUser(fullHigherId)).thenReturn(Optional.of(pref(fullHigherId, 1, 1, 1, 1, false, false, 1)));
        when(prefRepo.findByUser(fullLowerId)).thenReturn(Optional.of(pref(fullLowerId, 1, 1, 1, 1, false, false, 1)));
        when(prefRepo.findByUser(zero)).thenReturn(Optional.of(pref(zero, 5, 5, 5, 5, true, true, 5)));

        var expectedPages = List.of(List.of(5L, 6L), List.of(4L, 7L), List.of(2L, 3L));
        for (int page = 0; page < expectedPages.size(); page++) {
            var feed = matching.getFeed(me, null, null, null, null, page, 2);
            assertEquals(6, feed.total());
            assertEquals(expectedPages.get(page), feed.items().stream().map(MatchDtos.MatchCard::userId).toList());
        }
    }

    private MatchDtos.ExplainResponse explainWith(AppUser peer, Preference a, Preference b) {
        when(profileRepo.findByUserId(peer.getId()))
                .thenReturn(Optional.of(profile(peer, "Colombo", "CS", 2, "MALE", "ANY", "")));
        when(prefRepo.findByUser(me)).thenReturn(Optional.of(a));
        when(prefRepo.findByUser(peer)).thenReturn(Optional.of(b));
        return matching.explain(me, peer.getId());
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

    private static Preference pref(AppUser u, Integer sleep, Integer clean, Integer noise, Integer guests,
                                   Boolean smoke, Boolean drink, Integer intro) {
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
