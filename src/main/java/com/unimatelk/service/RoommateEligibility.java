package com.unimatelk.service;

import java.util.Locale;

final class RoommateEligibility {
    private RoommateEligibility() {}

    static String declaredGender(String value) {
        if (value == null) return null;
        String gender = value.trim().toUpperCase(Locale.ROOT);
        return switch (gender) {
            case "MALE", "FEMALE" -> gender;
            default -> null;
        };
    }

    static boolean allows(String first, String second) {
        return first != null && first.equals(second);
    }
}
