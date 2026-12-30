package com.unimatelk.api;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Message;
import com.unimatelk.service.ChatService;
import com.unimatelk.service.CurrentUserService;
import com.unimatelk.service.ChatImageUploadService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.MessagingException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Set;

@RestController
@RequestMapping("/api/chat")
public class ChatRestController {
    private static final Logger log = LoggerFactory.getLogger(ChatRestController.class);

    private final CurrentUserService current;
    private final ChatService chatService;
    private final ChatImageUploadService uploads;
    private final SimpMessagingTemplate messaging;

    public ChatRestController(CurrentUserService current, ChatService chatService, ChatImageUploadService uploads, SimpMessagingTemplate messaging) {
        this.current = current;
        this.chatService = chatService;
        this.uploads = uploads;
        this.messaging = messaging;
    }

    /** Day 9: Inbox */
    @GetMapping("/rooms")
    @Transactional(readOnly = true)
    public List<ChatDtos.RoomCard> rooms(Authentication auth) {
        AppUser me = current.requireUser(auth);
        return chatService.listRooms(me);
    }

    @PutMapping("/rooms/{roomId}/mute")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void mute(Authentication auth, @PathVariable Long roomId, @Valid @RequestBody ChatDtos.ConversationMute body) {
        AppUser me = current.requireUser(auth);
        if (chatService.setConversationMute(me, roomId, body.muted())) {
            chatService.refreshAccountInbox(messaging, me.getId());
        }
    }

    /** Day 9: History */
    @GetMapping("/rooms/{roomId}/messages")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ChatDtos.MessagePage messages(
            Authentication auth,
            @PathVariable Long roomId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "30") int size,
            @RequestParam(required = false) Long afterId,
            @RequestParam(required = false) Long throughId
    ) {
        AppUser me = current.requireUser(auth);
        if (page < 0) page = 0;
        if (size <= 0 || size > 100) size = 30;

        if ((afterId != null && afterId < 0) || (throughId != null && (afterId == null || throughId < afterId))) {
            throw new IllegalArgumentException("Invalid chat history window");
        }
        var pageable = PageRequest.of(page, size);
        var window = afterId == null ? null : chatService.listMessagesInWindow(me, roomId, pageable, afterId, throughId);
        Page<Message> p = window == null ? chatService.listMessages(me, roomId, pageable) : window.page();
        List<ChatDtos.MessageDto> items = chatService.describeHistory(me, roomId, p.getContent());
        return new ChatDtos.MessagePage(items, page, size, p.getTotalElements(),
                window == null ? null : window.throughId(), window == null ? null : window.newerCount(), chatService.messageRevision(roomId, me.getId()));
    }

    @PostMapping("/rooms/{roomId}/messages")
    @ResponseStatus(HttpStatus.CREATED)
    public ChatDtos.MessageDto sendText(Authentication auth, @PathVariable Long roomId,
                                       @RequestBody ChatDtos.SendMessage body) {
        AppUser sender = current.requireUser(auth);
        if (!chatService.canAccessRoom(roomId, sender.getId())) {
            throw new AccessDeniedException("Chat room is not accessible");
        }
        Message saved = chatService.sendText(sender, chatService.getRoomOrThrow(roomId), body.content(), body.replyToMessageId());
        // The service transaction has committed before notification or the sender response.
        ChatDtos.MessageDto dto = ChatService.describe(saved, null);
        try {
            messaging.convertAndSend("/topic/rooms/" + roomId, dto);
        } catch (MessagingException ex) {
            log.warn("Could not publish committed chat message {}", dto.id());
        }
        chatService.signalRoomInbox(messaging, roomId, dto.id());
        return dto;
    }

    @PostMapping("/rooms/{roomId}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void acknowledgeRead(Authentication auth, @PathVariable Long roomId,
                                @Valid @RequestBody ChatDtos.AcknowledgeRead body) {
        AppUser me = current.requireUser(auth);
        chatService.acknowledgeRead(me, roomId, Set.copyOf(body.messageIds()));
        chatService.refreshAccountInbox(messaging, me.getId());
    }

    /** Day 10: Upload image + broadcast as IMAGE message */
    @PostMapping("/rooms/{roomId}/image")
    public ChatDtos.MessageDto uploadImage(
            Authentication auth,
            @PathVariable Long roomId,
            @RequestParam("file") MultipartFile file,
            @RequestParam(required = false) Long replyToMessageId
    ) {
        // The service completes its transaction before returning; broadcast errors must retain the image.
        ChatDtos.MessageDto dto = uploads.upload(auth, roomId, file, replyToMessageId);
        try {
            messaging.convertAndSend("/topic/rooms/" + roomId, dto);
        } finally {
            chatService.signalRoomInbox(messaging, roomId, dto.id());
        }
        return dto;
    }

}
