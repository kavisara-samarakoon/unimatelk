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
    public List<ChatDtos.RoomCard> rooms(Authentication auth) {
        AppUser me = current.requireUser(auth);
        return chatService.listRooms(me);
    }

    /** Day 9: History */
    @GetMapping("/rooms/{roomId}/messages")
    public ChatDtos.MessagePage messages(
            Authentication auth,
            @PathVariable Long roomId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "30") int size
    ) {
        AppUser me = current.requireUser(auth);
        if (page < 0) page = 0;
        if (size <= 0 || size > 100) size = 30;

        Page<Message> p = chatService.listMessages(me, roomId, PageRequest.of(page, size));
        List<ChatDtos.MessageDto> items = p.getContent().stream().map(this::toDto).toList();
        return new ChatDtos.MessagePage(items, page, size, p.getTotalElements());
    }

    @PostMapping("/rooms/{roomId}/messages")
    @ResponseStatus(HttpStatus.CREATED)
    public ChatDtos.MessageDto sendText(Authentication auth, @PathVariable Long roomId,
                                       @RequestBody ChatDtos.SendMessage body) {
        AppUser sender = current.requireUser(auth);
        if (!chatService.canAccessRoom(roomId, sender.getId())) {
            throw new AccessDeniedException("Chat room is not accessible");
        }
        Message saved = chatService.sendText(sender, chatService.getRoomOrThrow(roomId), body.content());
        // The service transaction has committed before notification or the sender response.
        ChatDtos.MessageDto dto = toDto(saved);
        try {
            messaging.convertAndSend("/topic/rooms/" + roomId, dto);
        } catch (MessagingException ex) {
            log.warn("Could not publish committed chat message {}", dto.id());
        }
        return dto;
    }

    @PostMapping("/rooms/{roomId}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void acknowledgeRead(Authentication auth, @PathVariable Long roomId,
                                @Valid @RequestBody ChatDtos.AcknowledgeRead body) {
        chatService.acknowledgeRead(current.requireUser(auth), roomId, Set.copyOf(body.messageIds()));
    }

    /** Day 10: Upload image + broadcast as IMAGE message */
    @PostMapping("/rooms/{roomId}/image")
    public ChatDtos.MessageDto uploadImage(
            Authentication auth,
            @PathVariable Long roomId,
            @RequestParam("file") MultipartFile file
    ) {
        // The service completes its transaction before returning; broadcast errors must retain the image.
        ChatDtos.MessageDto dto = uploads.upload(auth, roomId, file);
        messaging.convertAndSend("/topic/rooms/" + roomId, dto);
        return dto;
    }

    private ChatDtos.MessageDto toDto(Message m) {
        return new ChatDtos.MessageDto(
                m.getId(),
                m.getRoom().getId(),
                m.getSender().getId(),
                m.getSender().getName(),
                m.getType(),
                m.getContent(),
                m.getAttachmentUrl(),
                m.getCreatedAt()
        );
    }
}
