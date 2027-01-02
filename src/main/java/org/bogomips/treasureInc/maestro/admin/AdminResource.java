package org.bogomips.treasureInc.maestro.admin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.smallrye.health.SmallRyeHealthReporter;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.PathParam;
import io.smallrye.mutiny.Uni;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.Map;

/** Production administration. Like every endpoint, protected by the X-API-KEY header (see ApiFilter). */
@Path("/admin")
@Produces(MediaType.APPLICATION_JSON)
public class AdminResource {

    private static final Logger LOG = Logger.getLogger(AdminResource.class);

    private final StatusService status;
    private final Engine engine;
    private final SmallRyeHealthReporter health;
    private final ConfigTransfer config;
    private final ArenaReports arena;

    public AdminResource(StatusService status, Engine engine, SmallRyeHealthReporter health, ConfigTransfer config,
                         ArenaReports arena) {
        this.status = status;
        this.engine = engine;
        this.health = health;
        this.config = config;
        this.arena = arena;
    }

    /**
     * The SmallRye health report behind the API key: /q/health only lives on the management port,
     * which is not exposed outside the pod. 503 when a check is DOWN, like /q/health.
     */
    @GET
    @Path("/health")
    public Uni<Response> health() {
        return health.getHealthAsync().map(report -> Response
                .status(report.isDown() ? Response.Status.SERVICE_UNAVAILABLE : Response.Status.OK)
                .type(MediaType.APPLICATION_JSON)
                .entity(report.getPayload().toString())
                .build());
    }

    @GET
    @Path("/status")
    public Uni<StatusReport> status() {
        return status.status();
    }

    /**
     * How the arena is doing: its last weeks (closed or not, prizes sent), who plays, whom they fight and how balanced
     * it is. week: any day (2026-12-28) of the week whose fights are told, the one under way by default; 400 when it is
     * not a date. See {@link ArenaReport}.
     */
    @GET
    @Path("/arena")
    public Uni<Response> arena(@QueryParam("week") String week) {
        LocalDate day;
        try {
            day = week == null || week.isBlank() ? null : LocalDate.parse(week);
        } catch (DateTimeParseException e) {
            return Uni.createFrom().item(error(Response.Status.BAD_REQUEST, "week is a date, like 2026-12-28"));
        }
        return arena.report(day, Instant.now()).map(report -> Response.ok(report).build());
    }

    /** Has the engine write every pending Redis session to PostgreSQL now (it owns that logic and the locks). */
    @POST
    @Path("/sync")
    public Uni<SyncReport> sync() {
        LOG.info("event=forced_sync_requested");
        return engine.forceSync()
                .invoke(r -> LOG.infof("event=forced_sync_done users=%d errors=%d durationMs=%d",
                        r.syncedUsers(), r.errors(), r.durationMs()));
    }

    /**
     * Puts a gift in the gift box of the players (all of them, or those of {@code players}); the engine checks the
     * gift and writes one row per player in the database.
     */
    @POST
    @Path("/gifts")
    @Consumes(MediaType.APPLICATION_JSON)
    public Uni<Response> sendGift(GiftRequest gift) {
        if (gift == null) {
            return Uni.createFrom().item(error(Response.Status.BAD_REQUEST,
                    "A gift is required: {title, reward, players, expiresInDays}"));
        }
        LOG.infof("event=gift_send_requested title=\"%s\"", gift.title());
        return engine.sendGift(gift)
                .invoke(r -> LOG.infof("event=gift_sent batch=%s sent=%d", r.batch(), r.sent()))
                .map(r -> Response.ok(r).build());
    }

    /** The settings of the game: maintenance and oldest version of the Unity client allowed to log in. */
    @GET
    @Path("/settings")
    public Uni<GameSettings> settings() {
        return engine.getSettings();
    }

