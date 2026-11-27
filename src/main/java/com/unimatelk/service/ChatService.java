package com.unimatelk.service;

import com.unimatelk.api.ChatDtos;
import com.unimatelk.domain.*;
import com.unimatelk.repo.*;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Service
public class ChatService {

    private final ChatRoomRepository roomRepo;
    private final ChatMemberRepository memberRepo;
    private final MessageRepository messageRepo;
    private final BlockRepository blockRepo;
    private final UserPairLocks pairs;

    public ChatService(ChatRoomRepository roomRepo, ChatMemberRepository memberRepo, MessageRepository messageRepo, BlockRepository blockRepo, UserPairLocks pairs) {
        this.roomRepo = roomRepo;
        this.memberRepo = memberRepo;
        this.messageRepo = messageRepo;
        this.blockRepo = blockRepo;
        this.pairs = pairs;
    }

    /** The request transaction already holds both user locks and has checked eligibility. */
    @Transactional(propagation = Propagation.MANDATORY)
    public ChatRoom createRoomIfAbsent(AppUser a, AppUser b) {
        List<Long> common = memberRepo.lockCommonRoomId(a.getId(), b.getId());
        if (!common.isEmpty()) return roomRepo.getReferenceById(common.getFirst());

        ChatRoom room = new ChatRoom();
        room.setCreatedAt(Instant.now());
        ChatRoom savedRoom = roomRepo.save(room);

        ChatMember m1 = new ChatMember();
        m1.setRoom(savedRoom);
        m1.setUser(a);
        m1.setJoinedAt(Instant.now());
        memberRepo.save(m1);

        ChatMember m2 = new ChatMember();
        m2.setRoom(savedRoom);
        m2.setUser(b);
        m2.setJoinedAt(Instant.now());
        memberRepo.save(m2);

        return savedRoom;
    }

    public boolean canAccessRoom(Long roomId, Long userId) {
        return memberRepo.countAccessiblePeers(roomId, userId) == 1;
    }

    public List<ChatDtos.RoomCard> listRooms(AppUser me) {
        return roomRepo.findRoomsForUser(me).stream()
                .filter(r -> canAccessRoom(r.getId(), me.getId()))
                .map(r -> toRoomCard(me, r))
                .toList();
    }

    public Page<Message> listMessages(AppUser me, Long roomId, Pageable pageable) {
        if (!canAccessRoom(roomId, me.getId())) {
            throw new AccessDeniedException("Chat room is not accessible");
        }
        return messageRepo.findByRoomIdOrderByCreatedAtDescIdDesc(roomId, pageable);
    }

    @Transactional
    public Message sendText(AppUser sender, ChatRoom room, String content) {
        if (content == null || content.isBlank()) throw new IllegalArgumentException("Message is empty");

        String text = content.trim();
        if (text.codePointCount(0, text.length()) > 2000) {
            throw new IllegalArgumentException("Message must be at most 2000 characters");
        }
        AppUser lockedSender = requireCanSend(sender, room);

        Message m = new Message();
        m.setRoom(room);
        m.setSender(lockedSender);
        m.setType("TEXT");
        m.setContent(text);
        m.setCreatedAt(Instant.now());
        return messageRepo.save(m);
    }

    /** Hold the user pair through persistence so blocking and status changes serialize with sends. */
    public AppUser requireCanSend(AppUser sender, ChatRoom room) {
        if (!memberRepo.existsByRoomAndUser(room, sender)) {
            throw new AccessDeniedException("Not a member of this chat room");
        }
        List<ChatMember> members = memberRepo.findByRoom(room);
        if (members.size() != 2) throw new AccessDeniedException("Chat room is not accessible");
        AppUser peer = members.stream().map(ChatMember::getUser)
                .filter(user -> !user.getId().equals(sender.getId())).findFirst()
                .orElseThrow(() -> new AccessDeniedException("Chat room is not accessible"));
        long version = sender.getCredentialVersion();
        var pair = pairs.lock(sender.getId(), peer.getId());
        if (!pair.first().authorized(version) || !pair.second().active()) {
            throw new AccessDeniedException("Chat participant is not available");
        }
        if (!blockRepo.lockBetween(sender.getId(), peer.getId()).isEmpty()) {
            throw new IllegalArgumentException("Cannot send message (blocked)");
        }
        return pair.first().user();
    }

    public Message sendImage(AppUser sender, ChatRoom room, String attachmentUrl) {
        AppUser lockedSender = requireCanSend(sender, room);
        if (attachmentUrl == null || attachmentUrl.isBlank()) {
            throw new IllegalArgumentException("Attachment is empty");
        }

        Message m = new Message();
        m.setRoom(room);
        m.setSender(lockedSender);
        m.setType("IMAGE");
        m.setAttachmentUrl(attachmentUrl);
        m.setCreatedAt(Instant.now());
        return messageRepo.save(m);
    }

    public ChatRoom getRoomOrThrow(Long roomId) {
        return roomRepo.findById(roomId)
                .orElseThrow(() -> new IllegalArgumentException("Room not found"));
    }

    private ChatDtos.RoomCard toRoomCard(AppUser me, ChatRoom room) {
        List<ChatMember> members = memberRepo.findByRoom(room);
        AppUser other = members.stream()
                .map(ChatMember::getUser)
                .filter(u -> !u.getId().equals(me.getId()))
                .findFirst()
                .orElse(null);

        String otherName = other != null ? other.getName() : "Unknown";
        String otherPic = other != null ? other.getPictureUrl() : null;
        Long otherId = other != null ? other.getId() : null;

        var lastPage = messageRepo.findByRoomIdOrderByCreatedAtDescIdDesc(room.getId(), PageRequest.of(0, 1));
        String lastMsg = null;
        Instant lastAt = null;
        if (!lastPage.isEmpty()) {
            Message m = lastPage.getContent().get(0);
            lastAt = m.getCreatedAt();
            if ("IMAGE".equalsIgnoreCase(m.getType())) lastMsg = "[Image]";
            else lastMsg = m.getContent();
        }

        return new ChatDtos.RoomCard(room.getId(), otherId, otherName, otherPic, lastMsg, lastAt);
    }
}
