package com.unimatelk.config;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.net.URI;

@TestConfiguration(proxyBeanMethods = false)
public class LoopbackGoogleTokenRevocation {
    @Bean
    @Primary
    GoogleTokenRevocation fixtureGoogleTokenRevocation(@Qualifier("googleRevocationEndpoint") URI endpoint) {
        return new GoogleTokenRevocation(endpoint);
    }
}
