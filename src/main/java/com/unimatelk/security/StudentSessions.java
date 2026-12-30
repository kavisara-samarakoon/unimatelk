package com.unimatelk.security;

import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** Persists only the existing opaque servlet session ID after a verified student login. */
public final class StudentSessions {
    static final Duration LIFETIME = Duration.ofDays(30);
    private static final String DEADLINE = StudentSessions.class.getName();
    private static final String SET_COOKIE = "Set-Cookie";
    private final Clock clock;

    public StudentSessions() { this(Clock.systemUTC()); }

    public StudentSessions(Clock clock) { this.clock = clock; }

    private record Expiration(Instant deadline, Clock clock) {
        boolean elapsed() { return !clock.instant().isBefore(deadline); }
    }

    public void persist(HttpServletRequest request, HttpServletResponse response) {
        HttpSession session = request.getSession(false);
        if (session == null || session.getAttribute(DEADLINE) != null) return;
        int age = Math.toIntExact(LIFETIME.toSeconds());
        session.setMaxInactiveInterval(age);
        session.setAttribute(DEADLINE, new Expiration(clock.instant().plus(LIFETIME), clock));

        var config = request.getServletContext().getSessionCookieConfig();
        String name = config.getName() == null ? "JSESSIONID" : config.getName();
        String prefix = name + "=";
        String current = prefix + session.getId();
        List<String> headers = List.copyOf(response.getHeaders(SET_COOKIE));
        var issued = headers.stream()
                .filter(header -> header.equals(current) || header.startsWith(current + ";"))
                .findFirst();
        // Replace the container's session cookie in place, preserving its path and security attributes.
        // Other cookies (including the rotated CSRF cookie) must keep their original headers.
        if (issued.isPresent()) {
            response.setHeader(SET_COOKIE, issued.get().replaceAll("(?i);\\s*(?:max-age|expires)=[^;]*", "") + "; Max-Age=" + age);
            headers.stream().filter(header -> !header.startsWith(prefix))
                    .forEach(header -> response.addHeader(SET_COOKIE, header));
        } else {
            var cookie = new Cookie(name, session.getId());
            String context = request.getContextPath();
            cookie.setPath(config.getPath() != null ? config.getPath() : context.isEmpty() ? "/" : context);
            if (config.getDomain() != null) cookie.setDomain(config.getDomain());
            cookie.setHttpOnly(true);
            cookie.setSecure(config.isSecure() || request.isSecure());
            cookie.setAttribute("SameSite", "Lax");
            cookie.setMaxAge(age);
            response.addCookie(cookie);
        }
    }

    /** Checked separately from Tomcat's sliding inactivity timeout, including on open chat connections. */
    public static boolean isExpired(HttpSession session) {
        try {
            return session.getAttribute(DEADLINE) instanceof Expiration expiration && expiration.elapsed();
        } catch (IllegalStateException invalidated) {
            return true;
        }
    }

    public Filter expiryFilter() {
        return (request, response, chain) -> {
            var session = ((HttpServletRequest) request).getSession(false);
            if (session != null && isExpired(session)) {
                try {
                    session.invalidate();
                } catch (IllegalStateException alreadyInvalidated) {
                    // A concurrent expiry or logout already ended this session.
                }
            }
            chain.doFilter(request, response);
        };
    }
}
