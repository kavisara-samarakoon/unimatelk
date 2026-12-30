package com.unimatelk.api;

import com.unimatelk.service.ChatMessageDeletion;
import com.unimatelk.service.ChatService;
import com.unimatelk.service.CurrentUserService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/chat/rooms/{roomId}/messages/{messageId}")
public class ChatMessageActionsController {
    private static final Logger LOG = LoggerFactory.getLogger(ChatMessageActionsController.class);
    private final CurrentUserService current;
    private final ChatService chat;
    private final ChatMessageDeletion deletion;
    private final SimpMessagingTemplate broker;

    ChatMessageActionsController(CurrentUserService current, ChatService chat,
                                 ChatMessageDeletion deletion, SimpMessagingTemplate broker) {
        this.current = current;
        this.chat = chat;
        this.deletion = deletion;
        this.broker = broker;
    }

    @GetMapping
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ChatDtos.MessageDto original(Authentication auth, @PathVariable Long roomId, @PathVariable Long messageId) {
        return chat.findOriginal(current.requireUser(auth), roomId, messageId);
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(Authentication auth, @PathVariable Long roomId, @PathVariable Long messageId,
                       @RequestParam boolean everyone) {
        var actor = current.requireUser(auth);
        deletion.delete(actor, roomId, messageId, everyone);
        if (!everyone) {
            // A private hide must not signal the peer or clear the peer's notifications.
            chat.invalidateAccountInbox(broker, actor.getId());
            return;
        }
        try {
            // No actor, message ID, scope or original content in the room-wide signal.
            // Each client reconciles only its own inbox revision.
            broker.convertAndSend("/topic/rooms/" + roomId, new ChatDtos.HistoryChanged(roomId, "HISTORY_CHANGED"));
        } catch (MessagingException failure) {
            LOG.warn("Chat history notification could not be published");
        } finally {
            chat.signalRoomInbox(broker, roomId, null);
        }
    }
}