    /**
     * Switches the maintenance on or off: {enabled, reason, reasonEn and reasonPt (optional, English and
     * Portuguese), start, end}. While it is under way the API and the engine refuse the requests of the game (503 with the reason); the administration requests are still served.
     */
    @PUT
    @Path("/settings/maintenance")
    @Consumes(MediaType.APPLICATION_JSON)
    public Uni<Response> setMaintenance(GameSettings.MaintenanceRequest maintenance) {
        if (maintenance == null || maintenance.enabled() == null) {
            return Uni.createFrom().item(error(Response.Status.BAD_REQUEST,
                    "A maintenance is required: {enabled, reason, reasonEn, reasonPt, start, end}"));
        }
        LOG.infof("event=maintenance_requested enabled=%s reason=\"%s\" start=%s end=%s", maintenance.enabled(),
                maintenance.reason(), maintenance.start(), maintenance.end());
        return engine.setMaintenance(maintenance)
                .invoke(s -> LOG.infof("event=maintenance_set enabled=%s active=%s",
                        s.maintenance().enabled(), s.maintenance().active()))
                .map(s -> Response.ok(s).build());
    }

    /** Sets the oldest version of the Unity client allowed to log in: {version}, e.g. "0.22" ("0": any). */
    @PUT
    @Path("/settings/min-client-version")
    @Consumes(MediaType.APPLICATION_JSON)
    public Uni<Response> setMinClientVersion(GameSettings.VersionRequest request) {
        if (request == null || request.version() == null || request.version().isBlank()) {
            return Uni.createFrom().item(error(Response.Status.BAD_REQUEST, "A version is required: {version}"));
        }
        LOG.infof("event=min_client_version_requested version=%s", request.version());
        return engine.setMinClientVersion(request.version().strip()).map(s -> Response.ok(s).build());
    }

    /**
     * Sets the version of the Unity client under internal test on the Play Store: {version}, "" for none. This client
     * plays on the DEV server: to be emptied before the same build is promoted. The engine refuses (400) a version that
     * is not newer than the oldest one allowed.
     */
    @PUT
    @Path("/settings/test-client-version")
    @Consumes(MediaType.APPLICATION_JSON)
    public Uni<Response> setTestClientVersion(GameSettings.VersionRequest request) {
        if (request == null || request.version() == null) {
            return Uni.createFrom().item(error(Response.Status.BAD_REQUEST,
                    "A version is required: {version} (empty: no version under test)"));
        }
        LOG.infof("event=test_client_version_requested version=%s", request.version());
        return engine.setTestClientVersion(request.version().strip()).map(s -> Response.ok(s).build());
    }

    /**
     * Every event, open or not: {events: [{code, name, nameEn, namePt, description, descriptionEn,
     * descriptionPt, image, level, biome, floors, kind, partySize, boss, rewards: {gems, money, items, minRarity}, maxPerDay, start, end, enabled, open, sortOrder,
     * updatedAt}]}.
     */
    @GET
    @Path("/events")
    public Uni<JsonNode> events() {
        return engine.listEvents();
    }

    /**
     * Creates the event of this code, or replaces it: {name, nameEn, namePt, description, descriptionEn, descriptionPt,
     * image, level (1 easy to 3 hard), biome (where its expedition happens, whatever its level: mine by default, garden or lac), floors (1 to 10),
     * kind (expedition by default, or raid: a party of partySize different characters, 3 by default, fights the boss,
     * fulbubulg by default, in one fight), rewards: {gems, money, items, minRarity (the chest also holds one item of at
     * least this rarity when the end is reached; null: none)}, maxPerDay (0: no limit, 1 by default), start, end
     * (ISO-8601, null: not limited), enabled, sortOrder}. The engine checks the values. Every engine instance knows it
     * within engine.events.refresh. 400 with what is wrong.
     */
    @PUT
    @Path("/events/{code}")
    @Consumes(MediaType.APPLICATION_JSON)
    public Uni<Response> saveEvent(@PathParam("code") String code, JsonNode event) {
        if (event == null || !event.isObject()) {
            return Uni.createFrom().item(error(Response.Status.BAD_REQUEST,
                    "An event is required: {name, level, floors, rewards, maxPerDay, start, end, enabled}"));
        }
        ObjectNode body = ((ObjectNode) event.deepCopy()).put("code", code);
        LOG.infof("event=event_save_requested code=%s", code);
        return engine.saveEvent(body).map(saved -> Response.ok(saved).build());
    }

    /** Deletes an event; 400 when there is none. The expeditions already sent there still come back. */
    @DELETE
    @Path("/events/{code}")
    public Uni<Response> deleteEvent(@PathParam("code") String code) {
        LOG.infof("event=event_delete_requested code=%s", code);
        return engine.deleteEvent(code).map(deleted -> Response.ok(deleted).build());
    }

