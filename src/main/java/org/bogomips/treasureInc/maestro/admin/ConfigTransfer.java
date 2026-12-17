package org.bogomips.treasureInc.maestro.admin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Export and import of the configuration the administration edits: the events, the portals and the characters of the
 * game, to copy it from one environment to another (the production to a local or DEV one, or changes made in DEV to
 * the production). The maintenance and the oldest client version belong to each environment and are left out.
 * <p>
 * Everything goes through the engine, like the administration screens: the import saves the selected items one by one
 * ({@code saveGameCharacter}, then {@code savePortal}, then {@code saveEvent}), and deletes the events and portals the
 * file does not hold only when asked to.
 */
@ApplicationScoped
public class ConfigTransfer {

    private static final Logger LOG = Logger.getLogger(ConfigTransfer.class);
    /** Written in every export and checked on import. */
    public static final String FORMAT = "treasure-inc-config";
    public static final int FORMAT_VERSION = 1;
    /** The word to type to apply an import. */
    public static final String CONFIRMATION = "IMPORTER";

    static final String EVENTS = "events";
    static final String PORTALS = "portals";
    static final String CHARACTERS = "characters";

    /** Computed by the engine, or by the database: neither exported nor compared. */
    private static final Map<String, Set<String>> COMPUTED = Map.of(
            EVENTS, Set.of("open", "updatedAt"),
            PORTALS, Set.of("rates", "updatedAt"),
            CHARACTERS, Set.of());

    /** Numbers compared by value: 10 and 10.0 are the same rate. */
    private static final Comparator<JsonNode> SAME = (a, b) -> {
        if (a.isNumber() && b.isNumber()) {
            return a.decimalValue().compareTo(b.decimalValue());
        }
        return a.equals(b) ? 0 : 1;
    };

    private final Engine engine;
    private final ObjectMapper mapper;
    private final String environment;
    private final String version;

    public ConfigTransfer(Engine engine, ObjectMapper mapper,
                          @ConfigProperty(name = "maestro.environment", defaultValue = "unknown") String environment,
                          @ConfigProperty(name = "quarkus.application.version", defaultValue = "unknown") String version) {
        this.engine = engine;
        this.mapper = mapper;
        this.environment = environment;
        this.version = version;
    }

    /**
     * {format, formatVersion, exportedAt, environment, maestroVersion, events: [...], portals: [...],
     * characters: [...]}, each item as the engine lists it, without what it computes.
     */
    public Uni<ObjectNode> export() {
        return engine.listEvents().flatMap(events -> engine.listPortals().flatMap(portals ->
                engine.listGameCharacters().map(characters -> {
                    ObjectNode out = mapper.createObjectNode()
                            .put("format", FORMAT)
                            .put("formatVersion", FORMAT_VERSION)
                            .put("exportedAt", Instant.now().toString())
                            .put("environment", environment)
                            .put("maestroVersion", version);
                    out.set(EVENTS, clean(EVENTS, events.path(EVENTS)));
                    out.set(PORTALS, clean(PORTALS, portals.path(PORTALS)));
                    out.set(CHARACTERS, clean(CHARACTERS, characters.path(CHARACTERS)));
                    return out;
                })));
    }

    /**
     * Compares a file with the configuration of this environment, without changing anything:
     * {source: {environment, exportedAt, maestroVersion}, confirmation, events|portals|characters:
     * [{key, name, status (new, changed, same, missing: here but not in the file, unknown: a character this
     * environment does not have, which the import cannot add), changes: [{field, current, imported}]}],
     * summary: {events: {new, changed, same, missing, unknown}, ...}}.
     * Fails with {@link InvalidFileException} when it is not an export.
     */
    public Uni<ObjectNode> preview(JsonNode file) {
        check(file);
        return export().map(current -> {
            ObjectNode out = mapper.createObjectNode();
            ObjectNode source = out.putObject("source");
            source.set("environment", file.path("environment").isMissingNode() ? NullNode.instance : file.get("environment"));
            source.set("exportedAt", file.path("exportedAt").isMissingNode() ? NullNode.instance : file.get("exportedAt"));
            source.set("maestroVersion", file.path("maestroVersion").isMissingNode() ? NullNode.instance : file.get("maestroVersion"));
            out.put("environment", environment);
            out.put("confirmation", CONFIRMATION);
            ObjectNode summary = mapper.createObjectNode();
            for (String section : List.of(CHARACTERS, PORTALS, EVENTS)) {
                ArrayNode items = diff(section, current.path(section), clean(section, file.path(section)));
                out.set(section, items);
                ObjectNode counts = summary.putObject(section);
                for (String status : List.of("new", "changed", "same", "missing", "unknown")) {
                    counts.put(status, 0);
                }
                items.forEach(i -> counts.put(i.get("status").asText(), counts.get(i.get("status").asText()).asInt() + 1));
            }
            out.set("summary", summary);
            return out;
        });
    }

