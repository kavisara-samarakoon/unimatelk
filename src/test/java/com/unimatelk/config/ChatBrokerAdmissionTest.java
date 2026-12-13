package com.unimatelk.config;

import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ExecutorSubscribableChannel;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.socket.WebSocketSession;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChatBrokerAdmissionTest {
    @Test
    void pinnedSpringFallsBackToCallerButTheGuardedChannelsDoNotDispatchRejectedData() throws Exception {
        var admission = new ChatBrokerAdmission(new MockEnvironment().withProperty("app.identity.broker-workers", "1")
                .withProperty("app.identity.broker-queue", "1"));
        var unblock = new CountDownLatch(1);
        var inboundStarted = new CountDownLatch(1);
        var outboundStarted = new CountDownLatch(1);
        try {
            admission.inbound.execute(() -> waitFor(unblock, inboundStarted));
            admission.outbound.execute(() -> waitFor(unblock, outboundStarted));
            assertTrue(inboundStarted.await(2, TimeUnit.SECONDS));
            assertTrue(outboundStarted.await(2, TimeUnit.SECONDS));
            admission.inbound.execute(() -> {});
            admission.outbound.execute(() -> {});

            var vanilla = new ExecutorSubscribableChannel(admission.inbound);
            var caller = new AtomicReference<Thread>();
            vanilla.subscribe(sent -> caller.set(Thread.currentThread()));
            vanilla.send(frame(StompCommand.CONNECT, "fixture-session", null));
            assertSame(Thread.currentThread(), caller.get());
            System.out.println("FU01 pinned Spring rejected-task sentinel executed on the submitting thread");

            var inbound = new ExecutorSubscribableChannel(admission.channel(true, ignored -> fail("Unexpected close")));
            var broker = mock(SimpleBrokerMessageHandler.class);
            inbound.subscribe(broker);
            try (var clients = Executors.newFixedThreadPool(4)) {
                var done = new CountDownLatch(12);
                var failures = new java.util.concurrent.ConcurrentLinkedQueue<Throwable>();
                for (int index = 0; index < 12; index++) {
                    clients.execute(() -> {
                        try {
                            assertThrows(MessageDeliveryException.class,
                                    () -> inbound.send(frame(StompCommand.CONNECT, "fixture-session", null)));
                        } catch (Throwable failure) {
                            failures.add(failure);
                        } finally {
                            done.countDown();
                        }
                    });
                }
                assertTrue(done.await(3, TimeUnit.SECONDS));
                assertTrue(failures.isEmpty(), failures.toString());
            }
            verifyNoInteractions(broker);
            var disconnect = frame(StompCommand.DISCONNECT, "fixture-session", null);
            assertTrue(inbound.send(disconnect));
            verify(broker).handleMessage(disconnect);

            var sentTo = new AtomicReference<String>();
            var deliveries = new ExecutorSubscribableChannel(admission.channel(false, sentTo::set));
            deliveries.subscribe(sent -> fail("Rejected outbound work ran"));
            assertTrue(deliveries.send(delivery("fixture-session")));
            assertEquals("fixture-session", sentTo.get());
            assertEquals(1, admission.inbound.getQueue().size());
            assertEquals(1, admission.outbound.getQueue().size());
            assertEquals(0, admission.active());
            System.out.println("FU01 both one-slot queues stayed full; 12 inbound rejects and outbound reconnect, disconnect ran inline");
        } finally {
            unblock.countDown();
            admission.stop();
        }
    }

    @Test
    void retainedAndPendingSubscriptionsShareAtomicCapsAndCleanup() throws Exception {
        var registry = new ChatSubscriptions(2, 3);
        var first = socket("first");
        var second = socket("second");
        registry.open(first);
        registry.open(second);
        var a = frame(StompCommand.SUBSCRIBE, "first", "one");
        reserve(registry, a);
        registry.registerSubscription(a);
        assertThrows(RuntimeException.class, () -> reserve(registry, frame(StompCommand.SUBSCRIBE, "first", "one")));
        try (var workers = Executors.newFixedThreadPool(2)) {
            var tasks = List.of(
                    workers.submit(() -> attempt(registry, frame(StompCommand.SUBSCRIBE, "first", "two"))),
                    workers.submit(() -> attempt(registry, frame(StompCommand.SUBSCRIBE, "first", "three"))));
            assertNotEquals(tasks.getFirst().get(2, TimeUnit.SECONDS), tasks.getLast().get(2, TimeUnit.SECONDS));
        }
        var b = frame(StompCommand.SUBSCRIBE, "second", "one");
        reserve(registry, b);
        assertThrows(RuntimeException.class, () -> reserve(registry, frame(StompCommand.SUBSCRIBE, "second", "two")));
        registry.cancel(b);
        assertEquals(2, registry.count());
        assertEquals(1, registry.findSubscriptions(delivery("ignored")).get("first").size());
        registry.unregisterSubscription(frame(StompCommand.UNSUBSCRIBE, "first", "one"));
        assertTrue(registry.findSubscriptions(delivery("ignored")).isEmpty());
        assertTrue(registry.retire(first));
        assertEquals(0, registry.count());
        assertThrows(RuntimeException.class, () -> reserve(registry, a));
        reserve(registry, b);
        registry.registerSubscription(b);
        registry.unregisterAllSubscriptions("second");
        assertTrue(registry.findSubscriptions(delivery("ignored")).isEmpty());
        assertEquals(0, registry.count());
    }

    @Test
    void authorizationPermitsRecoverAfterFailureAndPeakRemainsBounded() {
        var admission = new ChatBrokerAdmission(new MockEnvironment().withProperty("app.identity.broker-authorizers", "1"));
        try {
            assertTrue(admission.acquire());
            assertFalse(admission.acquire());
            assertThrows(IllegalStateException.class, () -> {
                try {
                    throw new IllegalStateException("Synthetic lookup failure");
                } finally {
                    admission.release();
                }
            });
            assertTrue(admission.acquire());
            assertEquals(1, admission.peak.get());
            admission.release();
            assertEquals(0, admission.active());
        } finally {
            admission.stop();
        }
    }

    private static boolean attempt(ChatSubscriptions registry, Message<?> message) {
        try {
            reserve(registry, message);
            return true;
        } catch (org.springframework.security.access.AccessDeniedException denied) {
            return false;
        }
    }

    private static void reserve(ChatSubscriptions registry, Message<?> message) {
        registry.reserve(message, SimpMessageHeaderAccessor.wrap(message));
    }

    private static WebSocketSession socket(String id) {
        var session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(id);
        return session;
    }

    private static Message<?> frame(StompCommand command, String session, String subscription) {
        var headers = StompHeaderAccessor.create(command);
        headers.setSessionId(session);
        if (subscription != null) {
            headers.setSubscriptionId(subscription);
            headers.setDestination("/topic/rooms/1");
        }
        return MessageBuilder.createMessage(new byte[0], headers.getMessageHeaders());
    }

    private static Message<?> delivery(String session) {
        var headers = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        headers.setDestination("/topic/rooms/1");
        headers.setSessionId(session);
        return MessageBuilder.createMessage(new byte[0], headers.getMessageHeaders());
    }

    private static void waitFor(CountDownLatch release, CountDownLatch started) {
        started.countDown();
        try {
            release.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
