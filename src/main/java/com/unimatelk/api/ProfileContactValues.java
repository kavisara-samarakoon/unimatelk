package com.unimatelk.api;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

final class ProfileContactValues {
    private static final Pattern PHONE_INPUT = Pattern.compile("(?:\\+|00)[0-9 ().-]+");
    private static final Pattern INTERNATIONAL_NUMBER = Pattern.compile("\\+[1-9][0-9]{7,14}");
    private static final Pattern EMAIL = Pattern.compile(
            "[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?"
                    + "(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+");
    private static final Pattern X_HANDLE = Pattern.compile("/([A-Za-z0-9_]{1,15})/?");
    private static final Set<String> X_HOSTS = Set.of("x.com", "www.x.com", "twitter.com", "www.twitter.com");
    private static final Set<String> X_RESERVED = Set.of(
            "about", "account", "ads", "analytics", "compose", "download", "explore", "hashtag", "help", "home",
            "i", "intent", "jobs", "login", "logout", "messages", "notifications", "oauth", "privacy",
            "search", "settings", "share", "signup", "tos", "topics");

    private static final Set<String> FACEBOOK_HOSTS = Set.of("facebook.com", "www.facebook.com");
    private static final Set<String> INSTAGRAM_HOSTS = Set.of("instagram.com", "www.instagram.com");

    private ProfileContactValues() {}

    static String facebookUrl(String value) {
        return platformUrl(value, FACEBOOK_HOSTS);
    }

    static String instagramUrl(String value) {
        return platformUrl(value, INSTAGRAM_HOSTS);
    }

    private static String platformUrl(String value, Set<String> allowedHosts) {
        if (value == null || value.length() > 300 || hasControls(value)) return null;
        String trimmed = value.trim();
        try {
            URI url = URI.create(trimmed);
            String host = url.getHost();
            if ("https".equalsIgnoreCase(url.getScheme()) && host != null
                    && host.equalsIgnoreCase(url.getRawAuthority())
                    && allowedHosts.contains(host.toLowerCase(Locale.ROOT))) return trimmed;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        return null;
    }

    static void validateSocialLinks(ProfileDtos.UpsertProfileRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        String facebook = request.facebookUrl();
        String instagram = request.instagramUrl();
        if (facebook != null && (hasControls(facebook) || !facebook.trim().isEmpty() && facebookUrl(facebook) == null)) {
            errors.put("facebookUrl", "Enter an HTTPS link from facebook.com or www.facebook.com.");
        }
        if (instagram != null && (hasControls(instagram) || !instagram.trim().isEmpty() && instagramUrl(instagram) == null)) {
            errors.put("instagramUrl", "Enter an HTTPS link from instagram.com or www.instagram.com.");
        }
        if (!errors.isEmpty()) throw new InvalidContacts(errors);
    }

    static final class InvalidContacts extends RuntimeException {
        final Map<String, String> errors;

        InvalidContacts(Map<String, String> errors) {
            this.errors = errors;
        }
    }

    static boolean hasControls(String value) {
        return value.codePoints().anyMatch(Character::isISOControl);
    }

    static String whatsapp(String value) {
        if (hasControls(value)) return null;
        String trimmed = value.strip();
        if (!PHONE_INPUT.matcher(trimmed).matches()) return null;
        String compact = trimmed.replaceAll("[ ().-]", "");
        if (compact.startsWith("00")) compact = "+" + compact.substring(2);
        return INTERNATIONAL_NUMBER.matcher(compact).matches() ? compact : null;
    }

    static String email(String value) {
        if (hasControls(value)) return null;
        String trimmed = value.strip();
        if (trimmed.length() > 254 || !EMAIL.matcher(trimmed).matches()) return null;
        int at = trimmed.indexOf('@');
        String local = trimmed.substring(0, at);
        if (local.length() > 64 || local.startsWith(".") || local.endsWith(".") || local.contains("..")) return null;
        return local + "@" + trimmed.substring(at + 1).toLowerCase(Locale.ROOT);
    }

    static String xUrl(String value) {
        if (hasControls(value)) return null;
        try {
            URI url = URI.create(value.strip());
            if (!"https".equalsIgnoreCase(url.getScheme()) || url.getHost() == null || url.getRawUserInfo() != null
                    || url.getPort() != -1 || !X_HOSTS.contains(url.getHost().toLowerCase(Locale.ROOT))) return null;
            var handle = X_HANDLE.matcher(url.getRawPath());
            if (!handle.matches() || X_RESERVED.contains(handle.group(1).toLowerCase(Locale.ROOT))) return null;
            return "https://x.com/" + handle.group(1);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    record Value(String value, boolean shared) {
        Value update(String supplied, String normalized, Boolean consent) {
            String next = supplied == null ? value : normalized;
            boolean share = consent == null ? shared && Objects.equals(value, next) : consent;
            return new Value(next, next != null && share);
        }
    }
}