    /**
     * Applies the items of the file chosen by {@code request}: {config: the file, events: [codes], portals: [codes],
     * characters: [nums] to save, deleteEvents: [codes], deletePortals: [codes] to delete, confirmation}. The
     * characters are saved first (the portals hold some), the deletions come last. An item the engine refuses does
     * not stop the others: {applied, failed, results: [{section, key, action (save or delete), ok, message}]}.
     * Fails with {@link InvalidFileException} when the file, the selection or the confirmation is wrong.
     */
    public Uni<ObjectNode> apply(JsonNode request) {
        if (request == null || !request.isObject()) {
            throw new InvalidFileException("An import is required: {config, events, portals, characters, "
                    + "deleteEvents, deletePortals, confirmation}");
        }
        if (!CONFIRMATION.equals(request.path("confirmation").asText(null))) {
            throw new InvalidFileException("Type " + CONFIRMATION + " to confirm the import");
        }
        JsonNode file = request.get("config");
        check(file);
        List<Step> steps = new ArrayList<>();
        steps.addAll(saves(CHARACTERS, file, request.path(CHARACTERS), engine::saveGameCharacter));
        steps.addAll(saves(PORTALS, file, request.path(PORTALS), engine::savePortal));
        steps.addAll(saves(EVENTS, file, request.path(EVENTS), engine::saveEvent));
        steps.addAll(deletes(PORTALS, file, request.path("deletePortals"), engine::deletePortal));
        steps.addAll(deletes(EVENTS, file, request.path("deleteEvents"), engine::deleteEvent));
        LOG.infof("event=config_import_requested source=%s steps=%d", file.path("environment").asText("?"), steps.size());

        ArrayNode results = mapper.createArrayNode();
        Uni<Void> chain = Uni.createFrom().voidItem();
        for (Step step : steps) {
            chain = chain.flatMap(v -> step.call().get()
                    .map(r -> result(step, true, null))
                    .onFailure().recoverWithItem(t -> result(step, false, t.getMessage()))
                    .invoke(results::add)
                    .replaceWithVoid());
        }
        return chain.map(v -> {
            int failed = 0;
            for (JsonNode r : results) {
                failed += r.get("ok").asBoolean() ? 0 : 1;
            }
            LOG.infof("event=config_import_done applied=%d failed=%d", results.size() - failed, failed);
            ObjectNode out = mapper.createObjectNode().put("applied", results.size() - failed).put("failed", failed);
            out.set("results", results);
            return out;
        });
    }

    private record Step(String section, String key, String action, java.util.function.Supplier<Uni<JsonNode>> call) {
    }

    private ObjectNode result(Step step, boolean ok, String message) {
        ObjectNode r = mapper.createObjectNode().put("section", step.section()).put("key", step.key())
                .put("action", step.action()).put("ok", ok);
        if (message != null) {
            r.put("message", message);
        }
        return r;
    }

    private List<Step> saves(String section, JsonNode file, JsonNode keys, Function<JsonNode, Uni<JsonNode>> save) {
        Map<String, JsonNode> items = byKey(section, clean(section, file.path(section)));
        List<Step> steps = new ArrayList<>();
        for (String key : keys(keys, section)) {
            JsonNode item = items.get(key);
            if (item == null) {
                throw new InvalidFileException("The file has no " + singular(section) + " " + key);
            }
            steps.add(new Step(section, key, "save", () -> save.apply(item)));
        }
        return steps;
    }

