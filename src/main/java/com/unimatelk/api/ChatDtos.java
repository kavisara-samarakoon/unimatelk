package com.unimatelk.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;

public class ChatDtos {

    public record RoomCard(
            Long roomId,
            Long otherUserId,
            String otherName,
            String otherPicture,
            String lastMessage,
            Instant lastAt,
            long unreadCount,
            List<Long> recentUnreadMessageIds,
            boolean archived
    ) {
        public RoomCard(Long roomId, Long otherUserId, String otherName, String otherPicture,
                        String lastMessage, Instant lastAt, long unreadCount, List<Long> recentUnreadMessageIds) {
            this(roomId, otherUserId, otherName, otherPicture, lastMessage, lastAt, unreadCount, recentUnreadMessageIds, false);
        }
    }

    public record MessageDto(
            Long id,
            Long roomId,
            Long senderUserId,
            String senderName,
            String type,
            String content,
            String attachmentUrl,
            Instant createdAt
    ) {}

    public record SendMessage(String content) {}

    public record AcknowledgeRead(@NotNull @Size(min = 1, max = 100) List<@NotNull @Positive Long> messageIds) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MessagePage(
            java.util.List<MessageDto> items,
            int page,
            int size,
            long total,
            Long throughId,
            Long newerCount
    ) {}
}
