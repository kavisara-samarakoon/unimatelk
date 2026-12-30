package com.unimatelk.api;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.ChatRoom;
import com.unimatelk.domain.Message;
import com.unimatelk.service.ChatService;
import com.unimatelk.service.CurrentUserService;
import com.unimatelk.service.SafetyService.ChatVisibilityChanged;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.event.TransactionalEventListener;

import java.security.Principal;

@Controller
public class ChatWsController {

    private final ChatService chatService;
    private final CurrentUserService current;
    private final SimpMessagingTemplate messaging;

    public ChatWsController(ChatService chatService, CurrentUserService current, SimpMessagingTemplate messaging) {
        this.chatService = chatService;
        this.current = current;
        this.messaging = messaging;
    }

    /**
     * Day 9: Send text messages over WebSocket.
     * Client sends to: /app/chat.send/{roomId}
     */
    @MessageMapping("/chat.send/{roomId}")
    public void send(
            @DestinationVariable Long roomId,
            ChatDtos.SendMessage payload,
            Principal principal
    ) {
        AppUser sender = current.requireExistingActiveSessionUser(principal);
        ChatRoom room = chatService.getRoomOrThrow(roomId);
        Message msg = chatService.sendText(sender, room, payload != null ? payload.content() : null,
                payload != null ? payload.replyToMessageId() : null);
        ChatDtos.MessageDto dto = ChatService.describe(msg, null);

        try {
            messaging.convertAndSend("/topic/rooms/" + roomId, dto);
        } finally {
            chatService.signalRoomInbox(messaging, roomId, dto.id());
        }
    }

    @TransactionalEventListener
    void refreshAfterBlockChange(ChatVisibilityChanged change) {
        chatService.refreshPeerInboxes(messaging, change.actorId(), change.peerId());
    }
}