    /**
     * Every portal, enabled or not, as the engine reads them from the database: {portals: [{code, name, nameEn, namePt,
     * image, cost, currency (gems or money), enabled, sortOrder, pityRank,
     * pityDraws, tokens, dailyDiscount, characters: [{num, rate, featured, exchangeFrom}], rates: [{rank, percent}], updatedAt}],
     * characters: [every character of the game: {num, name, rank, stats, skills}], rankRates: [{rank, percent}] the
     * usual chance of each rank, multi: the draws of a multiple summon}.
     */
    @GET
    @Path("/portals")
    public Uni<JsonNode> portals() {
        return engine.listPortals();
    }

    /**
     * Creates the portal of this code, or replaces it: {name, nameEn, namePt, image (a sprite of the client or the URL of a
     * picture, shown instead of the animated rings), cost (price of one draw), currency (gems by default, or money), enabled,
     * sortOrder, pityRank and pityDraws (the guarantee: this rank or better at this draw at the latest; both null: none),
     * tokens (given by each draw), dailyDiscount (one single draw a day at a tenth of the price; only in gems), characters: [{num, rate, featured, exchangeFrom}]}, rate the chance of the character in
     * percent (three decimals at most, 100 in all), exchangeFrom when it may be bought with tokens (null: at once). Without
     * pityRank, pityDraws, tokens, dailyDiscount or exchangeFrom, the engine keeps their value. The engine writes it to PostgreSQL at once, then to Redis; every engine instance knows it within
     * engine.portals.refresh. 400 with what is wrong.
     */
    @PUT
    @Path("/portals/{code}")
    @Consumes(MediaType.APPLICATION_JSON)
    public Uni<Response> savePortal(@PathParam("code") String code, JsonNode portal) {
        if (portal == null || !portal.isObject()) {
            return Uni.createFrom().item(error(Response.Status.BAD_REQUEST,
                    "A portal is required: {name, image, cost, currency, enabled, sortOrder, characters}"));
        }
        ObjectNode body = ((ObjectNode) portal.deepCopy()).put("code", code);
        LOG.infof("event=portal_save_requested code=%s", code);
        return engine.savePortal(body)
                .invoke(saved -> LOG.infof("event=portal_saved code=%s enabled=%s", code, saved.path("enabled")))
                .map(saved -> Response.ok(saved).build());
    }

    /** Deletes a portal; 400 when there is none. The characters already summoned there stay with their players. */
    @DELETE
    @Path("/portals/{code}")
    public Uni<Response> deletePortal(@PathParam("code") String code) {
        LOG.infof("event=portal_delete_requested code=%s", code);
        return engine.deletePortal(code).map(deleted -> Response.ok(deleted).build());
    }

    /**
     * Every character of the game, as the engine reads them from the database: {characters: [{num, name, nameEn, namePt,
     * rank (D to SSS), sprite, stats: {for, con, agi, luk} at level 1 with no duplicate, skills: those it has from the start,
     * tiers: [{duplicates, statsPercent} or {duplicates, skill}]}], skills: [{id, type}] those a character may have,
     * ranks: [{rank, pointsPerLevel, tiers: the tiers of the rank by default, skill null where one is to choose}],
     * levels: {min, max}}.
     */
    @GET
    @Path("/characters")
    public Uni<JsonNode> gameCharacters() {
        return engine.listGameCharacters();
    }

    /**
     * Replaces the character of this number: {name, nameEn, namePt, rank, sprite, stats: {for, con, agi, luk}, skills: [id],
     * tiers: [{duplicates, statsPercent} or {duplicates, skill}]}, statsPercent the bonus on all its stats in percent (two
     * decimals at most, the tiers reached add up). The engine writes it to PostgreSQL at once, then to Redis; every
     * engine instance knows it within engine.characters.refresh. 400 with what is wrong, or when no character has
     * this number (the administration adds none).
     */
    @PUT
    @Path("/characters/{num}")
    @Consumes(MediaType.APPLICATION_JSON)
    public Uni<Response> saveGameCharacter(@PathParam("num") int num, JsonNode character) {
        if (character == null || !character.isObject()) {
            return Uni.createFrom().item(error(Response.Status.BAD_REQUEST,
                    "A character is required: {name, rank, sprite, stats, skills, tiers}"));
        }
        ObjectNode body = ((ObjectNode) character.deepCopy()).put("num", num);
        LOG.infof("event=character_save_requested num=%d", num);
        return engine.saveGameCharacter(body)
                .invoke(saved -> LOG.infof("event=character_saved num=%d", num))
                .map(saved -> Response.ok(saved).build());
    }

