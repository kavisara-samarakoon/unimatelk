package com.unimatelk.service;

import java.util.regex.Pattern;

record ProfileMediaPath(long ownerId, boolean portrait) {
    private static final String ID = "[1-9][0-9]{0,18}";
    private static final String EXTENSION = "\\.(?i:jpg|jpeg|png|webp)";
    private static final String UUID = "[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}";
    private static final String KEY = "(?:" + ID + "|" + UUID + ")";
    private static final Pattern CANONICAL = Pattern.compile(
            "profiles/(" + ID + ")/(profile|cover)-" + KEY + EXTENSION);
    private static final Pattern LEGACY = Pattern.compile(
            "(?:profile-(" + ID + ")-" + ID + "|profile_(" + ID + ")_" + UUID + ")" + EXTENSION);

    static ProfileMediaPath parse(String relative) {
        try {
            var canonical = CANONICAL.matcher(relative);
            if (canonical.matches()) {
                return new ProfileMediaPath(Long.parseLong(canonical.group(1)), canonical.group(2).equals("profile"));
            }
            var legacy = LEGACY.matcher(relative);
            if (legacy.matches()) {
                String id = legacy.group(1) != null ? legacy.group(1) : legacy.group(2);
                return new ProfileMediaPath(Long.parseLong(id), true);
            }
        } catch (NumberFormatException invalidId) {
            return null;
        }
        return null;
    }

    static boolean isOwnedPortrait(String url, long ownerId) {
        if (url == null || !url.startsWith("/uploads/")) return false;
        var path = parse(url.substring("/uploads/".length()));
        return path != null && path.portrait() && path.ownerId() == ownerId;
    }
}
