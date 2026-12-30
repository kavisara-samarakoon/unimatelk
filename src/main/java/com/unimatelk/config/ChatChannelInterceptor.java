package com.unimatelk.config;

import com.unimatelk.service.ChatService;
import com.unimatelk.service.CurrentUserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ExecutorChannelInterceptor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

@Component
public class ChatChannelInterceptor implements ExecutorChannelInterceptor {
    private static final Pattern ROOM_SUBSCRIPTION = Pattern.compile("/topic/rooms/([1-9][0-9]{0,18})");
    private static final Pattern TEXT_SEND = Pattern.compile("/app/chat\\.send/([1-9][0-9]{0,18})");

    private final ChatService chatService;
    private final CurrentUserService current;
    private ChatBrokerAdmission admission;
    private ChatOutboundAuthorization outbound;

    public ChatChannelInterceptor(ChatService chatService, CurrentUserService current) {
        this.chatService = chatService;
        this.current = current;
    }

    @Autowired(required = false)
    void admission(ChatBrokerAdmission admission, ChatOutboundAuthorization outbound) {
        this.admission = admission;
        this.outbound = outbound;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        boolean admitted = false;
        try {
            // STOMP wrapping rewrites native destinations and can hide duplicate headers.
            var accessor = SimpMessageHeaderAccessor.wrap(message);
            StompCommand command = StompHeaderAccessor.getCommand(message.getHeaders());
            if (command == null) {
                if (accessor.getMessageType() == SimpMessageType.HEARTBEAT) return message;
                throw denied();
            }
            if (admission != null && protectedCommand(command)) {
                requireSession(accessor);
                if (!admission.subscriptions.open(accessor.getSessionId())) throw denied();
                if (command == StompCommand.SUBSCRIBE) admission.subscriptions.reserve(message, accessor);
                admitted = admission.acquire();
                if (!admitted) throw denied();
            }
            switch (command) {
                case CONNECT, STOMP -> {
                    requireSession(accessor);
                    current.requireExistingActiveSessionUser(accessor.getUser());
                    requireSession(accessor);
                }
                // Cleanup must work even after account deactivation or a failed/anonymous connection.
                case DISCONNECT, UNSUBSCRIBE -> { return message; }
                case SUBSCRIBE, SEND -> {
                    String destination = accessor.getDestination();
                    if (destination == null) throw denied();
                    var nativeDestinations = accessor.getNativeHeader(StompHeaderAccessor.STOMP_DESTINATION_HEADER);
                    if (nativeDestinations != null && (nativeDestinations.size() != 1
                            || !destination.equals(nativeDestinations.getFirst()))) throw denied();
                    requireSession(accessor);
                    var user = current.requireExistingActiveSessionUser(accessor.getUser());
                    if (!allowed(command, destination, user.getId())) throw denied();
                    requireSession(accessor);
                }
                // No client access to /queue, /user, arbitrary /app paths or server-only commands.
                default -> throw denied();
            }
            return message;
        } catch (RuntimeException rejected) {
            if (admission != null) admission.subscriptions.cancel(message);
            // Missing/malformed headers, overflow and lookup failures all fail closed with one public error.
            throw denied();
        } finally {
            if (admitted) admission.release();
        }
    }

    @Override
    public void afterSendCompletion(Message<?> message, MessageChannel channel, boolean sent, Exception failure) {
        if (admission != null && (!sent || failure != null)) admission.subscriptions.cancel(message);
    }

    @Override
    public Message<?> beforeHandle(Message<?> message, MessageChannel channel, MessageHandler handler) {
        var command = StompHeaderAccessor.getCommand(message.getHeaders());
        if (!protectedCommand(command)) return message;
        boolean acquired = admission == null || admission.acquire();
        boolean handled = false;
        try {
            if (acquired) {
                var accessor = SimpMessageHeaderAccessor.wrap(message);
                requireSession(accessor);
                if (admission != null && !admission.subscriptions.open(accessor.getSessionId())) return null;
                var user = current.requireExistingActiveSessionUser(accessor.getUser());
                if ((command == StompCommand.SEND || command == StompCommand.SUBSCRIBE)
                        && !allowed(command, accessor.getDestination(), user.getId())) return null;
                requireSession(accessor);
                handled = true;
                return message;
            }
            return null;
        } catch (RuntimeException revoked) {
            return null; // Do not handle protected operations queued before session or account revocation.
        } finally {
            if (admission != null && !handled) {
                if (acquired) admission.release();
                admission.subscriptions.cancel(message);
                outbound.overloaded(SimpMessageHeaderAccessor.getSessionId(message.getHeaders()));
            }
        }
    }

