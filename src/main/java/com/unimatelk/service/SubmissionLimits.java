package com.unimatelk.service;

import com.unimatelk.recovery.RecoveryLimits;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;

@Component
class SubmissionLimits {
    private final RecoveryLimits requests;
    private final RecoveryLimits reports;

    SubmissionLimits(@Value("${app.abuse.requests-per-window:20}") int requestBudget,
                     @Value("${app.abuse.request-window-seconds:600}") int requestWindow,
                     @Value("${app.abuse.reports-per-window:8}") int reportBudget,
                     @Value("${app.abuse.report-window-seconds:3600}") int reportWindow) {
        requests = limits(requestBudget, requestWindow);
        reports = limits(reportBudget, reportWindow);
    }

    void request(long actor) { admit(requests, actor); }
    void report(long actor) { admit(reports, actor); }

    private static RecoveryLimits limits(int accountBudget, int seconds) {
        if (accountBudget < 1 || accountBudget > 10_000 || seconds < 1 || seconds > 86_400) {
            throw new IllegalArgumentException("Invalid submission limit");
        }
        return new RecoveryLimits(Clock.systemUTC(), Duration.ofSeconds(seconds).toMillis(), 10_000,
                10_000, 1, accountBudget);
    }

    private static void admit(RecoveryLimits limit, long actor) {
        if (!limit.admit("workspace", null, actor)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Submission limit reached. Try again later.");
        }
    }
}
