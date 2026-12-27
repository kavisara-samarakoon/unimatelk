package com.unimatelk.staff;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.WebUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

@Component
public class StaffSession {
    private static final String KEY = StaffSession.class.getName();
    private static final Duration PRE_AUTH = Duration.ofMinutes(5);
    private static final Duration IDLE = Duration.ofHours(1);
    private static final Duration ABSOLUTE = Duration.ofHours(8);
    private static final Duration SENSITIVE_FRESHNESS = Duration.ofMinutes(5);
    private static final Duration MAIN_ADMIN_STEP_UP = Duration.ofHours(2);
    private final StaffAuthenticatorPolicy policy;
    private final Clock clock;

    enum Purpose { SIGN_IN, STEP_UP, REGISTER }
    private enum Access { INSPECT, ACTIVE, ORDINARY_WRITE, SENSITIVE_WRITE }
    record Challenge(Purpose purpose, byte[] value, Instant expiresAt, byte[] enrollmentDigest) {}
    record Attempt(State state, Challenge challenge) {}

    static final class State {
        final long accountId;
        final long version;
        final Instant started;
        Instant lastActivity;
        Instant assertion;
        byte[] provingKey;
        boolean active;
        boolean previouslyVerified;
        boolean steppedUp;
        Attempt inFlight;
        Challenge challenge;

        State(long accountId, long version, Instant started) {
            this.accountId = accountId;
            this.version = version;
            this.started = started;
            this.lastActivity = started;
        }
    }

    @Autowired
    public StaffSession(StaffAuthenticatorPolicy policy) { this(policy, Clock.systemUTC()); }

    StaffSession(StaffAuthenticatorPolicy policy, Clock clock) {
        this.policy = policy;
        this.clock = clock;
    }

    public void begin(HttpSession session, long accountId, long version) {
        synchronized (WebUtils.getSessionMutex(session)) {
            var now = clock.instant();
            // Keep the session-only password login available when staff authority times out.
            session.setMaxInactiveInterval(Math.toIntExact(ABSOLUTE.toSeconds()));
            session.setAttribute(KEY, new State(accountId, version, now));
        }
    }

    public boolean authorized(long id, long version, boolean requireFresh, List<byte[]> verifiedCredentials) {
        return checkAccess(id, version, requireFresh ? Access.ORDINARY_WRITE : Access.ACTIVE, verifiedCredentials);
    }

    public boolean authorizedSensitive(long id, long version, List<byte[]> verifiedCredentials) {
        return checkAccess(id, version, Access.SENSITIVE_WRITE, verifiedCredentials);
    }

    public boolean inspectAuthority(long id, long version, List<byte[]> verifiedCredentials) {
        return checkAccess(id, version, Access.INSPECT, verifiedCredentials);
    }

    private boolean checkAccess(long id, long version, Access access, List<byte[]> verifiedCredentials) {
        var request = currentRequest();
        if (request == null) return false;
        var session = request.getSession(false);
        if (session == null) return false;
        synchronized (WebUtils.getSessionMutex(session)) {
            var now = clock.instant();
            var state = valid(session, id, version, now);
            if (state == null || !state.active || !acceptsProof(id, state.provingKey)
                    || verifiedCredentials.stream().noneMatch(key -> Arrays.equals(key, state.provingKey))) return false;
            if (access == Access.SENSITIVE_WRITE && !fresh(state, now, SENSITIVE_FRESHNESS)) return false;
            if (access == Access.ORDINARY_WRITE && !fresh(state, now, ordinaryFreshness(state))) return false;
            if (access != Access.INSPECT) state.lastActivity = now;
            return true;
        }
    }

    public void requireMainAdminPin() {
        policy.requireMainAdminPin();
    }

    boolean acceptsProof(long id, byte[] verifiedProof) {
        return policy.permits(id, verifiedProof);
    }

    boolean isPinned(long id, byte[] key) {
        return policy.isPinned(id, key);
    }

    public boolean available(long id, long version) {
        var request = currentRequest();
        if (request == null) return false;
        var session = request.getSession(false);
        if (session == null) return false;
        synchronized (WebUtils.getSessionMutex(session)) {
            return valid(session, id, version, clock.instant()) != null;
        }
    }