    @Override
    public void afterMessageHandled(Message<?> message, MessageChannel channel, MessageHandler handler, Exception failure) {
        var command = StompHeaderAccessor.getCommand(message.getHeaders());
        if (!protectedCommand(command)) return;
        try {
            if (failure == null && command == StompCommand.SUBSCRIBE && handler instanceof SimpleBrokerMessageHandler broker) {
                confirmRegistration(message, broker);
            } else if (failure != null && admission != null) {
                admission.subscriptions.cancel(message);
                outbound.overloaded(SimpMessageHeaderAccessor.getSessionId(message.getHeaders()));
            }
        } catch (RuntimeException unavailable) {
            if (admission != null) outbound.overloaded(SimpMessageHeaderAccessor.getSessionId(message.getHeaders()));
        } finally {
            if (admission != null) admission.release();
        }
    }

    // The simple broker has no native SUBSCRIBE receipt. A reservation or an inbound
    // channel event can precede registration, so check the broker's actual routing table.
    private void confirmRegistration(Message<?> message, SimpleBrokerMessageHandler broker) {
        var headers = SimpMessageHeaderAccessor.wrap(message);
        var receipts = headers.getNativeHeader("receipt");
        String id = headers.getSubscriptionId();
        String session = headers.getSessionId();
        if (receipts == null || receipts.size() != 1 || id == null || !id.equals(receipts.getFirst())) return;
        String destination = headers.getDestination();
        String prefix = receiptPrefix(destination);
        if (prefix == null || !id.startsWith(prefix) || !id.substring(prefix.length()).matches("[1-9][0-9]{0,15}")) return;
        requireSession(headers);
        var user = current.requireExistingActiveSessionUser(headers.getUser());
        if (!allowed(StompCommand.SUBSCRIBE, destination, user.getId())) throw denied();
        var probe = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        probe.setDestination(headers.getDestination());
        var routes = broker.getSubscriptionRegistry().findSubscriptions(
                MessageBuilder.createMessage(new byte[0], probe.getMessageHeaders()));
        var registered = routes.get(session);
        if (registered == null || !registered.contains(id)) return;
        requireSession(headers);
        var receipt = StompHeaderAccessor.create(StompCommand.RECEIPT);
        receipt.setSessionId(session);
        receipt.setReceiptId(id);
        broker.getClientOutboundChannel().send(MessageBuilder.createMessage(new byte[0], receipt.getMessageHeaders()));
    }

    private boolean allowed(StompCommand command, String destination, long userId) {
        if (destination == null) return false;
        if (command == StompCommand.SUBSCRIBE) {
            Long account = ChatInboxChannel.account(destination);
            if (account != null) return account == userId;
        }
        var route = (command == StompCommand.SUBSCRIBE ? ROOM_SUBSCRIPTION : TEXT_SEND).matcher(destination);
        return route.matches() && chatService.canAccessRoom(Long.parseLong(route.group(1)), userId);
    }

    private static String receiptPrefix(String destination) {
        if (destination == null) return null;
        Long account = ChatInboxChannel.account(destination);
        if (account != null) return "inbox-" + account + "-";
        var room = ROOM_SUBSCRIPTION.matcher(destination);
        return room.matches() ? "room-" + room.group(1) + "-" : null;
    }

    private static boolean protectedCommand(StompCommand command) {
        return command == StompCommand.CONNECT || command == StompCommand.STOMP
                || command == StompCommand.SEND || command == StompCommand.SUBSCRIBE;
    }

    private static void requireSession(SimpMessageHeaderAccessor accessor) {
        if (!ChatHttpSessionBinding.active(accessor.getSessionAttributes(), accessor.getUser())) throw denied();
    }

    private static AccessDeniedException denied() {
        return new AccessDeniedException("Chat operation denied");
    }
}
