package com.unimatelk.identity;

import java.net.URI;

@FunctionalInterface
public interface VerificationMailer {
    void send(String recipient, URI link) throws Exception;

    /** The adapter may throw this only before submitting any message to SMTP. */
    final class NeverSubmitted extends Exception {
        public NeverSubmitted() { super("Mail was not submitted"); }
    }
}