    private List<Step> deletes(String section, JsonNode file, JsonNode keys, Function<String, Uni<JsonNode>> delete) {
        Map<String, JsonNode> items = byKey(section, file.path(section));
        List<Step> steps = new ArrayList<>();
        for (String key : keys(keys, section)) {
            if (items.containsKey(key)) {
                throw new InvalidFileException("The " + singular(section) + " " + key + " is in the file: it is not deleted");
            }
            steps.add(new Step(section, key, "delete", () -> delete.apply(key)));
        }
        return steps;
    }

    private static Set<String> keys(JsonNode keys, String section) {
        Set<String> out = new LinkedHashSet<>();
        if (keys.isMissingNode() || keys.isNull()) {
            return out;
        }
        if (!keys.isArray()) {
            throw new InvalidFileException(section + " must be a list");
        }
        keys.forEach(k -> out.add(k.asText()));
        return out;
    }

    private ArrayNode diff(String section, JsonNode current, JsonNode imported) {
        Map<String, JsonNode> here = byKey(section, current);
        Map<String, JsonNode> there = byKey(section, imported);
        ArrayNode out = mapper.createArrayNode();
        there.forEach((key, item) -> {
            JsonNode mine = here.get(key);
            ObjectNode entry = out.addObject().put("key", key);
            entry.set("name", item.path("name").isMissingNode() ? NullNode.instance : item.get("name"));
            ArrayNode changes = mapper.createArrayNode();
            if (mine == null) {
                entry.put("status", CHARACTERS.equals(section) ? "unknown" : "new");
            } else {
                Set<String> fields = new LinkedHashSet<>();
                mine.fieldNames().forEachRemaining(fields::add);
                item.fieldNames().forEachRemaining(fields::add);
                for (String field : fields) {
                    JsonNode a = mine.path(field).isMissingNode() ? NullNode.instance : mine.get(field);
                    JsonNode b = item.path(field).isMissingNode() ? NullNode.instance : item.get(field);
                    if (!a.equals(SAME, b)) {
                        changes.addObject().put("field", field).<ObjectNode>set("current", a).set("imported", b);
                    }
                }
                entry.put("status", changes.isEmpty() ? "same" : "changed");
            }
            entry.set("changes", changes);
        });
        here.forEach((key, item) -> {
            if (!there.containsKey(key)) {
                ObjectNode entry = out.addObject().put("key", key).put("status", "missing");
                entry.set("name", item.path("name").isMissingNode() ? NullNode.instance : item.get("name"));
                entry.set("changes", mapper.createArrayNode());
            }
        });
        return out;
    }

    private static Map<String, JsonNode> byKey(String section, JsonNode items) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        items.forEach(i -> {
            JsonNode key = i.get(CHARACTERS.equals(section) ? "num" : "code");
            if (key != null && !key.isNull()) {
                out.put(key.asText(), i);
            }
        });
        return out;
    }

    private ArrayNode clean(String section, JsonNode items) {
        ArrayNode out = mapper.createArrayNode();
        items.forEach(i -> {
            if (i.isObject()) {
                ObjectNode copy = i.deepCopy();
                copy.remove(COMPUTED.get(section));
                out.add(copy);
            }
        });
        return out;
    }

    private static void check(JsonNode file) {
        if (file == null || !file.isObject() || !FORMAT.equals(file.path("format").asText(null))) {
            throw new InvalidFileException("This is not a configuration exported by Maestro (format " + FORMAT + ")");
        }
        if (file.path("formatVersion").asInt(0) != FORMAT_VERSION) {
            throw new InvalidFileException("Unsupported formatVersion " + file.path("formatVersion")
                    + ": this Maestro reads " + FORMAT_VERSION);
        }
        for (String section : List.of(EVENTS, PORTALS, CHARACTERS)) {
            JsonNode items = file.path(section);
            if (!items.isMissingNode() && !items.isArray()) {
                throw new InvalidFileException(section + " must be a list");
            }
        }
    }

    private static String singular(String section) {
        return switch (section) {
            case EVENTS -> "event";
            case PORTALS -> "portal";
            default -> "character";
        };
    }

    /** The file, its selection or its confirmation is wrong: a 400. */
    public static class InvalidFileException extends RuntimeException {
        public InvalidFileException(String message) {
            super(message);
        }
    }
}