    /**
     * Every article of the news, read from the database: {news: [{code, category (update, event or tip), title, titleEn,
     * titlePt, summary, summaryEn, summaryPt, image, body, bodyEn, bodyPt, published, sortOrder, publishedAt, updatedAt}]}: the published ones first,
     * in their order (sortOrder, from 1), then the drafts (publishedAt null) and the archives.
     */
    @GET
    @Path("/news")
    public Uni<JsonNode> news() {
        return engine.listNews();
    }

    /**
     * Creates the article of this code, not published, or replaces its content: {category, title, titleEn, titlePt,
     * summary, summaryEn, summaryPt, image, body, bodyEn, bodyPt}. image, like the pictures of a body, is "upload:&lt;id&gt;" (see
     * {@link #saveNewsImage}), an https address or the name of a sprite of the client. Never publishes nor moves it.
     * 400 with what is wrong.
     */
    @PUT
    @Path("/news/{code}")
    @Consumes(MediaType.APPLICATION_JSON)
    public Uni<Response> saveNews(@PathParam("code") String code, JsonNode article) {
        if (article == null || !article.isObject()) {
            return Uni.createFrom().item(error(Response.Status.BAD_REQUEST,
                    "An article is required: {category, title, titleEn, titlePt, summary, summaryEn, summaryPt, image, "
                            + "body, bodyEn, bodyPt}"));
        }
        ObjectNode body = ((ObjectNode) article.deepCopy()).put("code", code);
        LOG.infof("event=news_save_requested code=%s", code);
        return engine.saveNews(body).map(saved -> Response.ok(saved).build());
    }

    /** Deletes an article for good; 400 when there is none. Its pictures stay. */
    @DELETE
    @Path("/news/{code}")
    public Uni<Response> deleteNews(@PathParam("code") String code) {
        LOG.infof("event=news_delete_requested code=%s", code);
        return engine.deleteNews(code).map(deleted -> Response.ok(deleted).build());
    }

    /**
     * Publishes an article, publishes an old one again or moves it: {position}, from 1 (the default), the top of the
     * list; past the end, it is the last one. The published articles are numbered again. Answers like GET /news.
     */
    @POST
    @Path("/news/{code}/publish")
    @Consumes(MediaType.APPLICATION_JSON)
    public Uni<Response> publishNews(@PathParam("code") String code, JsonNode request) {
        JsonNode position = request == null ? null : request.get("position");
        if (position != null && !position.isNull() && (!position.canConvertToInt() || !position.isIntegralNumber()
                || position.asInt() < 1)) {
            return Uni.createFrom().item(error(Response.Status.BAD_REQUEST, "position is a whole number from 1"));
        }
        int at = position == null || position.isNull() ? 1 : position.asInt();
        LOG.infof("event=news_publish_requested code=%s position=%d", code, at);
        return engine.publishNews(code, at).map(news -> Response.ok(news).build());
    }

    /** Keeps an article aside, to be published again later. Answers like GET /news. */
    @POST
    @Path("/news/{code}/unpublish")
    public Uni<Response> unpublishNews(@PathParam("code") String code) {
        LOG.infof("event=news_unpublish_requested code=%s", code);
        return engine.unpublishNews(code).map(news -> Response.ok(news).build());
    }

