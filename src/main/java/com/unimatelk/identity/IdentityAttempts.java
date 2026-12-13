package com.unimatelk.identity;

import com.unimatelk.recovery.RecoveryLimits;
import com.unimatelk.security.LocalPasswordPolicy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import java.util.regex.Pattern;

@Service
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
public class IdentityAttempts {
    private static final Pattern BCRYPT = Pattern.compile("\\$2[aby]\\$(0[4-9]|1[0-2])\\$[./A-Za-z0-9]{53}");
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private final String dummy = encoder.encode("Timing comparison for unavailable account");
    private final Semaphore loginWork;
    private final Semaphore proofWork;
    final RecoveryLimits mail;
    final RecoveryLimits redemption;
    private final RecoveryLimits proof;
    final RecoveryLimits login;

    IdentityAttempts(Environment env) {
        long window = Duration.ofSeconds(VerificationConfiguration.setting(env, "rate-window-seconds", 600, 3600))
                .toMillis();
        mail = limits(env, window, "mail", 120, 12, 8);
        redemption = limits(env, window, "confirm", 120, 15, 12);
        proof = limits(env, window, "proof", 120, 12, 8);
        login = limits(env, window, "login", 180, 20, 12);
        int workers = VerificationConfiguration.setting(env, "hash-workers-per-pool", 2, 4);
        loginWork = new Semaphore(workers);
        proofWork = new Semaphore(workers);
    }

    private static RecoveryLimits limits(Environment env, long window, String name, int global, int source, int key) {
        return new RecoveryLimits(Clock.systemUTC(), window,
                VerificationConfiguration.setting(env, name + "-global", global, 10000),
                VerificationConfiguration.setting(env, name + "-source", source, 1000),
                VerificationConfiguration.setting(env, name + "-key", key, 1000));
    }

    public void admitLogin(String source, String email) {
        if (!login.admit(source, email)) throw limited();
    }

    void admitProof(String source, String key) {
        if (!proof.admit(source, key)) throw limited();
    }

    public boolean loginMatches(String password, String hash) {
        return run(loginWork, () -> matches(password, hash));
    }

    boolean matches(String password, String hash) {
        boolean valid = hash != null && BCRYPT.matcher(hash).matches();
        boolean fits = LocalPasswordPolicy.fitsBcrypt(password);
        boolean matches = encoder.matches(fits ? password : "", valid ? hash : dummy);
        return fits && valid && matches;
    }

    String encode(String password) { return encoder.encode(password); }

    <T> T proofWork(Supplier<T> action) { return run(proofWork, action); }

    private static <T> T run(Semaphore budget, Supplier<T> action) {
        if (!budget.tryAcquire()) throw limited();
        try {
            return action.get();
        } finally {
            budget.release();
        }
    }

    static ResponseStatusException limited() {
        return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Try again later.");
    }
}
