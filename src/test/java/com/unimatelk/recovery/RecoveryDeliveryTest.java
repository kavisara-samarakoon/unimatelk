package com.unimatelk.recovery;

import jakarta.mail.Session;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.service.AdminAuthorization;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.util.ArrayDeque;
import java.util.Optional;
import java.util.concurrent.RejectedExecutionException;

import static com.unimatelk.recovery.RecoveryTokensTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class RecoveryDeliveryTest {
    private final MutableClock clock = new MutableClock();
    private final RecoveryTokens tokens = mock(RecoveryTokens.class);
    private final RecoveryMailer mailer = mock(RecoveryMailer.class);
    private final ArrayDeque<Runnable> queued = new ArrayDeque<>();
    private final URI origin = RecoveryConfiguration.trustedOrigin("https://app.example.invalid");

    @Test
    void submissionDoesNotLookUpAccountsOrSendMailUntilWorkerRuns(CapturedOutput output) throws Exception {
        String token = "synthetic-secret-sentinel";
        when(tokens.issue(EMAIL, NOW)).thenReturn(Optional.of(new RecoveryTokens.Delivery(EMAIL, token)));
        doThrow(new IllegalStateException("Synthetic SMTP failure containing " + token))
                .when(mailer).send(eq(EMAIL), any());
        var recovery = new PasswordRecovery(clock, tokens, mailer, origin, queued::add, limits(), limits());
        recovery.request(EMAIL.toUpperCase(java.util.Locale.ROOT), "192.0.2.1", false);
        recovery.request("missing@example.invalid", "192.0.2.2", true);
        verifyNoInteractions(tokens, mailer);
        assertEquals(2, queued.size());
        queued.remove().run();
        queued.remove().run();
        verify(mailer).send(EMAIL, URI.create("https://app.example.invalid/reset.html#token=" + token));
        assertFalse(output.getAll().contains(token));
        assertFalse(output.getAll().contains(EMAIL));
    }

    @Test
    void queuedDeliveryCarriesTheGenerationObservedOnAdmission() {
        var cutover = mock(RecoveryCutover.class);
        when(cutover.active()).thenReturn(false, true);
        var recovery = new PasswordRecovery(clock, tokens, mailer, origin, queued::add, limits(), limits(), cutover);
        recovery.request(EMAIL, "192.0.2.1", true);
        verifyNoInteractions(tokens, mailer);
        queued.remove().run();
        verify(tokens).issue(EMAIL, NOW, false);
        verify(cutover, times(1)).active();
    }

    @Test
    void modernLinkUsesOnlyTheConfiguredOrigin() throws Exception {
        String token = "synthetic-secret-sentinel";
        when(tokens.issue(EMAIL, NOW)).thenReturn(Optional.of(new RecoveryTokens.Delivery(EMAIL, token)));
        var recovery = new PasswordRecovery(clock, tokens, mailer, origin, Runnable::run, limits(), limits());
        recovery.request(EMAIL, "192.0.2.1", true);
        verify(mailer).send(EMAIL, origin.resolve("/welcome/reset-password#token=" + token));
    }

    @Test
    void queueRejectionAndRateLimitsAvoidUnboundedAsyncWork() {
        var recovery = new PasswordRecovery(clock, tokens, mailer, origin,
                command -> { throw new RejectedExecutionException(); }, limits(), limits());
        assertDoesNotThrow(() -> recovery.request(EMAIL, "192.0.2.1", false));
        verifyNoInteractions(tokens, mailer);

        var counts = new RecoveryLimits(clock, 1000, 3, 2, 1);
        assertTrue(counts.admit("one", "email1"));
        assertFalse(counts.admit("two", "email1"));
        assertTrue(counts.admit("one", "email2"));
        assertFalse(counts.admit("one", "email3"));
        assertTrue(counts.admit("two", "email3"));
        assertFalse(counts.admit("unique-source", "unique-email"));
        clock.advance(1);
        assertTrue(counts.admit("unique-source", "unique-email"));

        var resetLimit = new RecoveryLimits(clock, 1000, 2, 1, 1);
        var resets = new PasswordRecovery(clock, tokens, mailer, origin, queued::add, limits(), resetLimit);
        resets.reset("synthetic-token", "synthetic-password", "source");
        var denied = assertThrows(ResponseStatusException.class,
                () -> resets.reset("synthetic-token", "synthetic-password", "source"));
        assertEquals(429, denied.getStatusCode().value());
        verify(tokens, times(1)).consume(any(), any());
    }

    @Test
    void smtpProviderAndTlsTimeoutConfigurationWorkWithoutConnecting() throws Exception {
        var properties = SmtpRecoveryMailer.smtpProperties("smtp.example.invalid", 587, true);
        assertEquals("true", properties.getProperty("mail.smtp.starttls.required"));
        assertEquals("true", properties.getProperty("mail.smtp.ssl.checkserveridentity"));
        for (String timeout : new String[]{"connectiontimeout", "timeout", "writetimeout"}) {
            assertTrue(Integer.parseInt(properties.getProperty("mail.smtp." + timeout)) > 0);
        }
        try (var transport = Session.getInstance(properties).getTransport("smtp")) {
            assertFalse(transport.isConnected());
        }
        assertDoesNotThrow(() -> new SmtpRecoveryMailer("smtp.example.invalid", 587, "from@example.invalid", "", ""));
        assertThrows(IllegalArgumentException.class, () -> RecoveryConfiguration.trustedOrigin("http://app.example.invalid"));
        assertThrows(IllegalArgumentException.class, () -> RecoveryConfiguration.trustedOrigin("https://app.example.invalid/path"));
        assertThrows(IllegalArgumentException.class, () -> RecoveryConfiguration.trustedOrigin("https://user@app.example.invalid"));
    }

    @Test
    void optInConfigurationCreatesBoundedWorkerAndSmtpAdapterWithoutSending() {
        var context = new ApplicationContextRunner().withUserConfiguration(RecoveryConfiguration.class)
                .withBean(AppUserRepository.class, () -> mock(AppUserRepository.class))
                .withBean(AdminAuthorization.class, () -> mock(AdminAuthorization.class));
        context.run(result -> assertFalse(result.containsBean("passwordRecovery")));
        context.withPropertyValues("app.recovery.enabled=true", "app.recovery.base-url=https://app.example.invalid",
                        "app.recovery.smtp.host=smtp.example.invalid", "app.recovery.smtp.from=from@example.invalid")
                .run(result -> {
                    assertInstanceOf(SmtpRecoveryMailer.class, result.getBean(RecoveryMailer.class));
                    var worker = result.getBean(java.util.concurrent.ThreadPoolExecutor.class);
                    assertEquals(1, worker.getMaximumPoolSize());
                    assertEquals(32, worker.getQueue().remainingCapacity());
                });
    }

    private RecoveryLimits limits() {
        return new RecoveryLimits(clock, 1000, 10, 10, 10);
    }
}
