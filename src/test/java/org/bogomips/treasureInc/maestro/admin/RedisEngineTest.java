package org.bogomips.treasureInc.maestro.admin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.redis.datasource.ReactiveRedisDataSource;
import io.quarkus.redis.datasource.pubsub.ReactivePubSubCommands;
import io.quarkus.redis.datasource.pubsub.ReactivePubSubCommands.ReactiveRedisSubscriber;
import io.smallrye.mutiny.Uni;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** The request-reply over a pub/sub in memory: one subscription for all the requests, taken again once it is lost. */
class RedisEngineTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Duration SHORT = Duration.ofMillis(200);

    private final List<Consumer<String>> subscribers = new ArrayList<>();
    private final List<Runnable> ends = new ArrayList<>();
    private boolean answering = true;
    private boolean failing;
    private int unconfirmed;

    private final RedisEngine engine = new RedisEngine(redis(), MAPPER, "requests", "replies", SHORT, SHORT, SHORT);

    @SuppressWarnings("unchecked")
    private ReactiveRedisDataSource redis() {
        Object pubsub = Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ReactivePubSubCommands.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "subscribe" -> {
                        if (failing) {
                            yield Uni.createFrom().failure(new IllegalStateException("no redis"));
                        }
                        if (unconfirmed-- > 0) {
                            yield Uni.createFrom().nothing();
                        }
                        subscribers.add((Consumer<String>) args[1]);
                        ends.add((Runnable) args[2]);
                        yield Uni.createFrom().item((ReactiveRedisSubscriber) Proxy.newProxyInstance(
                                getClass().getClassLoader(), new Class<?>[]{ReactiveRedisSubscriber.class},
                                (p, m, a) -> Uni.createFrom().voidItem()));
                    }
                    case "publish" -> {
                        if (answering) {
                            JsonNode request = MAPPER.readTree((String) args[1]);
                            String type = request.path("payload").path("type").asText();
                            // an answer meant for the API, then the one expected
                            reply("api-1", "other");
                            reply(request.path("replyId").asText(), type);
                        }
                        yield Uni.createFrom().voidItem();
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return (ReactiveRedisDataSource) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ReactiveRedisDataSource.class}, (proxy, method, args) -> pubsub);
    }

    private void reply(String replyId, String payload) {
        subscribers.get(subscribers.size() - 1).accept(
                "{\"replyId\":\"" + replyId + "\",\"payload\":{\"status\":200,\"payload\":\"" + payload + "\"}}");
    }

    @Test
    void everyRequestIsAnsweredOnOneSubscription() {
        for (int i = 0; i < 50; i++) {
            assertEquals("listNews", engine.listNews().await().indefinitely().asText());
            assertEquals("listEvents", engine.listEvents().await().indefinitely().asText());
        }
        assertEquals(1, subscribers.size());
    }

    @Test
    void aLostSubscriptionIsTakenAgain() {
        engine.listNews().await().indefinitely();
        ends.get(0).run();
        assertEquals("listNews", engine.listNews().await().indefinitely().asText());
        assertEquals(2, subscribers.size());
    }

    @Test
    void aSilentSubscriptionIsReplacedAfterTheTimeout() {
        answering = false;
        assertThrows(Engine.TimeoutException.class, () -> engine.listNews().await().indefinitely());
        answering = true;
        assertEquals("listNews", engine.listNews().await().indefinitely().asText());
        assertEquals(2, subscribers.size());
    }

    @Test
    void anUnconfirmedSubscriptionIsAskedAgain() {
        unconfirmed = 2;
        RedisEngine patient = new RedisEngine(redis(), MAPPER, "requests", "replies", SHORT, SHORT, Duration.ofSeconds(10));
        assertEquals("listNews", patient.listNews().await().indefinitely().asText());
        assertEquals(1, subscribers.size());
    }

    @Test
    void aFailedSubscriptionIsNotKept() {
        failing = true;
        assertThrows(IllegalStateException.class, () -> engine.listNews().await().indefinitely());
        failing = false;
        assertEquals("listNews", engine.listNews().await().indefinitely().asText());
    }
}
