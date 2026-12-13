package com.unimatelk.recovery;

import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import java.net.URI;
import java.util.Properties;

public final class SmtpRecoveryMailer implements RecoveryMailer {
    private final Session session;
    private final InternetAddress sender;
    private final String username;
    private final String password;

    SmtpRecoveryMailer(String host, int port, String from, String username, String password) {
        if (host.isBlank() || port < 1 || port > 65535 || username.isEmpty() != password.isEmpty()) {
            throw new IllegalArgumentException("Invalid password recovery SMTP configuration.");
        }
        try {
            sender = new InternetAddress(from, true);
            sender.validate();
            if (!from.equals(sender.getAddress())) throw new IllegalArgumentException();
        } catch (Exception invalid) {
            throw new IllegalArgumentException("Invalid password recovery sender.");
        }
        this.username = username;
        this.password = password;
        session = Session.getInstance(smtpProperties(host, port, !username.isEmpty()));
    }

    public static Properties smtpProperties(String host, int port, boolean authenticate) {
        var properties = new Properties();
        properties.setProperty("mail.transport.protocol", "smtp");
        properties.setProperty("mail.smtp.host", host);
        properties.setProperty("mail.smtp.port", Integer.toString(port));
        properties.setProperty("mail.smtp.auth", Boolean.toString(authenticate));
        properties.setProperty("mail.smtp.starttls.enable", "true");
        properties.setProperty("mail.smtp.starttls.required", "true");
        properties.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        properties.setProperty("mail.smtp.connectiontimeout", "5000");
        properties.setProperty("mail.smtp.timeout", "5000");
        properties.setProperty("mail.smtp.writetimeout", "5000");
        return properties;
    }

    @Override
    public void send(String recipient, URI resetLink) throws Exception {
        var message = new MimeMessage(session);
        message.setFrom(sender);
        message.setRecipient(Message.RecipientType.TO, new InternetAddress(recipient, true));
        message.setSubject("Reset your UniMateLK password", "UTF-8");
        message.setText("Use this link to reset your password:\n\n" + resetLink.toASCIIString()
                + "\n\nIf you did not request a reset, ignore this email.", "UTF-8");
        if (username.isEmpty()) Transport.send(message);
        else Transport.send(message, username, password);
    }
}
