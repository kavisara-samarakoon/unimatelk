package com.unimatelk.identity;

import java.net.URI;

@FunctionalInterface
public interface VerificationMailer {
    void send(String recipient, URI link) throws Exception;

    default void sendEmailChangeLink(String recipient, URI link) throws Exception {
        throw new NeverSubmitted();
    }

    default void sendEmailChangeNotice(String recipient) throws Exception {
        throw new NeverSubmitted();
    }

    default void sendDeletionLink(String recipient, URI link) throws Exception {
        throw new NeverSubmitted();
    }

    default Submission submitSecurityNotice(String recipient, String subject, String body) {
        return Submission.RETRYABLE;
    }

    enum Submission { ACCEPTED, RETRYABLE, REFUSED, UNCERTAIN }

    /** The adapter may throw this only before submitting any message to SMTP. */
    final class NeverSubmitted extends Exception {
        public NeverSubmitted() { super("Mail was not submitted"); }
    }
}
