package org.bogomips.treasureInc.maestro.admin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.quarkus.redis.datasource.ReactiveRedisDataSource;
import io.quarkus.redis.datasource.pubsub.ReactivePubSubCommands;
import io.quarkus.redis.datasource.pubsub.ReactivePubSubCommands.ReactiveRedisSubscriber;
import io.smallrye.mutiny.Uni;
import io.smallrye.mutiny.subscription.UniEmitter;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Request-reply with the engine over Redis pub/sub, the envelope the API uses:
 * {@code {replyId, payload: {type, params}}} published on the request channel, answered with
 * {@code {replyId, payload: {status, message, payload}}} on the reply channel.
 * The reply channel is shared with the API, which ignores the replyIds it does not know.
 * One subscription to it serves every request, from the first one on: subscribing for each request lost the answer now
 * and then, when the requests follow each other closely (the pictures of the news, an import).
 */
@ApplicationScoped
class RedisEngine implements Engine {

    private static final Logger LOG = Logger.getLogger(RedisEngine.class);
    /** The redis client loses the confirmation of a subscription now and then: it is asked again after this. */
    private static final Duration SUBSCRIBE_TIMEOUT = Duration.ofSeconds(1);
    private static final int SUBSCRIBE_RETRIES = 4;
    static final String FORCE_SYNC = "forceSync";
    static final String SEND_GIFT = "sendGift";
    static final String GET_SETTINGS = "getSettings";
    static final String SET_MAINTENANCE = "setMaintenance";
    static final String SET_MIN_CLIENT_VERSION = "setMinClientVersion";
    static final String SET_TEST_CLIENT_VERSION = "setTestClientVersion";
    static final String LIST_EVENTS = "listEvents";
    static final String SAVE_EVENT = "saveEvent";
    static final String DELETE_EVENT = "deleteEvent";
    static final String LIST_PORTALS = "listPortals";
    static final String SAVE_PORTAL = "savePortal";
    static final String DELETE_PORTAL = "deletePortal";
    static final String LIST_GAME_CHARACTERS = "listGameCharacters";
    static final String SAVE_GAME_CHARACTER = "saveGameCharacter";
    static final String LIST_NEWS = "listNews";
    static final String SAVE_NEWS = "saveNews";
    static final String DELETE_NEWS = "deleteNews";
    static final String PUBLISH_NEWS = "publishNews";
    static final String UNPUBLISH_NEWS = "unpublishNews";
    static final String SAVE_NEWS_IMAGE = "saveNewsImage";
    static final String GET_NEWS_IMAGE = "getNewsImage";

    private final ReactivePubSubCommands<String> pubsub;
    private final ObjectMapper mapper;
    private final String requestChannel;
    private final String replyChannel;
    private final Duration syncTimeout;
    private final Duration giftTimeout;
    private final Duration settingsTimeout;
    /** The requests whose answer is awaited, by replyId. */
    private final Map<String, UniEmitter<? super JsonNode>> waiting = new ConcurrentHashMap<>();
    /** The subscription to the reply channel; null before the first request and once it is lost. */
    private Uni<ReactiveRedisSubscriber> subscription;

    RedisEngine(ReactiveRedisDataSource redis, ObjectMapper mapper,
                @ConfigProperty(name = "maestro.engine.channels.requests", defaultValue = "message-log") String requestChannel,
                @ConfigProperty(name = "maestro.engine.channels.replies", defaultValue = "message-log-res") String replyChannel,
                @ConfigProperty(name = "maestro.engine.sync-timeout", defaultValue = "30s") Duration syncTimeout,
                @ConfigProperty(name = "maestro.engine.gift-timeout", defaultValue = "30s") Duration giftTimeout,
                @ConfigProperty(name = "maestro.engine.settings-timeout", defaultValue = "10s") Duration settingsTimeout) {
        this.pubsub = redis.pubsub(String.class);
        this.mapper = mapper;
        this.requestChannel = requestChannel;
        this.replyChannel = replyChannel;
        this.syncTimeout = syncTimeout;
        this.giftTimeout = giftTimeout;
        this.settingsTimeout = settingsTimeout;
    }

    @Override
    public Uni<SyncReport> forceSync() {
        return request(FORCE_SYNC, mapper.createObjectNode(), syncTimeout).map(reply -> {
            JsonNode body = reply.path("payload");
            return new SyncReport(body.path("startedAt").asText(), body.path("durationMs").asLong(),
                    body.path("syncedUsers").asInt(), body.path("errors").asInt());
        });
    }

