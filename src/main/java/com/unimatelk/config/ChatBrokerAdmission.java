package com.unimatelk.config;

import com.unimatelk.identity.IdentityRollout;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.core.task.TaskExecutor;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.annotation.support.SimpAnnotationMethodMessageHandler;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.support.MessageHandlingRunnable;
import org.springframework.stereotype.Component;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

@Component
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
final class ChatBrokerAdmission {
    final ChatSubscriptions subscriptions;
    final ThreadPoolExecutor inbound;
    final ThreadPoolExecutor outbound;
    final int authorizationLimit;
    final AtomicInteger peak = new AtomicInteger();
    private final AtomicInteger active = new AtomicInteger();
    private final Semaphore authorizations;

    ChatBrokerAdmission(Environment environment) {
        authorizationLimit = setting(environment, "broker-authorizers", 4, 16);
        authorizations = new Semaphore(authorizationLimit);
        subscriptions = new ChatSubscriptions(setting(environment, "subscriptions-per-session", 8, 32),
                setting(environment, "subscriptions-total", 1024, 8192));
        int workers = setting(environment, "broker-workers", 4, 16);
        int queue = setting(environment, "broker-queue", 128, 512);
        inbound = executor("chat-inbound-", workers, queue);
        outbound = executor("chat-outbound-", workers, queue);
    }

    private static ThreadPoolExecutor executor(String name, int workers, int queue) {
        return new ThreadPoolExecutor(workers, workers, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(queue),
                Thread.ofPlatform().daemon().name(name, 1).factory());
    }

    TaskExecutor channel(boolean incoming, Consumer<String> closeOverloaded) {
        var pool = incoming ? inbound : outbound;
        return task -> {
            var dispatch = (MessageHandlingRunnable) task;
            var headers = dispatch.getMessage().getHeaders();
            var type = SimpMessageHeaderAccessor.getMessageType(headers);
            if (incoming && (type == SimpMessageType.DISCONNECT || type == SimpMessageType.UNSUBSCRIBE)) {
                task.run();
                return;
            }
            // The validated inbound routes target exactly one handler. A rejected SEND must never be partially dispatched.
            if (incoming && type == SimpMessageType.MESSAGE
                    && !(dispatch.getMessageHandler() instanceof SimpAnnotationMethodMessageHandler)) return;
            if (incoming && type != SimpMessageType.MESSAGE
                    && !(dispatch.getMessageHandler() instanceof SimpleBrokerMessageHandler)) return;
            try {
                pool.execute(task);
            } catch (RejectedExecutionException full) {
                if (incoming) throw new MessageDeliveryException("Chat broker is busy");
                // A persisted message may miss live delivery. Force this recipient to reconcile on reconnect.
                closeOverloaded.accept(SimpMessageHeaderAccessor.getSessionId(headers));
            }
        };
    }

    boolean acquire() {
        if (!authorizations.tryAcquire()) return false;
        peak.accumulateAndGet(active.incrementAndGet(), Math::max);
        return true;
    }

    void release() {
        active.decrementAndGet();
        authorizations.release();
    }

    int active() { return active.get(); }

    private static int setting(Environment env, String key, int fallback, int max) {
        int value = env.getProperty("app.identity." + key, Integer.class, fallback);
        if (value < 1 || value > max) throw new IllegalArgumentException("Invalid chat admission limit " + key);
        return value;
    }

    @PreDestroy
    void stop() {
        inbound.shutdownNow();
        outbound.shutdownNow();
    }
}
