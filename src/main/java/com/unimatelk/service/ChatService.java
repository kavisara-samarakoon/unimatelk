package com.unimatelk.service;

import com.unimatelk.api.ChatDtos;
import com.unimatelk.domain.*;
import com.unimatelk.repo.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.Set;

@Service
public class ChatService {
    private static final Logger LOG = LoggerFactory.getLogger(ChatService.class);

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

    /** Signals a committed change without putting content, portraits or sender identity on the inbox topic. */
    public void signalRoomInbox(SimpMessagingTemplate broker, long roomId, Long messageId) {
        ChatDtos.InboxSignal signal = messageId == null ? new ChatDtos.InboxSignal("INBOX_CHANGED", null, null)
                : new ChatDtos.InboxSignal("INBOX_MESSAGE", roomId, messageId);
        try {
            for (ChatMember member : memberRepo.findByRoomId(roomId)) {
                signalInbox(broker, member.getUser().getId(), signal);
            }
        } catch (RuntimeException failure) {
            LOG.warn("Could not reconcile chat inbox notifications for room {}", roomId);
        }
    }

    public void refreshPeerInboxes(SimpMessagingTemplate broker, long first, long second) {
        var signal = new ChatDtos.InboxSignal("INBOX_CHANGED", null, null);
        signalInbox(broker, first, signal);
        signalInbox(broker, second, signal);
    }

    public void invalidateAccountInbox(SimpMessagingTemplate broker, long account) {
        signalInbox(broker, account, new ChatDtos.InboxSignal("INBOX_CHANGED", null, null));
    }

    public void refreshAccountInbox(SimpMessagingTemplate broker, long account) {
        signalInbox(broker, account, new ChatDtos.InboxSignal("INBOX_REFRESH", null, null));
    }

    private void signalInbox(SimpMessagingTemplate broker, long account, ChatDtos.InboxSignal signal) {
        try {
            broker.convertAndSend("/topic/chat-inbox/" + account, signal);
        } catch (RuntimeException failure) {
            LOG.warn("Could not publish chat inbox notification");
        }
    }

    public boolean canAccessRoom(Long roomId, Long userId) {
        return memberRepo.countAccessiblePeers(roomId, userId) == 1;
    }

    public boolean canReadHistory(Long roomId, Long userId) {
        return canAccessRoom(roomId, userId) || memberRepo.countArchivedPeers(roomId, userId) == 1;
    }

    public boolean lockLiveRooms(List<Long> roomIds) {
        return roomIds.isEmpty() || roomRepo.shareLiveRooms(roomIds).size() == roomIds.size();
    }

    public List<ChatDtos.RoomCard> listRooms(AppUser me) {
        return roomRepo.findRoomsForUser(me).stream()
                .filter(r -> canReadHistory(r.getId(), me.getId()))
                .map(r -> toRoomCard(me, r))
                .toList();
    }

    public long messageRevision(Long roomId, Long viewerId) {
        return memberRepo.messageRevision(roomId, viewerId);
    }

    public Page<Message> listMessages(AppUser me, Long roomId, Pageable pageable) {
        requireHistoryAccess(me, roomId);
        return messageRepo.visibleHistory(roomId, me.getId(), Long.MAX_VALUE, pageable);
    }

    public record HistoryWindow(Page<Message> page, long throughId, long newerCount) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public HistoryWindow listMessagesInWindow(AppUser me, Long roomId, Pageable pageable, long afterId, Long throughId) {
        requireHistoryAccess(me, roomId);
        // Both text and image writers lock the same user pair before allocating
        // a MySQL ID and hold those locks until commit. A later commit in this
        // room cannot appear underneath the captured ID, regardless of its timestamp.
        long ceiling = throughId == null ? Math.max(afterId, messageRepo.latestVisibleId(roomId, me.getId())) : throughId;
        var page = messageRepo.visibleHistory(roomId, me.getId(), ceiling, pageable);
        long newerCount = afterId == 0 ? page.getTotalElements()
                : messageRepo.countVisibleInWindow(roomId, me.getId(), afterId, ceiling);
        return new HistoryWindow(page, ceiling, newerCount);
    }

    public void requireHistoryAccess(AppUser me, Long roomId) {
        if (!canReadHistory(roomId, me.getId())) {
            throw new AccessDeniedException("Chat room is not accessible");
        }
    }

