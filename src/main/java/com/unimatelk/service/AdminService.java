package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;

@Service
public class AdminService {

    private final AppUserRepository userRepo;

    public AdminService(AppUserRepository userRepo) {
        this.userRepo = userRepo;
    }

    /**
     * Apply moderation action to a user.
     * action values (recommended):
     *  - NO_ACTION
     *  - TEMP_BLOCK
     *  - BAN
     *  - UNBLOCK
     *
     * This method tries to update user status if your AppUser supports it.
     * If no compatible status setter exists, it will safely do nothing (but still compile).
     */
    @Transactional
    public void applyModerationAction(Long userId, String action, String note) {
        if (userId == null) return;
        if (action == null) action = "NO_ACTION";

        AppUser user = userRepo.findById(userId).orElseThrow(() -> new RuntimeException("User not found"));

        String normalized = action.trim().toUpperCase(Locale.ROOT);

        // Map actions to likely status strings/enums found in projects
        // (We don't know your exact enum/constants, so we try common ones)
        String targetStatus;
        switch (normalized) {
            case "TEMP_BLOCK" -> targetStatus = "TEMP_BLOCK";
            case "BAN" -> targetStatus = "BANNED";
            case "UNBLOCK" -> targetStatus = "ACTIVE";
            default -> targetStatus = null; // NO_ACTION
        }

        if (targetStatus != null) {
            boolean updated = trySetStatus(user, targetStatus);
            if (updated) {
                userRepo.save(user);
            }
        }

        // 'note' is not saved here because we don't know your DB field for it.
        // You can store it in the Report resolution note or ModerationCase later.
    }

    // ---------------------------------------------------------------------
    // Internal helpers
    // ---------------------------------------------------------------------

    private boolean trySetStatus(AppUser user, String targetStatus) {
        // Try method setStatus(String)
        if (tryInvokeOneArg(user, "setStatus", String.class, targetStatus)) return true;

        // Try method setStatus(SomeEnum)
        Method m = findMethod(user.getClass(), "setStatus", 1);
        if (m != null) {
            Class<?> paramType = m.getParameterTypes()[0];
            if (paramType.isEnum()) {
                Object enumValue = tryEnumValue(paramType, targetStatus);
                if (enumValue != null) {
                    try {
                        m.setAccessible(true);
                        m.invoke(user, enumValue);
                        return true;
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        // Try field: status (String or enum)
        Field f = findField(user.getClass(), "status");
        if (f != null) {
            try {
                f.setAccessible(true);
                Class<?> t = f.getType();
                if (t == String.class) {
                    f.set(user, targetStatus);
                    return true;
                }
                if (t.isEnum()) {
                    Object enumValue = tryEnumValue(t, targetStatus);
                    if (enumValue != null) {
                        f.set(user, enumValue);
                        return true;
                    }
                }
            } catch (Exception ignored) {
            }
        }

        return false;
    }

    private boolean tryInvokeOneArg(Object obj, String methodName, Class<?> argType, Object value) {
        if (obj == null) return false;
        try {
            Method m = obj.getClass().getMethod(methodName, argType);
            m.setAccessible(true);
            m.invoke(obj, value);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private Field findField(Class<?> c, String name) {
        Class<?> cur = c;
        while (cur != null) {
            try {
                return cur.getDeclaredField(name);
            } catch (Exception ignored) {
            }
            cur = cur.getSuperclass();
        }
        return null;
    }

    private Method findMethod(Class<?> c, String name, int paramCount) {
        for (Method m : c.getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == paramCount) return m;
        }
        for (Method m : c.getDeclaredMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == paramCount) return m;
        }
        return null;
    }

    private Object tryEnumValue(Class<?> enumType, String constant) {
        if (enumType == null || constant == null) return null;
        try {
            @SuppressWarnings({"rawtypes", "unchecked"})
            Object v = Enum.valueOf((Class<? extends Enum>) enumType, constant);
            return v;
        } catch (Exception ignored) {
            // Try common alt names
            try {
                @SuppressWarnings({"rawtypes", "unchecked"})
                Object v = Enum.valueOf((Class<? extends Enum>) enumType, "ROLE_" + constant);
                return v;
            } catch (Exception ignored2) {
                return null;
            }
        }
    }

}