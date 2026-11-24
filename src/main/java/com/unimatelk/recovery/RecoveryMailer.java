package com.unimatelk.recovery;

import java.net.URI;

@FunctionalInterface
public interface RecoveryMailer {
    void send(String recipient, URI resetLink) throws Exception;
}
