package com.unimatelk.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** Bound JSON body allocation before Jackson reads public authentication requests. */
final class IdentityBodyLimit extends OncePerRequestFilter {
    private static final int AUTH_LIMIT = 8192;
    private static final int SOCKJS_SEND_LIMIT = 64 * 1024;
    private final boolean enforceChat;

    IdentityBodyLimit(boolean enforceChat) { this.enforceChat = enforceChat; }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod()) || limit(request) == 0;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        int limit = limit(request);
        if (request.getContentLengthLong() > limit) {
            response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
            return;
        }
        chain.doFilter(new HttpServletRequestWrapper(request) {
            private ServletInputStream limited;

            @Override public ServletInputStream getInputStream() throws IOException {
                if (limited != null) return limited;
                ServletInputStream source = super.getInputStream();
                limited = new ServletInputStream() {
                    private int remaining = limit;

                    @Override public boolean isReady() { return source.isReady(); }
                    @Override public boolean isFinished() { return source.isFinished(); }
                    @Override public void setReadListener(ReadListener listener) { source.setReadListener(listener); }

                    @Override public int read() throws IOException {
                        int value = source.read();
                        if (value >= 0) used(1);
                        return value;
                    }

                    @Override public int read(byte[] bytes, int start, int length) throws IOException {
                        int count = source.read(bytes, start, Math.min(length, Math.max(1, remaining + 1)));
                        if (count > 0) used(count);
                        return count;
                    }

                    private void used(int count) throws IOException {
                        remaining -= count;
                        if (remaining < 0) throw new IOException("Authentication request is too large");
                    }
                };
                return limited;
            }
        }, response);
    }

    private int limit(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (path.startsWith("/api/auth/")) return AUTH_LIMIT;
        return enforceChat && path.startsWith("/ws/") && path.endsWith("/xhr_send") ? SOCKJS_SEND_LIMIT : 0;
    }
}