    @Override
    public Uni<GiftReport> sendGift(GiftRequest gift) {
        return request(SEND_GIFT, mapper.valueToTree(gift), giftTimeout).map(reply -> {
            JsonNode body = reply.path("payload");
            return new GiftReport(body.path("batch").asText(), body.path("sent").asInt());
        });
    }

    @Override
    public Uni<GameSettings> getSettings() {
        return request(GET_SETTINGS, mapper.createObjectNode(), settingsTimeout).map(this::settings);
    }

    @Override
    public Uni<GameSettings> setMaintenance(GameSettings.MaintenanceRequest maintenance) {
        return request(SET_MAINTENANCE, mapper.valueToTree(maintenance), settingsTimeout).map(this::settings);
    }

    @Override
    public Uni<GameSettings> setMinClientVersion(String version) {
        return request(SET_MIN_CLIENT_VERSION, mapper.createObjectNode().put("version", version), settingsTimeout)
                .map(this::settings);
    }

    @Override
    public Uni<GameSettings> setTestClientVersion(String version) {
        return request(SET_TEST_CLIENT_VERSION, mapper.createObjectNode().put("version", version), settingsTimeout)
                .map(this::settings);
    }

    @Override
    public Uni<JsonNode> listEvents() {
        return request(LIST_EVENTS, mapper.createObjectNode(), settingsTimeout).map(reply -> reply.path("payload"));
    }

    @Override
    public Uni<JsonNode> saveEvent(JsonNode event) {
        return request(SAVE_EVENT, event, settingsTimeout).map(reply -> reply.path("payload"));
    }

    @Override
    public Uni<JsonNode> deleteEvent(String code) {
        return request(DELETE_EVENT, mapper.createObjectNode().put("code", code), settingsTimeout)
                .map(reply -> reply.path("payload"));
    }

    @Override
    public Uni<JsonNode> listPortals() {
        return request(LIST_PORTALS, mapper.createObjectNode(), settingsTimeout).map(reply -> reply.path("payload"));
    }

    @Override
    public Uni<JsonNode> savePortal(JsonNode portal) {
        return request(SAVE_PORTAL, portal, settingsTimeout).map(reply -> reply.path("payload"));
    }

    @Override
    public Uni<JsonNode> deletePortal(String code) {
        return request(DELETE_PORTAL, mapper.createObjectNode().put("code", code), settingsTimeout)
                .map(reply -> reply.path("payload"));
    }

    @Override
    public Uni<JsonNode> listGameCharacters() {
        return request(LIST_GAME_CHARACTERS, mapper.createObjectNode(), settingsTimeout)
                .map(reply -> reply.path("payload"));
    }

    @Override
    public Uni<JsonNode> saveGameCharacter(JsonNode character) {
        return request(SAVE_GAME_CHARACTER, character, settingsTimeout).map(reply -> reply.path("payload"));
    }

    @Override
    public Uni<JsonNode> listNews() {
        return request(LIST_NEWS, mapper.createObjectNode(), settingsTimeout).map(reply -> reply.path("payload"));
    }

    @Override
    public Uni<JsonNode> saveNews(JsonNode article) {
        return request(SAVE_NEWS, article, settingsTimeout).map(reply -> reply.path("payload"));
    }

    @Override
    public Uni<JsonNode> deleteNews(String code) {
        return request(DELETE_NEWS, mapper.createObjectNode().put("code", code), settingsTimeout)
                .map(reply -> reply.path("payload"));
    }

    @Override
    public Uni<JsonNode> publishNews(String code, int position) {
        return request(PUBLISH_NEWS, mapper.createObjectNode().put("code", code).put("position", position), settingsTimeout)
                .map(reply -> reply.path("payload"));
    }

    @Override
    public Uni<JsonNode> unpublishNews(String code) {
        return request(UNPUBLISH_NEWS, mapper.createObjectNode().put("code", code), settingsTimeout)
                .map(reply -> reply.path("payload"));
    }

    @Override
    public Uni<JsonNode> saveNewsImage(JsonNode image) {
        return request(SAVE_NEWS_IMAGE, image, settingsTimeout).map(reply -> reply.path("payload"));
    }