    boolean fresh(HttpSession session, long id, long version) {
        synchronized (WebUtils.getSessionMutex(session)) {
            var now = clock.instant();
            var state = valid(session, id, version, now);
            return state != null && fresh(state, now, SENSITIVE_FRESHNESS);
        }
    }

    byte[] provingKey(HttpSession session, long id, long version) {
        synchronized (WebUtils.getSessionMutex(session)) {
            var now = clock.instant();
            var state = valid(session, id, version, now);
            return state != null && fresh(state, now, SENSITIVE_FRESHNESS) ? state.provingKey.clone() : null;
        }
    }

    void issue(HttpSession session, long id, long version, Purpose purpose, byte[] value, byte[] enrollmentDigest) {
        synchronized (WebUtils.getSessionMutex(session)) {
            var now = clock.instant();
            var state = require(session, id, version, now);
            if (state.inFlight != null || purpose == Purpose.STEP_UP && !state.active
                    || purpose == Purpose.SIGN_IN && state.active) throw denied();
            state.challenge = new Challenge(purpose, value, now.plusSeconds(120), enrollmentDigest);
        }
    }

    Attempt consume(HttpSession session, long id, long version, Purpose purpose) {
        synchronized (WebUtils.getSessionMutex(session)) {
            var now = clock.instant();
            var state = require(session, id, version, now);
            if (state.inFlight != null) throw denied();
            var challenge = state.challenge;
            state.challenge = null;
            if (challenge == null || challenge.purpose() != purpose || !now.isBefore(challenge.expiresAt())) {
                throw denied();
            }
            state.inFlight = new Attempt(state, challenge);
            return state.inFlight;
        }
    }

    void check(HttpSession session, Attempt attempt) {
        synchronized (WebUtils.getSessionMutex(session)) {
            var now = clock.instant();
            var state = attempt.state();
            if (valid(session, state.accountId, state.version, now) != state || state.inFlight != attempt
                    || !now.isBefore(attempt.challenge().expiresAt())) throw denied();
        }
    }

    void finish(HttpServletRequest request, HttpSession session, Attempt attempt, boolean verified, boolean activate, byte[] key) {
        synchronized (WebUtils.getSessionMutex(session)) {
            var state = attempt.state();
            var now = clock.instant();
            boolean current = request.getSession(false) == session
                    && valid(session, state.accountId, state.version, now) == state && state.inFlight == attempt;
            if (current) state.inFlight = null;
            if (!verified || attempt.challenge().purpose() == Purpose.REGISTER) return;
            if (!current || !now.isBefore(attempt.challenge().expiresAt())) throw denied();
            if (state.assertion == null || !state.active && activate) request.changeSessionId();
            state.active = activate;
            state.previouslyVerified |= activate;
            state.steppedUp = attempt.challenge().purpose() == Purpose.STEP_UP;
            state.provingKey = key.clone();
            state.assertion = now;
            state.lastActivity = now;
        }
    }

    private State require(HttpSession session, long id, long version, Instant now) {
        var state = valid(session, id, version, now);
        if (state == null) throw denied();
        return state;
    }

    private State valid(HttpSession session, long id, long version, Instant now) {
        try {
            if (!(session.getAttribute(KEY) instanceof State state) || state.accountId != id || state.version != version) return null;
            if (!now.isBefore(state.started.plus(ABSOLUTE))) return null;
            if (state.assertion != null && !now.isBefore(state.lastActivity.plus(IDLE))) {
                state.active = false;
                state.assertion = null;
                state.steppedUp = false;
                state.provingKey = null;
                state.challenge = null;
                state.inFlight = null;
            }
            if (!state.previouslyVerified && state.assertion == null && !now.isBefore(state.started.plus(PRE_AUTH))) return null;
            return state;
        } catch (IllegalStateException expired) {
            return null;
        }
    }

    private Duration ordinaryFreshness(State state) {
        return state.steppedUp && policy.isPinned(state.accountId, state.provingKey)
                ? MAIN_ADMIN_STEP_UP : SENSITIVE_FRESHNESS;
    }

    private static boolean fresh(State state, Instant now, Duration validity) {
        return state.assertion != null && now.isBefore(state.assertion.plus(validity));
    }

    private static HttpServletRequest currentRequest() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs ? attrs.getRequest() : null;
    }

    static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "Staff verification could not be completed. Sign in again if the session expired.");
    }
}