    public List<ChatDtos.MessageDto> describeHistory(AppUser viewer, Long roomId, List<Message> page) {
        Set<Long> originals = page.stream().map(Message::getReplyToMessageId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, Message> quotes = originals.isEmpty() ? Map.of()
                : messageRepo.findVisibleOriginals(roomId, viewer.getId(), originals).stream()
                        .collect(Collectors.toMap(Message::getId, Function.identity()));
        return page.stream().map(m -> describe(m, quotes.getOrDefault(
                m.getReplyToMessageId() == null ? 0L : m.getReplyToMessageId(), null))).toList();
    }

    public ChatDtos.MessageDto findOriginal(AppUser viewer, Long roomId, Long id) {
        requireHistoryAccess(viewer, roomId);
        return messageRepo.findVisibleOriginals(roomId, viewer.getId(), Set.of(id)).stream()
                .findFirst().map(m -> describe(m, null))
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "Original message unavailable"));
    }

    public boolean canDeliverMessage(long roomId, long userId, long messageId) {
        return messageRepo.countVisibleOriginal(roomId, userId, messageId) == 1;
    }

    // Shared live frames carry the reply identity only. History constructs viewer-specific quotes.
    public static ChatDtos.MessageDto describe(Message m, Message original) {
        boolean archived = m.getRoom().isArchived();
        boolean deletedSender = archived && "DELETED".equals(m.getSender().getStatus());
        String attachment = archived && "IMAGE".equals(m.getType()) && m.getAttachmentUrl() != null
                ? "/uploads/chat-history/" + m.getRoom().getId() + "/" + m.getId() : m.getAttachmentUrl();
        ChatDtos.Quote quote = original == null ? null : new ChatDtos.Quote(
                archived && "DELETED".equals(original.getSender().getStatus())
                        ? "Deleted account" : original.getSender().getName(),
                "IMAGE".equals(original.getType()) ? "Image attachment" : excerpt(original.getContent()));
        return new ChatDtos.MessageDto(m.getId(), m.getRoom().getId(),
                deletedSender ? null : m.getSender().getId(), deletedSender ? "Deleted account" : m.getSender().getName(),
                m.getType(), m.getContent(), attachment, m.getCreatedAt(), m.getReplyToMessageId(), quote);
    }

    private static String excerpt(String text) {
        if (text == null) return "";
        int characters = text.codePointCount(0, text.length());
        return characters <= 160 ? text : text.substring(0, text.offsetByCodePoints(0, 160)) + "…";
    }

    @Transactional
    public boolean setConversationMute(AppUser me, Long roomId, boolean muted) {
        long memberId = lockHistoryMember(me, roomId);
        if (!lockLiveRooms(List.of(roomId))) {
            throw new AccessDeniedException("Chat room is not accessible");
        }
        return memberRepo.updateMute(memberId, muted) == 1;
    }

    @Transactional
    public void acknowledgeRead(AppUser me, Long roomId, Set<Long> messageIds) {
        long memberId = lockHistoryMember(me, roomId);
        if (messageRepo.countByRoomIdAndSenderIdNotAndIdIn(roomId, me.getId(), messageIds) != messageIds.size()) {
            throw new IllegalArgumentException("Read acknowledgement must reference incoming messages in this room");
        }
        memberRepo.recordRead(memberId, messageIds);
    }

    long lockHistoryMember(AppUser me, Long roomId) {
        List<ChatMember> members = memberRepo.findByRoomId(roomId);
        if (members.size() != 2) throw new AccessDeniedException("Chat room is not accessible");
        ChatMember member = members.stream().filter(candidate -> me.getId().equals(candidate.getUser().getId()))
                .findFirst().orElseThrow(() -> new AccessDeniedException("Chat room is not accessible"));
        long peerId = members.stream().filter(candidate -> candidate != member).findFirst().orElseThrow().getUser().getId();
        var pair = pairs.lock(me.getId(), peerId);
        if (!pair.first().authorized(me)
                || (!pair.second().active() && memberRepo.countArchivedPeers(roomId, me.getId()) != 1)) {
            throw new AccessDeniedException("Chat room is not accessible");
        }
        if (!blockRepo.lockBetween(me.getId(), peerId).isEmpty()) {
            throw new AccessDeniedException("Chat room is not accessible");
        }
        return member.getId();
    }

    @Transactional
    public Message sendText(AppUser sender, ChatRoom room, String content) {
        return sendText(sender, room, content, null);
    }

    @Transactional
    public Message sendText(AppUser sender, ChatRoom room, String content, Long replyTo) {
        if (content == null || content.isBlank()) throw new IllegalArgumentException("Message is empty");

        String text = content.trim();
        if (text.codePointCount(0, text.length()) > 2000) {
            throw new IllegalArgumentException("Message must be at most 2000 characters");
        }
        AppUser lockedSender = requireCanSend(sender, room);
        validateReply(room.getId(), sender.getId(), replyTo);

        Message m = new Message();
        m.setRoom(room);
        m.setSender(lockedSender);
        m.setType("TEXT");
        m.setContent(text);
        m.setReplyToMessageId(replyTo);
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
        var pair = lockActivePair(sender, peer.getId());
        if (!blockRepo.lockBetween(sender.getId(), peer.getId()).isEmpty()) {
            throw new IllegalArgumentException("Cannot send message (blocked)");
        }
        return pair.first().user();
    }

    private UserPairLocks.Pair lockActivePair(AppUser actor, long peerId) {
        var pair = pairs.lock(actor.getId(), peerId);
        if (!pair.first().authorized(actor) || !pair.second().active()) {
            throw new AccessDeniedException("Chat participant is not available");
        }
        return pair;
    }

    public Message sendImage(AppUser sender, ChatRoom room, String attachmentUrl, Long replyTo) {
        AppUser lockedSender = requireCanSend(sender, room);
        validateReply(room.getId(), sender.getId(), replyTo);
        if (attachmentUrl == null || attachmentUrl.isBlank()) {
            throw new IllegalArgumentException("Attachment is empty");
        }

        Message m = new Message();
        m.setRoom(room);
        m.setSender(lockedSender);
        m.setType("IMAGE");
        m.setAttachmentUrl(attachmentUrl);
        m.setReplyToMessageId(replyTo);
        return messageRepo.save(m);
    }

    private void validateReply(Long roomId, Long userId, Long replyTo) {
        if (replyTo == null) return;
        // The same participant locks serialize hide, delete and send. A locking message read also
        // avoids validating against an older MySQL snapshot captured before those locks.
        var target = messageRepo.lockInRoom(roomId, replyTo);
        if (target.isEmpty() || target.get().isDeleted() || messageRepo.lockHide(replyTo, userId).isPresent()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT, "Original message unavailable");
        }
    }

    public ChatRoom getRoomOrThrow(Long roomId) {
        return roomRepo.findById(roomId)
                .orElseThrow(() -> new IllegalArgumentException("Room not found"));
    }

    private ChatDtos.RoomCard toRoomCard(AppUser me, ChatRoom room) {
        boolean archived = room.isArchived();
        // Archived history must not load or disclose the former peer's profile.
        var peer = archived ? null : memberRepo.findRoomPeer(room, me.getId()).orElse(null);
        String otherName = archived ? "Deleted account" : peer != null ? peer.getName() : "Unknown";
        String otherPic = peer == null ? null : peer.getPicture();
        Long otherId = peer == null ? null : peer.getUserId();

        var lastPage = messageRepo.visibleHistory(room.getId(), me.getId(), Long.MAX_VALUE, PageRequest.of(0, 1));
        String lastMsg = null;
        Instant lastAt = null;
        if (!lastPage.isEmpty()) {
            Message m = lastPage.getContent().get(0);
            lastAt = m.getCreatedAt();
            if ("IMAGE".equalsIgnoreCase(m.getType())) lastMsg = "[Image]";
            else lastMsg = m.isDeleted() ? "Message deleted" : m.getContent();
        }

        // The count and the bounded set of exact identities must describe the same snapshot.
        var unread = memberRepo.findRecentUnread(room.getId(), me.getId());
        return new ChatDtos.RoomCard(room.getId(), otherId, otherName, otherPic, lastMsg, lastAt,
                unread.isEmpty() ? 0 : unread.getFirst().getUnreadCount(),
                unread.stream().map(ChatMemberRepository.UnreadMessage::getMessageId).toList(), archived,
                memberRepo.messageRevision(room.getId(), me.getId()), !archived && memberRepo.isMuted(room.getId(), me.getId()));
    }
}
