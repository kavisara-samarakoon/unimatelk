package com.unimatelk.identity;

import com.unimatelk.recovery.SmtpRecoveryMailer;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.net.URI;
import java.time.Clock;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
@EnableScheduling
class VerificationConfiguration {
    @Bean(destroyMethod = "shutdownNow")
    ThreadPoolExecutor verificationExecutor(Environment env) {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(setting(env, "mail-queue", 32, 128)),
                Thread.ofPlatform().daemon().name("identity-verification").factory(),
                new ThreadPoolExecutor.AbortPolicy());
    }

    @Bean(destroyMethod = "shutdownNow")
    ThreadPoolExecutor emailChangeExecutor(Environment env) {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(setting(env, "email-change-mail-queue", 32, 128)),
                Thread.ofPlatform().daemon().name("identity-email-change").factory(), new ThreadPoolExecutor.AbortPolicy());
    }

    @Bean(destroyMethod = "shutdownNow")
    ThreadPoolExecutor accountDeletionExecutor(Environment env) {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(setting(env, "deletion-mail-queue", 16, 64)),
                Thread.ofPlatform().daemon().name("identity-deletion").factory(), new ThreadPoolExecutor.AbortPolicy());
    }

    @Bean
    Clock accountDeletionClock() { return Clock.systemUTC(); }

    @Bean
    @ConditionalOnMissingBean(VerificationMailer.class)
    VerificationMailer verificationMailer(Environment env) {
        String host = env.getProperty("app.identity.smtp.host", "");
        int port = env.getProperty("app.identity.smtp.port", Integer.class, 587);
        String username = env.getProperty("app.identity.smtp.username", "");
        String password = env.getProperty("app.identity.smtp.password", "");
        String from = env.getProperty("app.identity.smtp.from", "");
        if (host.isBlank() || port < 1 || port > 65535 || username.isEmpty() != password.isEmpty()) {
            throw new IllegalArgumentException("Invalid identity SMTP configuration");
        }
        InternetAddress sender;
        try {
            sender = new InternetAddress(from, true);
            sender.validate();
            if (!from.equals(sender.getAddress())) throw new IllegalArgumentException();
        } catch (Exception invalid) {
            throw new IllegalArgumentException("Invalid identity SMTP sender");
        }
        var session = Session.getInstance(SmtpRecoveryMailer.smtpProperties(host, port, !username.isEmpty()));
        return new VerificationMailer() {
            @Override public void send(String recipient, URI link) throws Exception {
                submit(recipient, "Verify your UniMateLK email", "Open this link to verify your email address:\n\n"
                        + link.toASCIIString() + "\n\nIf you did not request this email, you can ignore it.");
            }

            @Override public void sendEmailChangeLink(String recipient, URI link) throws Exception {
                submit(recipient, "Confirm your UniMateLK email change", "Open this link to confirm your email change:\n\n"
                        + link.toASCIIString() + "\n\nSign in with your current email and enter your current password to confirm."
                        + " Your current email stays active until confirmation. If you did not request this change, ignore this email.");
            }

            @Override public void sendEmailChangeNotice(String recipient) throws Exception {
                submit(recipient, "Your UniMateLK sign-in email changed", "The sign-in email for your UniMateLK account was changed."
                        + " UniMateLK signed out your previous sessions. If you did not make this change, contact UniMateLK support.");
            }

            @Override public void sendDeletionLink(String recipient, URI link) throws Exception {
                submit(recipient, "Confirm permanent UniMateLK account deletion",
                        "Open this link in the browser where you requested deletion:\n\n" + link.toASCIIString()
                        + "\n\nThe link expires in 10 minutes. Opening it does not delete your account."
                        + " If you did not request deletion, ignore this email.");
            }

            private void submit(String recipient, String subject, String body) throws Exception {
                boolean submissionStarted = false;
                try (var transport = session.getTransport("smtp")) {
                    var message = new MimeMessage(session);
                    message.setFrom(sender);
                    message.setRecipient(Message.RecipientType.TO, new InternetAddress(recipient, true));
                    message.setSubject(subject, "UTF-8");
                    message.setText(body, "UTF-8");
                    message.saveChanges();
                    transport.connect(host, port, username.isEmpty() ? null : username,
                            password.isEmpty() ? null : password);
                    submissionStarted = true;
                    transport.sendMessage(message, message.getAllRecipients());
                } catch (Exception failed) {
                    if (!submissionStarted) throw new VerificationMailer.NeverSubmitted();
                    throw failed;
                }
            }
        };
    }

    static int setting(Environment env, String name, int fallback, int max) {
        int value = env.getProperty("app.identity." + name, Integer.class, fallback);
        if (value < 1 || value > max) throw new IllegalArgumentException("Invalid identity setting " + name);
        return value;
    }
}
