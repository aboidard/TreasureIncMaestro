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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Export and import of the configuration the administration edits: the events, the portals, the characters of the
 * game and the news with the pictures they use, to copy it from one environment to another (the production to a local or DEV one, or changes made in DEV to
 * the production). The maintenance and the oldest client version belong to each environment and are left out.
 * <p>
 * Everything goes through the engine, like the administration screens: the import saves the selected items one by one
 * ({@code saveGameCharacter}, then {@code savePortal}, then {@code saveEvent}, then the news), and deletes the events,
 * portals and articles the file does not hold only when asked to. A file without the section of the news, exported before
 * they existed, tells nothing about them: the articles here are neither listed nor deleted.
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
    static final String NEWS = "news";
    /** The pictures sent from the administration that the articles of the file use: [{id, mime, data (base64)}]. */
    static final String NEWS_IMAGES = "newsImages";
    /** A reference to such a picture, as a cover or in a body. */
    private static final Pattern UPLOAD = Pattern.compile("upload:([0-9a-f]{32})");

    /** Computed by the engine, or by the database: neither exported nor compared. */
    private static final Map<String, Set<String>> COMPUTED = Map.of(
            EVENTS, Set.of("open", "updatedAt"),
            PORTALS, Set.of("rates", "updatedAt"),
            CHARACTERS, Set.of(),
            NEWS, Set.of("publishedAt", "updatedAt"));

    /** Numbers compared by value: 10 and 10.0 are the same rate. */
    private static final Comparator<JsonNode> SAME = (a, b) -> {
        if (a.isNumber() && b.isNumber()) {
            return a.decimalValue().compareTo(b.decimalValue());
        }
        return a.equals(b) ? 0 : 1;
    };

    /** What the engine keeps as it is when a saved portal does not have it: a file from before these settings. */
    private static final List<String> KEPT_OF_PORTAL = List.of("pityRank", "pityDraws", "tokens", "dailyDiscount");
    private static final String EXCHANGE_FROM = "exchangeFrom";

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
     * characters: [...], news: [...], newsImages: [{id, mime, data}]}, each item as the engine lists it, without what it
     * computes.
     */
    public Uni<ObjectNode> export() {
        return current().flatMap(out -> {
            Set<String> ids = new LinkedHashSet<>();
            out.path(NEWS).forEach(article -> ids.addAll(uploads(article)));
            ArrayNode images = out.putArray(NEWS_IMAGES);
            Uni<Void> chain = Uni.createFrom().voidItem();
            for (String id : ids) {
                chain = chain.flatMap(v -> engine.getNewsImage(id))
                        .invoke(image -> images.addObject().put("id", id).put("mime", image.path("mime").asText())
                                .put("data", image.path("data").asText()))
                        .replaceWithVoid()
                        // an article may name a picture that is not there
                        .onFailure(Engine.RejectedException.class).recoverWithNull();
            }
            return chain.replaceWith(out);
        });
    }

    /** The pictures sent from the administration that an article uses, by id. */
    private static Set<String> uploads(JsonNode article) {
        Set<String> ids = new LinkedHashSet<>();
        for (String field : List.of("image", "body", "bodyEn", "bodyPt")) {
            Matcher m = UPLOAD.matcher(article.path(field).asText(""));
            while (m.find()) {
                ids.add(m.group(1));
            }
        }
        return ids;
    }

    /** The configuration of this environment, without the bytes of the pictures. */
    private Uni<ObjectNode> current() {
        return engine.listEvents().flatMap(events -> engine.listPortals().flatMap(portals ->
                engine.listGameCharacters().flatMap(characters -> engine.listNews().map(news -> {
                    ObjectNode out = mapper.createObjectNode()
                            .put("format", FORMAT)
                            .put("formatVersion", FORMAT_VERSION)
                            .put("exportedAt", Instant.now().toString())
                            .put("environment", environment)
                            .put("maestroVersion", version);
                    out.set(EVENTS, clean(EVENTS, events.path(EVENTS)));
                    out.set(PORTALS, clean(PORTALS, portals.path(PORTALS)));
                    out.set(CHARACTERS, clean(CHARACTERS, characters.path(CHARACTERS)));
                    out.set(NEWS, clean(NEWS, news.path(NEWS)));
                    return out;
                }))));
    }

    /**
     * Compares a file with the configuration of this environment, without changing anything:
     * {source: {environment, exportedAt, maestroVersion}, confirmation, events|portals|characters|news:
     * [{key, name, status (new, changed, same, missing: here but not in the file, unknown: a character this
     * environment does not have, which the import cannot add), changes: [{field, current, imported}]}],
     * summary: {events: {new, changed, same, missing, unknown}, ...}}.
     * Without a section news in the file, no article is listed, not even as missing.
     * Fails with {@link InvalidFileException} when it is not an export.
     */
    public Uni<ObjectNode> preview(JsonNode file) {
        check(file);
        return current().map(current -> {
            ObjectNode out = mapper.createObjectNode();
            ObjectNode source = out.putObject("source");
            source.set("environment", file.path("environment").isMissingNode() ? NullNode.instance : file.get("environment"));
            source.set("exportedAt", file.path("exportedAt").isMissingNode() ? NullNode.instance : file.get("exportedAt"));
            source.set("maestroVersion", file.path("maestroVersion").isMissingNode() ? NullNode.instance : file.get("maestroVersion"));
            out.put("environment", environment);
            out.put("confirmation", CONFIRMATION);
            ObjectNode summary = mapper.createObjectNode();
            for (String section : List.of(CHARACTERS, PORTALS, EVENTS, NEWS)) {
                ArrayNode items = NEWS.equals(section) && !file.path(NEWS).isArray() ? mapper.createArrayNode()
                        : diff(section, current.path(section), clean(section, file.path(section)));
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
     * characters: [nums], news: [codes] to save, deleteEvents: [codes], deletePortals: [codes], deleteNews: [codes] to
     * delete, confirmation}. The characters are saved first (the portals hold some), the deletions come last. An article is
     * saved after its pictures, then published at its position or kept aside, as in the file. An item the engine refuses does
     * not stop the others: {applied, failed, results: [{section, key, action (save or delete), ok, message}]}.
     * Fails with {@link InvalidFileException} when the file, the selection or the confirmation is wrong.
     */
    public Uni<ObjectNode> apply(JsonNode request) {
        if (request == null || !request.isObject()) {
            throw new InvalidFileException("An import is required: {config, events, portals, characters, news, "
                    + "deleteEvents, deletePortals, deleteNews, confirmation}");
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
        Map<String, JsonNode> images = byId(file.path(NEWS_IMAGES));
        steps.addAll(saves(NEWS, file, request.path(NEWS), article -> saveNews(article, images)));
        steps.addAll(deletes(PORTALS, file, request.path("deletePortals"), engine::deletePortal));
        steps.addAll(deletes(EVENTS, file, request.path("deleteEvents"), engine::deleteEvent));
        if (!file.path(NEWS).isArray() && !request.path("deleteNews").isEmpty()) {
            throw new InvalidFileException("The file has no news: no article is deleted");
        }
        steps.addAll(deletes(NEWS, file, request.path("deleteNews"), engine::deleteNews));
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

    /** Saves the pictures of the article the file holds, the article, then publishes it or keeps it aside. */
    private Uni<JsonNode> saveNews(JsonNode article, Map<String, JsonNode> images) {
        Uni<Void> pictures = Uni.createFrom().voidItem();
        for (String id : uploads(article)) {
            JsonNode image = images.get(id);
            if (image != null) {
                pictures = pictures.flatMap(v -> engine.saveNewsImage(mapper.createObjectNode()
                        .put("mime", image.path("mime").asText()).put("data", image.path("data").asText())))
                        .invoke(saved -> {
                            if (!id.equals(saved.path("id").asText())) {
                                throw new InvalidFileException("The picture " + id + " of the file is damaged");
                            }
                        }).replaceWithVoid();
            }
        }
        String code = article.path("code").asText();
        return pictures.flatMap(v -> engine.saveNews(article)).flatMap(saved -> {
            if (!article.path("published").isBoolean()) {
                return Uni.createFrom().item(saved);
            }
            return article.get("published").asBoolean()
                    ? engine.publishNews(code, Math.max(1, article.path("sortOrder").asInt(1)))
                    : engine.unpublishNews(code);
        });
    }

    private static Map<String, JsonNode> byId(JsonNode images) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        images.forEach(i -> out.put(i.path("id").asText(), i));
        return out;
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
        List<String> selected = new ArrayList<>(keys(keys, section));
        if (NEWS.equals(section)) {
            // each one is published at its position: the first ones first
            selected.sort(Comparator.comparingInt(key -> items.containsKey(key) ? items.get(key).path("sortOrder").asInt() : 0));
        }
        for (String key : selected) {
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
        there.forEach((key, read) -> {
            JsonNode mine = here.get(key);
            JsonNode item = PORTALS.equals(section) && mine != null ? withKept(read, mine) : read;
            ObjectNode entry = out.addObject().put("key", key);
            entry.set("name", name(section, item));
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
                entry.set("name", name(section, item));
                entry.set("changes", mapper.createArrayNode());
            }
        });
        return out;
    }

    /** The portal of the file as the engine will save it: the fields it lacks keep the value of this environment. */
    private static JsonNode withKept(JsonNode portal, JsonNode current) {
        ObjectNode out = portal.deepCopy();
        for (String field : KEPT_OF_PORTAL) {
            if (!out.has(field) && current.has(field)) {
                out.set(field, current.get(field));
            }
        }
        Map<String, JsonNode> dates = new LinkedHashMap<>();
        current.path(CHARACTERS).forEach(c -> {
            if (c.has(EXCHANGE_FROM)) {
                dates.put(c.path("num").asText(), c.get(EXCHANGE_FROM));
            }
        });
        out.path(CHARACTERS).forEach(c -> {
            JsonNode date = dates.get(c.path("num").asText());
            if (date != null && !c.has(EXCHANGE_FROM) && c instanceof ObjectNode character) {
                character.set(EXCHANGE_FROM, date);
            }
        });
        return out;
    }

    private static JsonNode name(String section, JsonNode item) {
        JsonNode name = item.get(NEWS.equals(section) ? "title" : "name");
        return name == null ? NullNode.instance : name;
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
        for (String section : List.of(EVENTS, PORTALS, CHARACTERS, NEWS, NEWS_IMAGES)) {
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
            case NEWS -> "article";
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
