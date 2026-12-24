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
                      "characters": [{"num": 1, "rate": 100.0}], "rates": [{"rank": "D", "percent": 100.0}], "updatedAt": null},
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
