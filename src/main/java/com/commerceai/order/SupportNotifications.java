package com.commerceai.order;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

@Component
@Profile("redis-session")
class SupportNotifications {
    private static final Logger log = LoggerFactory.getLogger(SupportNotifications.class);
    private static final long CONNECTION_MS = Duration.ofMinutes(5).toMillis();
    private final ConcurrentHashMap<String, Set<Connection>> connections = new ConcurrentHashMap<>();
    private final StringRedisTemplate redis;
    private final String channel;

    SupportNotifications(StringRedisTemplate redis, @Value("${spring.session.data.redis.namespace}") String namespace) {
        this.redis = redis;
        this.channel = namespace + ":support-notifications";
    }

    SseEmitter open(SupportService.Viewer audience, BooleanSupplier authorized) {
        String key = key(audience);
        var emitter = new SseEmitter(CONNECTION_MS);
        var connection = new Connection(emitter, authorized);
        Runnable remove = () -> remove(key, connection);
        emitter.onCompletion(remove);
        emitter.onTimeout(remove);
        emitter.onError(error -> remove.run());
        connections.compute(key, (ignored, current) -> {
            if (current == null) current = ConcurrentHashMap.newKeySet();
            current.add(connection);
            return current;
        });
        send(key, connection, SseEmitter.event().comment("connected").reconnectTime(1000), false);
        return emitter;
    }

    @TransactionalEventListener
    void publish(SupportChanged change) {
        // Transactional event listeners run after the unread cache's afterCommit callback.
        try {
            redis.convertAndSend(channel, key(change.audience()));
        } catch (DataAccessException error) {
            log.warn("Support refresh notification could not be published", error);
        }
    }

    void deliver(String key) {
        var viewers = connections.get(key);
        if (viewers != null) viewers.forEach(connection ->
                send(key, connection, SseEmitter.event().name("support-change").data("refresh"), true));
    }

    @Scheduled(fixedDelay = 20000)
    void keepAlive() {
        connections.forEach((key, viewers) -> viewers.forEach(connection ->
                send(key, connection, SseEmitter.event().comment("heartbeat"), true)));
    }

    private void send(String key, Connection connection, SseEmitter.SseEventBuilder event, boolean checkAccess) {
        try {
            if (checkAccess && !connection.authorized().getAsBoolean()) {
                remove(key, connection);
                connection.emitter().complete();
                return;
            }
            connection.emitter().send(event);
        } catch (IOException | IllegalStateException error) {
            // The servlet container completes broken connections through the emitter callbacks.
            remove(key, connection);
        } catch (DataAccessException error) {
            remove(key, connection);
            connection.emitter().complete();
            log.debug("Could not revalidate a support stream session", error);
        }
    }

    private void remove(String key, Connection connection) {
        connections.computeIfPresent(key, (ignored, current) -> {
            current.remove(connection);
            return current.isEmpty() ? null : current;
        });
    }

    private static String key(SupportService.Viewer audience) {
        return audience.sender() + ":" + audience.owner();
    }

    private record Connection(SseEmitter emitter, BooleanSupplier authorized) {}

    record SupportChanged(SupportService.Viewer audience) {}

    @Configuration(proxyBeanMethods = false)
    @Profile("redis-session")
    @EnableScheduling
    static class RedisSubscriber {
        @Bean
        RedisMessageListenerContainer supportRedisListener(RedisConnectionFactory factory, SupportNotifications notifications) {
            var listener = new RedisMessageListenerContainer();
            listener.setConnectionFactory(factory);
            listener.addMessageListener((message, pattern) ->
                    notifications.deliver(new String(message.getBody(), StandardCharsets.UTF_8)),
                    new ChannelTopic(notifications.channel));
            return listener;
        }
    }
}
