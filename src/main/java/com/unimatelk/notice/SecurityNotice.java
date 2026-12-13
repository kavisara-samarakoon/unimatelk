package com.unimatelk.notice;

import com.unimatelk.domain.AppUser;
import org.springframework.context.ApplicationEventPublisher;

import static com.unimatelk.notice.SecurityNotice.Template.*;

public record SecurityNotice(Template template, long account, String transition, String destination) {
    public enum Template {
        PASSWORD_CHANGED("Password changed", "Your UniMateLK password was changed."),
        PASSWORD_RESET("Password reset", "Your UniMateLK password was reset."),
        SESSIONS_REVOKED("Sessions signed out", "You signed out your UniMateLK sessions."),
        EMAIL_CHANGE_STARTED("Email change requested", "An email change was requested for your UniMateLK account."),
        EMAIL_CHANGE_PREVIOUS("Sign-in email changed", "Your UniMateLK sign-in email changed. Your previous sessions were signed out."),
        EMAIL_CHANGE_REPLACEMENT("Sign-in email confirmed", "Your UniMateLK sign-in email changed successfully."),
        ACCOUNT_CLOSED("Account closed", "Your UniMateLK account was permanently closed."),
        ACCOUNT_RESTRICTED("Account access restricted", "Access to your UniMateLK account was restricted."),
        ACCOUNT_RESTORED("Account access restored", "Access to your UniMateLK account was restored."),
        STAFF_KEY_REGISTERED("Staff authenticator registered", "An authenticator was registered for your UniMateLK staff account."),
        STAFF_KEY_REMOVED("Staff authenticator removed", "An authenticator was removed from your UniMateLK staff account."),
        STAFF_ROLE_CHANGED("Account role changed", "The role for your UniMateLK account was changed.");

        final String subject;
        final String body;

        Template(String subject, String body) {
            this.subject = subject;
            this.body = body + "\n\nIf you did not expect this, contact UniMateLK support.";
        }
    }

    public static void publish(ApplicationEventPublisher events, Template template, AppUser account) {
        if (events != null && account.isEmailVerified()) {
            events.publishEvent(new SecurityNotice(template, account.getId(),
                    Long.toString(account.getCredentialVersion()), account.getSignInEmail()));
        }
    }

    public static void status(ApplicationEventPublisher events, long account, long version,
                              String previous, String current, String verifiedAddress) {
        if (events == null || verifiedAddress == null || current.equals(previous)) return;
        Template template = switch (current) {
            case "ACTIVE" -> "BANNED".equals(previous) || "TEMP_BLOCKED".equals(previous) ? ACCOUNT_RESTORED : null;
            case "BANNED", "TEMP_BLOCKED" -> ACCOUNT_RESTRICTED;
            default -> null;
        };
        if (template != null) events.publishEvent(new SecurityNotice(template, account, Long.toString(version), verifiedAddress));
    }

    @Override public String toString() { return "Account security notice " + template; }
}
