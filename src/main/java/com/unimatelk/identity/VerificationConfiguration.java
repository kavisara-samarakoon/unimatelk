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

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
class VerificationConfiguration {
    @Bean(destroyMethod = "shutdownNow")
    ThreadPoolExecutor verificationExecutor(Environment env) {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(setting(env, "mail-queue", 32, 128)),
                Thread.ofPlatform().daemon().name("identity-verification").factory(),
                new ThreadPoolExecutor.AbortPolicy());
    }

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
        return (recipient, link) -> {
            boolean submissionStarted = false;
            try (var transport = session.getTransport("smtp")) {
                var message = new MimeMessage(session);
                message.setFrom(sender);
                message.setRecipient(Message.RecipientType.TO, new InternetAddress(recipient, true));
                message.setSubject("Verify your UniMateLK email", "UTF-8");
                message.setText("Open this link to verify your email address:\n\n" + link.toASCIIString()
                        + "\n\nIf you did not request this email, you can ignore it.", "UTF-8");
                message.saveChanges();
                transport.connect(host, port, username.isEmpty() ? null : username,
                        password.isEmpty() ? null : password);
                submissionStarted = true;
                transport.sendMessage(message, message.getAllRecipients());
            } catch (Exception failed) {
                if (!submissionStarted) throw new VerificationMailer.NeverSubmitted();
                throw failed;
            }
        };
    }

    static int setting(Environment env, String name, int fallback, int max) {
        int value = env.getProperty("app.identity." + name, Integer.class, fallback);
        if (value < 1 || value > max) throw new IllegalArgumentException("Invalid identity setting " + name);
        return value;
    }
}
