package com.unimatelk.service;

import com.unimatelk.api.MatchDtos;
import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Preference;
import com.unimatelk.domain.Profile;
import com.unimatelk.repo.BlockRepository;
import com.unimatelk.repo.PreferenceRepository;
import com.unimatelk.repo.ProfileRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

@Service
public class MatchingService {
    private static final int TOTAL_PREFERENCES = 7;
    private static final int MINIMUM_COMPARABLE_PREFERENCES = 3;

    private final ProfileRepository profileRepo;
    private final PreferenceRepository prefRepo;
    private final BlockRepository blockRepo;

    public MatchingService(ProfileRepository profileRepo, PreferenceRepository prefRepo, BlockRepository blockRepo) {
        this.profileRepo = profileRepo;
        this.prefRepo = prefRepo;
        this.blockRepo = blockRepo;
    }

    @Transactional(readOnly = true)
    public MatchDtos.FeedResponse getFeed(
            AppUser me,
            String campus,
            String degree,
            Integer year,
            String keyword,
            int page,
            int size
    ) {

        if (page < 0) page = 0;
        if (size <= 0 || size > 50) size = 10;
        if (!me.isRoommateSeeking()) return new MatchDtos.FeedResponse(List.of(), page, size, 0, true);

        Profile myProfile = profileRepo.findByUser(me).orElse(null);
        String gender = roommateGender(myProfile);
        if (gender == null) return new MatchDtos.FeedResponse(List.of(), page, size, 0, false);

        // block filtering: users I blocked + users who blocked me
        Set<Long> blockedIds = new HashSet<>();
        blockedIds.addAll(blockRepo.findBlockedIdsByBlocker(me));
        blockedIds.addAll(blockRepo.findBlockerIdsWhoBlocked(me));

        String defaultCampus = keyword == null || keyword.isBlank() ? myProfile.getCampus() : null;
        String effectiveCampus = (campus != null && !campus.isBlank()) ? campus : defaultCampus;

        Preference myPref = prefRepo.findByUser(me).orElse(null);

        List<MatchDtos.MatchCard> all = profileRepo.findAll().stream()
                .filter(p -> p.getUser() != null)
                .filter(p -> !Objects.equals(p.getUser().getId(), me.getId()))
                .filter(p -> ProfileVisibility.eligibleForDiscovery(me, p.getUser()))
                .filter(p -> p.getUser().isRoommateSeeking())
                .filter(p -> !blockedIds.contains(p.getUser().getId()))
                .filter(p -> effectiveCampus == null || effectiveCampus.isBlank() ||
                        (p.getCampus() != null && p.getCampus().trim().equalsIgnoreCase(effectiveCampus.trim())))
                .filter(p -> degree == null || degree.isBlank() ||
                        (p.getDegree() != null && p.getDegree().toLowerCase(Locale.ROOT).contains(degree.trim().toLowerCase(Locale.ROOT))))
                .filter(p -> year == null || Objects.equals(p.getYearOfStudy(), year))
                .filter(p -> RoommateEligibility.allows(gender, roommateGender(p)))
                .filter(p -> keyword == null || keyword.isBlank() || matchesKeyword(p, keyword))
                .map(p -> toCard(p, myPref))
                .sorted(Comparator.comparing(MatchDtos.MatchCard::matchPercent,
                                Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparingInt(card -> card.matchPercent() == null ? 0 : -card.comparablePreferenceCount())
                        .thenComparing(MatchDtos.MatchCard::userId, Comparator.nullsLast(Comparator.naturalOrder())))
                .collect(Collectors.toList());

        long total = all.size();
        int from = (int) Math.min((long) page * size, total);
        int to = (int) Math.min((long) from + size, total);
        List<MatchDtos.MatchCard> items = all.subList(from, to);

        return new MatchDtos.FeedResponse(items, page, size, total, false);
    }

    @Transactional(readOnly = true)
    public MatchDtos.ExplainResponse explain(AppUser me, Long userId) {
        if (!me.isRoommateSeeking() || Objects.equals(userId, me.getId())) {
            throw new IllegalArgumentException("Profile not found");
        }

        String gender = roommateGender(profileRepo.findByUser(me).orElse(null));
        Profile otherProfile = profileRepo.findByUserId(userId).orElse(null);
        if (!RoommateEligibility.allows(gender, roommateGender(otherProfile))
                || otherProfile.getUser() == null
                || !ProfileVisibility.eligibleForDiscovery(me, otherProfile.getUser())
                || !otherProfile.getUser().isRoommateSeeking()
                || blockRepo.existsEitherDirection(me, otherProfile.getUser())) {
            throw new IllegalArgumentException("Profile not found");
        }
        Preference myPref = prefRepo.findByUser(me).orElse(null);
        MatchResult r = computeScore(myPref, prefRepo.findByUser(otherProfile.getUser()).orElse(null));
        return new MatchDtos.ExplainResponse(otherProfile.getUser().getId(),
                r.percent(), r.comparableCount(), TOTAL_PREFERENCES, r.reasons());
    }

    private boolean matchesKeyword(Profile p, String keyword) {
        String k = keyword.trim().toLowerCase(Locale.ROOT);
        return (p.getUser().getName() != null && p.getUser().getName().toLowerCase(Locale.ROOT).contains(k))
                || (p.getDegree() != null && p.getDegree().toLowerCase(Locale.ROOT).contains(k))
                || (p.getBio() != null && p.getBio().toLowerCase(Locale.ROOT).contains(k))
                || (p.getCampus() != null && p.getCampus().toLowerCase(Locale.ROOT).contains(k));
    }

    private static String roommateGender(Profile profile) {
        return profile == null ? null : RoommateEligibility.declaredGender(profile.getGender());
    }

    private MatchDtos.MatchCard toCard(Profile p, Preference myPref) {
        Preference otherPref = prefRepo.findByUser(p.getUser()).orElse(null);
        MatchResult r = computeScore(myPref, otherPref);
        return new MatchDtos.MatchCard(
                p.getUser().getId(),
                p.getUser().getName(),
                p.getCampus(),
                p.getDegree(),
                p.getYearOfStudy(),
                p.getGender(),
                p.getProfilePhotoPath(),
                r.percent(),
                r.comparableCount(),
                TOTAL_PREFERENCES,
                r.reasons()
        );
    }

    private record FeatureScore(int weight, int points, String reason) {}

    private record MatchResult(Integer percent, int comparableCount, List<String> reasons) {}

    private static MatchResult computeScore(Preference a, Preference b) {
        if (a == null || b == null) return new MatchResult(null, 0, List.of());

        List<FeatureScore> comparable = new ArrayList<>(TOTAL_PREFERENCES);
        addScale(comparable, "sleep schedule", a.getSleepSchedule(), b.getSleepSchedule(), 20);
        addScale(comparable, "cleanliness", a.getCleanliness(), b.getCleanliness(), 20);
        addScale(comparable, "noise tolerance", a.getNoiseTolerance(), b.getNoiseTolerance(), 15);
        addScale(comparable, "guest frequency", a.getGuests(), b.getGuests(), 15);
        addBoolean(comparable, "smoking", a.getSmokingOk(), b.getSmokingOk(), 10);
        addBoolean(comparable, "drinking", a.getDrinkingOk(), b.getDrinkingOk(), 10);
        addScale(comparable, "social energy", a.getIntrovert(), b.getIntrovert(), 10);

        Integer percent = null;
        if (comparable.size() >= MINIMUM_COMPARABLE_PREFERENCES) {
            int earned = comparable.stream().mapToInt(FeatureScore::points).sum();
            int maximum = comparable.stream().mapToInt(FeatureScore::weight).sum();
            percent = (int) Math.round(100.0 * earned / maximum);
        }

        List<String> reasons = comparable.stream()
                .sorted(Comparator.comparingInt(FeatureScore::points).reversed())
                .limit(3)
                .map(FeatureScore::reason)
                .toList();
        return new MatchResult(percent, comparable.size(), reasons);
    }

    private static void addScale(List<FeatureScore> comparable, String label, Integer a, Integer b, int weight) {
        if (!validScale(a) || !validScale(b)) return;

        int diff = Math.abs(a - b);
        int points = (int) Math.round((1.0 - diff / 4.0) * weight);
        String reason;
        if (diff <= 1) reason = "✅ Similar " + label;
        else if (diff == 2) reason = "👍 Compatible " + label;
        else reason = "🙂 Some differences in " + label;

        comparable.add(new FeatureScore(weight, points, reason));
    }

    private static boolean validScale(Integer value) {
        return value != null && value >= 1 && value <= 5;
    }

    private static void addBoolean(List<FeatureScore> comparable, String label, Boolean a, Boolean b, int weight) {
        if (a == null || b == null) return;

        boolean same = a.equals(b);
        String reason = (same ? "✅ Same " : "⚠️ Different ") + label + " preference";
        comparable.add(new FeatureScore(weight, same ? weight : 0, reason));
    }
}
