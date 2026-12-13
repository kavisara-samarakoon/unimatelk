package com.unimatelk.recovery;

import java.time.Clock;
import java.util.HashMap;
import java.util.Map;

/** Fixed windows with a global ceiling on both work and retained keys. */
public final class RecoveryLimits {
    private final Clock clock;
    private final long windowMillis;
    private final int globalLimit;
    private final int sourceLimit;
    private final int emailLimit;
    private final int accountLimit;
    private final Map<String, Integer> sources = new HashMap<>();
    private final Map<String, Integer> emails = new HashMap<>();
    private final Map<Long, Integer> accounts = new HashMap<>();
    private long window = Long.MIN_VALUE;
    private int accepted;

    public RecoveryLimits(Clock clock, long windowMillis, int globalLimit, int sourceLimit, int emailLimit) {
        this(clock, windowMillis, globalLimit, sourceLimit, emailLimit, globalLimit);
    }

    public RecoveryLimits(Clock clock, long windowMillis, int globalLimit, int sourceLimit, int emailLimit, int accountLimit) {
        this.clock = clock;
        this.windowMillis = windowMillis;
        this.globalLimit = globalLimit;
        this.sourceLimit = sourceLimit;
        this.emailLimit = emailLimit;
        this.accountLimit = accountLimit;
    }

    public boolean admit(String source, String emailKey) {
        return admit(source, emailKey, null);
    }

    public synchronized boolean admit(String source, String emailKey, Long accountId) {
        long now = Math.floorDiv(clock.millis(), windowMillis);
        if (now > window) {
            window = now;
            accepted = 0;
            sources.clear();
            emails.clear();
            accounts.clear();
        }
        if (accepted >= globalLimit || sources.getOrDefault(source, 0) >= sourceLimit
                || (emailKey != null && emails.getOrDefault(emailKey, 0) >= emailLimit)
                || (accountId != null && accounts.getOrDefault(accountId, 0) >= accountLimit)) return false;
        accepted++;
        sources.merge(source, 1, Integer::sum);
        if (emailKey != null) emails.merge(emailKey, 1, Integer::sum);
        if (accountId != null) accounts.merge(accountId, 1, Integer::sum);
        return true;
    }
}
