package org.bogomips.treasureInc.maestro.admin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.smallrye.mutiny.Uni;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Without Quarkus: the engine is a stub that keeps what it is sent. */
class ConfigTransferTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<String> calls = new ArrayList<>();
    private ConfigTransfer transfer;

    @BeforeEach
    void setUp() {
        transfer = new ConfigTransfer(new StubEngine(), mapper, "DEV", "1.2.0");
    }

    @Test
    void exportLeavesOutWhatTheEngineComputes() {
        ObjectNode file = transfer.export().await().indefinitely();
        assertEquals(ConfigTransfer.FORMAT, file.get("format").asText());
        assertEquals("DEV", file.get("environment").asText());
        JsonNode event = file.get("events").get(0);
        assertEquals("noel", event.get("code").asText());
        assertFalse(event.has("open"));
        assertFalse(event.has("updatedAt"));
        assertFalse(file.get("portals").get(0).has("rates"));
        assertEquals(1, file.get("characters").get(0).get("num").asInt());
    }

    @Test
    void previewSortsEveryItem() throws Exception {
        ObjectNode file = transfer.export().await().indefinitely();
        ((ObjectNode) file.get("events").get(0)).put("level", 3);
        file.withArray("events").addObject().put("code", "paques").put("name", "Pâques");
        // 10 and 10.0 are the same rate
        ((ObjectNode) file.get("portals").get(0).get("characters").get(0)).put("rate", 100);
        file.withArray("characters").addObject().put("num", 99).put("name", "Inconnu");
        file.withArray("portals").remove(1);

        ObjectNode preview = transfer.preview(file).await().indefinitely();
        assertEquals("IMPORTER", preview.get("confirmation").asText());
        assertEquals("changed", status(preview, "events", "noel"));
        assertEquals("level", preview.get("events").get(0).get("changes").get(0).get("field").asText());
        assertEquals(1, preview.get("events").get(0).get("changes").get(0).get("current").asInt());
        assertEquals("new", status(preview, "events", "paques"));
        assertEquals("same", status(preview, "portals", "base"));
        assertEquals("missing", status(preview, "portals", "vieux"));
        assertEquals("unknown", status(preview, "characters", "99"));
        assertEquals(1, preview.get("summary").get("events").get("new").asInt());
    }

    /** The engine keeps the guarantee, the tokens and the dates a file does not have: nothing changes for them. */
    @Test
    void aFileFromBeforeTheGuaranteeChangesNothingOfIt() {
        ObjectNode file = transfer.export().await().indefinitely();
        ObjectNode portal = (ObjectNode) file.get("portals").get(0);
        assertEquals("SS", portal.get("pityRank").asText());
        assertEquals("2027-01-31T00:00:00Z", portal.get("characters").get(0).get("exchangeFrom").asText());
        portal.remove(List.of("pityRank", "pityDraws", "tokens", "dailyDiscount"));
        ((ObjectNode) portal.get("characters").get(0)).remove("exchangeFrom");
        assertEquals("same", status(transfer.preview(file).await().indefinitely(), "portals", "base"));

        // null is a value: it takes the guarantee away
        portal.putNull("pityRank").putNull("pityDraws").put("tokens", 5).put("dailyDiscount", false);
        ((ObjectNode) portal.get("characters").get(0)).putNull("exchangeFrom");
        JsonNode changes = transfer.preview(file).await().indefinitely().get("portals").get(0).get("changes");
        List<String> fields = new ArrayList<>();
        changes.forEach(c -> fields.add(c.get("field").asText()));
        assertEquals(List.of("pityRank", "pityDraws", "tokens", "dailyDiscount", "characters"), fields);
    }

    @Test
    void importAppliesOnlyTheSelectionInOrder() {
        ObjectNode file = transfer.export().await().indefinitely();
        file.withArray("portals").remove(1);
        ObjectNode request = mapper.createObjectNode().put("confirmation", "IMPORTER");
        request.set("config", file);
        request.putArray("events").add("noel");
        request.putArray("portals").add("base");
        request.putArray("characters").add(1);
        request.putArray("deletePortals").add("vieux");

        ObjectNode result = transfer.apply(request).await().indefinitely();
        assertEquals(List.of("saveGameCharacter 1", "savePortal base", "saveEvent noel", "deletePortal vieux"), calls);
        assertEquals(4, result.get("applied").asInt());
        assertEquals(0, result.get("failed").asInt());
    }

    @Test
    void anItemRefusedDoesNotStopTheOthers() {
        ObjectNode file = transfer.export().await().indefinitely();
        ((ObjectNode) file.get("events").get(0)).put("code", "refuse");
        ObjectNode request = mapper.createObjectNode().put("confirmation", "IMPORTER");
        request.set("config", file);
        request.putArray("events").add("refuse");
        request.putArray("portals").add("base");

        ObjectNode result = transfer.apply(request).await().indefinitely();
        assertEquals(1, result.get("failed").asInt());
        assertEquals(1, result.get("applied").asInt());
        assertEquals("Bad Request: wrong", result.get("results").get(1).get("message").asText());
    }

    @Test
    void importNeedsTheConfirmationAndAValidSelection() {
        ObjectNode file = transfer.export().await().indefinitely();
        ObjectNode request = mapper.createObjectNode().put("confirmation", "oui");
        request.set("config", file);
        assertThrows(ConfigTransfer.InvalidFileException.class, () -> transfer.apply(request));

        request.put("confirmation", "IMPORTER");
        request.putArray("events").add("absent");
        assertThrows(ConfigTransfer.InvalidFileException.class, () -> transfer.apply(request));

        request.putArray("events");
        request.putArray("deleteEvents").add("noel");
        assertThrows(ConfigTransfer.InvalidFileException.class, () -> transfer.apply(request));

        request.set("config", mapper.createObjectNode().put("format", "autre"));
        assertThrows(ConfigTransfer.InvalidFileException.class, () -> transfer.apply(request));
        assertTrue(calls.isEmpty());
    }

    private static final String PICTURE = "0123456789abcdef0123456789abcdef";
    /** Used by the Portuguese text only. */
    private static final String PICTURE_PT = "abcdef0123456789abcdef0123456789";

    @Test
    void theNewsAreExportedWithThePicturesTheyUse() {
        ObjectNode file = transfer.export().await().indefinitely();
        JsonNode article = file.get("news").get(0);
        assertEquals("patch", article.get("code").asText());
        assertTrue(article.get("published").asBoolean());
        assertFalse(article.has("publishedAt"));
        assertFalse(article.has("updatedAt"));
        // used twice, kept once, with the one of the Portuguese text; the picture that is not there any more is left out
        assertEquals(2, file.get("newsImages").size());
        assertEquals(PICTURE_PT, file.get("newsImages").get(1).get("id").asText());
        assertEquals("Notas", article.get("titlePt").asText());
        assertEquals(PICTURE, file.get("newsImages").get(0).get("id").asText());
        assertEquals("AAAA", file.get("newsImages").get(0).get("data").asText());
    }

    @Test
    void theNewsAreImportedAfterTheirPicturesAndPublishedAtTheirPlace() {
        ObjectNode file = transfer.export().await().indefinitely();
        ((ObjectNode) file.get("news").get(0)).put("sortOrder", 2);
        file.withArray("news").addObject().put("code", "raid").put("title", "Raid").put("published", true).put("sortOrder", 1);
        ObjectNode request = mapper.createObjectNode().put("confirmation", "IMPORTER");
        request.set("config", file);
        request.putArray("news").add("vieux").add("patch").add("raid");

        ObjectNode preview = transfer.preview(file).await().indefinitely();
        assertEquals("new", status(preview, "news", "raid"));
        assertEquals("changed", status(preview, "news", "patch"));
        assertEquals("same", status(preview, "news", "vieux"));
        assertEquals("Raid", preview.get("news").get(2).get("name").asText());
        assertFalse(preview.toString().contains("AAAA"));

        calls.clear();
        ObjectNode result = transfer.apply(request).await().indefinitely();
        assertEquals(0, result.get("failed").asInt(), result.toString());
        assertEquals(List.of("saveNews vieux", "unpublishNews vieux", "saveNews raid", "publishNews raid 1",
                "saveNewsImage", "saveNewsImage", "saveNews patch", "publishNews patch 2"), calls);
    }

    @Test
    void aDamagedPictureStopsItsArticleOnly() {
        ObjectNode file = transfer.export().await().indefinitely();
        ((ObjectNode) file.get("newsImages").get(0)).put("data", "BBBB");
        ObjectNode request = mapper.createObjectNode().put("confirmation", "IMPORTER");
        request.set("config", file);
        request.putArray("news").add("patch").add("vieux");
        ObjectNode result = transfer.apply(request).await().indefinitely();
        assertEquals(1, result.get("failed").asInt());
        assertFalse(calls.contains("saveNews patch"));
        assertTrue(calls.contains("saveNews vieux"));
    }

    @Test
    void aFileFromBeforeTheNewsLeavesThemAlone() {
        ObjectNode file = transfer.export().await().indefinitely();
        file.remove(List.of("news", "newsImages"));
        ObjectNode preview = transfer.preview(file).await().indefinitely();
        assertEquals(0, preview.get("news").size());
        assertEquals(0, preview.get("summary").get("news").get("missing").asInt());

        ObjectNode request = mapper.createObjectNode().put("confirmation", "IMPORTER");
        request.set("config", file);
        request.putArray("events").add("noel");
        assertEquals(1, transfer.apply(request).await().indefinitely().get("applied").asInt());
        request.putArray("deleteNews").add("patch");
        assertThrows(ConfigTransfer.InvalidFileException.class, () -> transfer.apply(request));

        // a file that holds only news says that the others are missing, and may delete them once asked to
        ObjectNode empty = file.deepCopy();
        empty.putArray("news");
        assertEquals("missing", status(transfer.preview(empty).await().indefinitely(), "news", "patch"));
        request.set("config", empty);
        assertEquals(0, transfer.apply(request).await().indefinitely().get("failed").asInt());
        assertTrue(calls.contains("deleteNews patch"));
    }

    private static String status(JsonNode preview, String section, String key) {
        for (JsonNode item : preview.get(section)) {
            if (key.equals(item.get("key").asText())) {
                return item.get("status").asText();
            }
        }
        return null;
    }

    private JsonNode json(String text) {
        try {
            return mapper.readTree(text);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private class StubEngine implements Engine {

        @Override
        public Uni<JsonNode> listEvents() {
            return Uni.createFrom().item(json("""
                    {"events": [{"code": "noel", "name": "Noël", "level": 1, "rewards": {"gems": 10, "minRarity": null},
                      "start": null, "enabled": true, "open": true, "sortOrder": 0, "updatedAt": "2026-12-01T00:00:00Z"}]}"""));
        }

        @Override
        public Uni<JsonNode> listPortals() {
            return Uni.createFrom().item(json("""
                    {"portals": [{"code": "base", "name": "Base", "cost": 100, "currency": "gems",
                      "pityRank": "SS", "pityDraws": 80, "tokens": 10, "dailyDiscount": true,
                      "characters": [{"num": 1, "rate": 100.0, "exchangeFrom": "2027-01-31T00:00:00Z"}], "rates": [{"rank": "D", "percent": 100.0}], "updatedAt": null},
                     {"code": "vieux", "name": "Vieux", "cost": 1, "currency": "money", "characters": []}],
                     "characters": [], "rankRates": [], "multi": 10}"""));
        }

        @Override
        public Uni<JsonNode> listGameCharacters() {
            return Uni.createFrom().item(json("""
                    {"characters": [{"num": 1, "name": "Bob", "rank": "D", "stats": {"for": 1}, "skills": [], "tiers": []}],
                     "skills": [], "ranks": [], "levels": {"min": 1, "max": 50}}"""));
        }

        @Override
        public Uni<JsonNode> saveEvent(JsonNode event) {
            calls.add("saveEvent " + event.get("code").asText());
            return "refuse".equals(event.get("code").asText())
                    ? Uni.createFrom().failure(new RejectedException("Bad Request: wrong"))
                    : Uni.createFrom().item(event);
        }

        @Override
        public Uni<JsonNode> savePortal(JsonNode portal) {
            calls.add("savePortal " + portal.get("code").asText());
            return Uni.createFrom().item(portal);
        }

        @Override
        public Uni<JsonNode> saveGameCharacter(JsonNode character) {
            calls.add("saveGameCharacter " + character.get("num").asText());
            return Uni.createFrom().item(character);
        }

        @Override
        public Uni<JsonNode> deleteEvent(String code) {
            calls.add("deleteEvent " + code);
            return Uni.createFrom().item(mapper.createObjectNode().put("code", code));
        }

        @Override
        public Uni<JsonNode> deletePortal(String code) {
            calls.add("deletePortal " + code);
            return Uni.createFrom().item(mapper.createObjectNode().put("code", code));
        }

        @Override
        public Uni<JsonNode> listNews() {
            return Uni.createFrom().item(json("""
                    {"news": [{"code": "patch", "category": "update", "title": "Patch", "image": "upload:%1$s",
                      "body": "Texte\\n\\n![x](upload:%1$s)", "bodyEn": "![y](upload:ffffffffffffffffffffffffffffffff)",
                      "titlePt": "Notas", "bodyPt": "Texto\\n\\n![z](upload:%2$s)",
                      "published": true, "sortOrder": 1, "publishedAt": "2026-12-01T00:00:00Z", "updatedAt": null},
                     {"code": "vieux", "title": "Vieux", "image": null, "body": "b", "published": false, "sortOrder": 0}]}"""
                    .formatted(PICTURE, PICTURE_PT)));
        }

        @Override
        public Uni<JsonNode> saveNews(JsonNode article) {
            calls.add("saveNews " + article.get("code").asText());
            return Uni.createFrom().item(article);
        }

        @Override
        public Uni<JsonNode> deleteNews(String code) {
            calls.add("deleteNews " + code);
            return Uni.createFrom().item(mapper.createObjectNode().put("code", code));
        }

        @Override
        public Uni<JsonNode> publishNews(String code, int position) {
            calls.add("publishNews " + code + " " + position);
            return listNews();
        }

        @Override
        public Uni<JsonNode> unpublishNews(String code) {
            calls.add("unpublishNews " + code);
            return listNews();
        }

        @Override
        public Uni<JsonNode> saveNewsImage(JsonNode image) {
            calls.add("saveNewsImage");
            return Uni.createFrom().item(mapper.createObjectNode()
                    .put("id", switch (image.get("data").asText()) {
                        case "AAAA" -> PICTURE;
                        case "PPPP" -> PICTURE_PT;
                        default -> "other";
                    }));
        }

        @Override
        public Uni<JsonNode> getNewsImage(String id) {
            return PICTURE.equals(id) || PICTURE_PT.equals(id)
                    ? Uni.createFrom().item(mapper.createObjectNode().put("id", id).put("mime", "image/png")
                            .put("data", PICTURE.equals(id) ? "AAAA" : "PPPP"))
                    : Uni.createFrom().failure(new RejectedException("Image not found"));
        }

        @Override
        public Uni<SyncReport> forceSync() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Uni<GiftReport> sendGift(GiftRequest gift) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Uni<GameSettings> getSettings() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Uni<GameSettings> setMaintenance(GameSettings.MaintenanceRequest maintenance) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Uni<GameSettings> setMinClientVersion(String version) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Uni<GameSettings> setTestClientVersion(String version) {
            throw new UnsupportedOperationException();
        }
    }
}