    @Override
    public Uni<JsonNode> getNewsImage(String id) {
        return request(GET_NEWS_IMAGE, mapper.createObjectNode().put("id", id), settingsTimeout)
                .map(reply -> reply.path("payload"));
    }

    private GameSettings settings(JsonNode reply) {
        JsonNode body = reply.path("payload");
        JsonNode m = body.path("maintenance");
        return new GameSettings(new GameSettings.Maintenance(m.path("enabled").asBoolean(), m.path("active").asBoolean(),
                text(m, "reason"), text(m, "reasonEn"), text(m, "reasonPt"), text(m, "start"), text(m, "end")),
                body.path("minClientVersion").asText("0"), text(body, "testClientVersion"), text(body, "updatedAt"));
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }

    /**
     * The reply body ({status, message, payload}); fails unless its status is 2xx, with {@link RejectedException}
     * for a 4xx.
     */
    Uni<JsonNode> request(String type, JsonNode params, Duration timeout) {
        String replyId = "maestro-" + UUID.randomUUID();
        ObjectNode envelope = mapper.createObjectNode().put("replyId", replyId);
        envelope.putObject("payload").put("type", type).set("params", params);
        AtomicReference<Uni<ReactiveRedisSubscriber>> used = new AtomicReference<>();
        return Uni.createFrom().<JsonNode>emitter(emitter -> {
                    waiting.put(replyId, emitter);
                    emitter.onTermination(() -> waiting.remove(replyId));
                    // subscribed before publishing, so the reply cannot be missed
                    Uni<ReactiveRedisSubscriber> current = subscription();
                    used.set(current);
                    current.subscribe().with(s -> {
                        LOG.infof("event=engine_request_sent type=%s replyId=%s", type, replyId);
                        pubsub.publish(requestChannel, envelope.toString())
                                .subscribe().with(v -> { }, emitter::fail);
                    }, t -> {
                        lost(current);
                        emitter.fail(t);
                    });
                })
                .ifNoItem().after(timeout).failWith(() -> {
                    // the engine is down, or the subscription is dead without saying so: the next request takes a new one
                    replace(used.get());
                    return new TimeoutException(type, timeout);
                })
                .flatMap(body -> {
                    int status = body.path("status").asInt(500);
                    if (status < 200 || status >= 300) {
                        String message = body.hasNonNull("message") ? body.get("message").asText()
                                : body.path("error").asText("engine error");
                        return Uni.createFrom().failure(status >= 400 && status < 500
                                ? new RejectedException(message) : new FailureException(message));
                    }
                    return Uni.createFrom().item(body);
                });
    }

    private void onReply(String message) {
        JsonNode reply = parse(message);
        UniEmitter<? super JsonNode> emitter = reply == null ? null : waiting.remove(reply.path("replyId").asText());
        if (emitter != null) {
            emitter.complete(reply.path("payload"));
        }
    }

    private synchronized Uni<ReactiveRedisSubscriber> subscription() {
        if (subscription == null) {
            subscription = Uni.createFrom()
                    .deferred(() -> pubsub.subscribe(replyChannel, this::onReply, () -> lost(null), t -> lost(null)))
                    .ifNoItem().after(SUBSCRIBE_TIMEOUT).fail()
                    .onFailure().retry().atMost(SUBSCRIBE_RETRIES)
                    .memoize().indefinitely();
        }
        return subscription;
    }

    /** The subscription ended or failed (null: the current one): the next request subscribes again. */
    private synchronized void lost(Uni<ReactiveRedisSubscriber> which) {
        if (which == null || which == subscription) {
            subscription = null;
        }
    }

    /** Leaves the subscription, which stays until the requests under way are over: they may still be answered on it. */
    private synchronized void replace(Uni<ReactiveRedisSubscriber> old) {
        if (old != null && old == subscription) {
            subscription = null;
            old.onItem().delayIt().by(syncTimeout.compareTo(giftTimeout) > 0 ? syncTimeout : giftTimeout)
                    .subscribe().with(RedisEngine::unsubscribe, t -> { });
        }
    }

    private JsonNode parse(String message) {
        try {
            return mapper.readTree(message);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private static void unsubscribe(ReactiveRedisSubscriber subscriber) {
        if (subscriber != null) {
            subscriber.unsubscribe().subscribe().with(v -> { },
                    t -> LOG.warnf("event=engine_unsubscribe_failed reason=%s", t.toString()));
        }
    }
}
