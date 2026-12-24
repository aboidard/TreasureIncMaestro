package org.bogomips.treasureInc.maestro.admin;

import io.smallrye.mutiny.Uni;

/** The game engine (TreasureIncENGINE_rebirth), reached through its Redis request channel like the API does. */
public interface Engine {

    /**
     * Asks the engine to write every pending session from Redis to PostgreSQL now.
     * Fails with {@link TimeoutException} when no engine answers in time, {@link FailureException} when it answers
     * with an error.
     */
    Uni<SyncReport> forceSync();

    /**
     * Asks the engine to put a gift in the gift box of the players it targets.
     * Fails like {@link #forceSync}, and with {@link RejectedException} when the engine refuses the gift (400).
     */
    Uni<GiftReport> sendGift(GiftRequest gift);

    /** The settings of the game (maintenance, oldest client version). Fails like {@link #forceSync}. */
    Uni<GameSettings> getSettings();

    /** Switches the maintenance on or off; fails like {@link #sendGift}. */
    Uni<GameSettings> setMaintenance(GameSettings.MaintenanceRequest maintenance);

    /** Sets the oldest version of the Unity client that may log in; fails like {@link #sendGift}. */
    Uni<GameSettings> setMinClientVersion(String version);

    /** Sets the version of the Unity client under internal test ("": none); fails like {@link #sendGift}. */
    Uni<GameSettings> setTestClientVersion(String version);

    /** Every event, open or not: {"events": [...]}, as the engine describes them. Fails like {@link #forceSync}. */
    Uni<com.fasterxml.jackson.databind.JsonNode> listEvents();

    /** Creates or replaces an event (the engine checks it); fails like {@link #sendGift}. */
    Uni<com.fasterxml.jackson.databind.JsonNode> saveEvent(com.fasterxml.jackson.databind.JsonNode event);

    /** Deletes an event; fails like {@link #sendGift} ({@link RejectedException} when there is none). */
    Uni<com.fasterxml.jackson.databind.JsonNode> deleteEvent(String code);

    /**
     * Every portal, enabled or not, read by the engine from the database, with what the administration needs to edit
     * them: {"portals": [...], "characters": [...], "rankRates": [...], "multi"}. Fails like {@link #forceSync}.
     */
    Uni<com.fasterxml.jackson.databind.JsonNode> listPortals();

    /** Creates or replaces a portal (the engine checks it and writes it to PostgreSQL); fails like {@link #sendGift}. */
    Uni<com.fasterxml.jackson.databind.JsonNode> savePortal(com.fasterxml.jackson.databind.JsonNode portal);

    /** Deletes a portal; fails like {@link #sendGift} ({@link RejectedException} when there is none). */
    Uni<com.fasterxml.jackson.databind.JsonNode> deletePortal(String code);

    /**
     * Every character of the game, read by the engine from the database, with what the administration needs to edit
     * them: {"characters": [...], "skills": [...], "ranks": [...], "levels"}. Fails like {@link #forceSync}.
     */
    Uni<com.fasterxml.jackson.databind.JsonNode> listGameCharacters();

    /**
     * Replaces a character of the game (the engine checks it and writes it to PostgreSQL); fails like
     * {@link #sendGift} ({@link RejectedException} when it is wrong or no character has its number).
     */
    Uni<com.fasterxml.jackson.databind.JsonNode> saveGameCharacter(com.fasterxml.jackson.databind.JsonNode character);

    /**
     * Every article of the news, published or not: {"news": [...]}, the published ones first in their order. Fails like
     * {@link #forceSync}.
     */
    Uni<com.fasterxml.jackson.databind.JsonNode> listNews();

    /** Creates an article (not published) or replaces its content; fails like {@link #sendGift}. */
    Uni<com.fasterxml.jackson.databind.JsonNode> saveNews(com.fasterxml.jackson.databind.JsonNode article);

    /** Deletes an article; fails like {@link #sendGift} ({@link RejectedException} when there is none). */
    Uni<com.fasterxml.jackson.databind.JsonNode> deleteNews(String code);

    /**
     * Publishes an article at this position (from 1), publishes an old one again or moves it: answers like
     * {@link #listNews}. Fails like {@link #sendGift}.
     */
    Uni<com.fasterxml.jackson.databind.JsonNode> publishNews(String code, int position);

    /** Keeps an article aside: answers like {@link #listNews}. Fails like {@link #sendGift}. */
    Uni<com.fasterxml.jackson.databind.JsonNode> unpublishNews(String code);

    /** Keeps a picture, {mime, data (base64)}: {id, image: "upload:&lt;id&gt;", mime, bytes}. Fails like {@link #sendGift}. */
    Uni<com.fasterxml.jackson.databind.JsonNode> saveNewsImage(com.fasterxml.jackson.databind.JsonNode image);

    /** A picture, {id, mime, data (base64)}; fails like {@link #sendGift} ({@link RejectedException} when there is none). */
    Uni<com.fasterxml.jackson.databind.JsonNode> getNewsImage(String id);

    class TimeoutException extends RuntimeException {
        public TimeoutException(String type, java.time.Duration timeout) {
            super("The engine did not answer \"" + type + "\" within " + timeout.toMillis() + " ms");
        }
    }

    class FailureException extends RuntimeException {
        public FailureException(String message) {
            super(message);
        }
    }

    /** The engine refused the request (a 4xx answer): the request itself is wrong. */
    class RejectedException extends FailureException {
        public RejectedException(String message) {
            super(message);
        }
    }
}