    /**
     * Keeps a picture for the articles: {mime (image/png or image/jpeg), data (base64)}, 600 KB at most. The engine checks
     * its bytes. Answers {id, image: "upload:&lt;id&gt;", mime, bytes}; the same picture always has the same id.
     */
    @POST
    @Path("/news/images")
    @Consumes(MediaType.APPLICATION_JSON)
    public Uni<Response> saveNewsImage(JsonNode image) {
        if (image == null || !image.path("mime").isTextual() || !image.path("data").isTextual()) {
            return Uni.createFrom().item(error(Response.Status.BAD_REQUEST, "A picture is required: {mime, data (base64)}"));
        }
        LOG.infof("event=news_image_save_requested mime=%s characters=%d", image.get("mime").asText().replaceAll("\\s", " "),
                image.get("data").asText().length());
        ObjectNode body = image.deepCopy();
        return engine.saveNewsImage(body.retain("mime", "data")).map(saved -> Response.ok(saved).build());
    }

    /** The bytes of a picture; 404 when there is none. */
    @GET
    @Path("/news/images/{id}")
    @Produces({"image/png", "image/jpeg", MediaType.APPLICATION_JSON})
    public Uni<Response> newsImage(@PathParam("id") String id) {
        return engine.getNewsImage(id).map(image -> {
            String mime = image.path("mime").asText();
            if (!"image/png".equals(mime) && !"image/jpeg".equals(mime)) {
                return error(Response.Status.BAD_GATEWAY, "The engine answered an unexpected picture");
            }
            return Response.ok(Base64.getDecoder().decode(image.path("data").asText())).type(mime)
                    .header("X-Content-Type-Options", "nosniff").build();
        }).onFailure(Engine.RejectedException.class)
                .recoverWithItem(t -> error(Response.Status.NOT_FOUND, "Image not found"));
    }

    /**
     * The configuration the administration edits (events, portals, characters of the game, news), as a file to import in
     * another environment: see {@link ConfigTransfer#export}.
     */
    @GET
    @Path("/config/export")
    public Uni<Response> exportConfig() {
        LOG.info("event=config_export_requested");
        return config.export().map(file -> Response.ok(file)
                .header("Content-Disposition", "attachment; filename=\"treasure-inc-config-"
                        + file.path("environment").asText("unknown").replaceAll("[^A-Za-z0-9_-]", "") + "-"
                        + file.path("exportedAt").asText().replace(':', '-') + ".json\"")
                .build());
    }

    /** What importing this file would change here, without changing anything: see {@link ConfigTransfer#preview}. */
    @POST
    @Path("/config/preview")
    @Consumes(MediaType.APPLICATION_JSON)
    public Uni<ObjectNode> previewConfig(JsonNode file) {
        return Uni.createFrom().deferred(() -> config.preview(file));
    }

    /**
     * Applies the chosen items of a file: {config, events, portals, characters, news, deleteEvents, deletePortals,
     * deleteNews, confirmation: "IMPORTER"}; see {@link ConfigTransfer#apply}. 400 when the file, the selection or the confirmation
     * is wrong; 200 with the result of each item otherwise, even when the engine refused some.
     */
    @POST
    @Path("/config/import")
    @Consumes(MediaType.APPLICATION_JSON)
    public Uni<ObjectNode> importConfig(JsonNode request) {
        return Uni.createFrom().deferred(() -> config.apply(request));
    }

    @ServerExceptionMapper
    public Response invalidConfig(ConfigTransfer.InvalidFileException e) {
        LOG.warnf("event=config_file_rejected reason=%s", e.getMessage());
        return error(Response.Status.BAD_REQUEST, e.getMessage());
    }

    @ServerExceptionMapper
    public Response engineTimeout(Engine.TimeoutException e) {
        LOG.error(e.getMessage());
        return error(Response.Status.GATEWAY_TIMEOUT, e.getMessage());
    }

    @ServerExceptionMapper
    public Response engineFailure(Engine.FailureException e) {
        LOG.errorf("event=engine_request_failed reason=%s", e.getMessage());
        return error(Response.Status.BAD_GATEWAY, "The engine failed: " + e.getMessage());
    }

    /** The engine refused the request: 400 with its reason. */
    @ServerExceptionMapper
    public Response engineRejected(Engine.RejectedException e) {
        LOG.warnf("event=engine_request_rejected reason=%s", e.getMessage());
        return error(Response.Status.BAD_REQUEST, e.getMessage());
    }

    private static Response error(Response.Status status, String message) {
        return Response.status(status).type(MediaType.APPLICATION_JSON).entity(Map.of("message", message)).build();
    }
}
