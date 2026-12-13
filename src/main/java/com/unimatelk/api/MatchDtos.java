package com.unimatelk.api;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

public class MatchDtos {

    public record MatchCard(
            Long userId,
            String name,
            String campus,
            String degree,
            Integer yearOfStudy,
            String gender,
            String profilePhotoPath,
            @JsonInclude(JsonInclude.Include.ALWAYS) Integer matchPercent,
            int comparablePreferenceCount,
            int totalPreferenceCount,
            List<String> whyMatched
    ) {}

    public record FeedResponse(
            List<MatchCard> items,
            int page,
            int size,
            long total,
            boolean roommateSearchPaused
    ) {}

    public record ExplainResponse(
            Long userId,
            @JsonInclude(JsonInclude.Include.ALWAYS) Integer matchPercent,
            int comparablePreferenceCount,
            int totalPreferenceCount,
            List<String> whyMatched
    ) {}
}
