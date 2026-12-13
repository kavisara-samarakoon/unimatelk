package com.unimatelk.api;

import com.unimatelk.domain.ConnectionPurpose;

import java.time.Instant;

public class MatchRequestDtos {

    public record CreateRequest(String purpose) {
        public ConnectionPurpose requiredPurpose() {
            if ("ROOMMATE".equals(purpose)) return ConnectionPurpose.ROOMMATE;
            if ("SOCIAL".equals(purpose)) return ConnectionPurpose.SOCIAL;
            throw new IllegalArgumentException("Request purpose must be ROOMMATE or SOCIAL");
        }
    }

    public record RequestCard(
            Long id,
            Long fromUserId,
            String fromName,
            String fromPicture,
            Long toUserId,
            String toName,
            ConnectionPurpose purpose,
            String status,
            Instant createdAt,
            boolean roommateAcceptancePaused
    ) {}
}
