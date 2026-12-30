package com.unimatelk.service;

import org.springframework.stereotype.Component;

import java.time.Instant;

@Component
public class ChatMessageTime {
    public Instant now() {
        return Instant.now();
    }
}
