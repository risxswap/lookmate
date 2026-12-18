package cc.riskswap.lookmate.recommend.service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads only the five release manifests, not their media files. */
public final class CatalogReader {
    private static final JsonMapper JSON =
            JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private static final String DEFAULT = "_default";

    private final Path root;
    private final Properties groups = new Properties();
    private final List<Material> materials = new ArrayList<>();
    private final Map<String, String> scenes = new LinkedHashMap<>();

    private CatalogReader(Path root) {
        this.root = root;
    }

    public static List<Material> read(Path root) throws IOException {
        CatalogReader reader = new CatalogReader(root);
        try (var in = CatalogReader.class.getResourceAsStream("/channels.properties")) {
            reader.groups.load(Objects.requireNonNull(in));
        }
        reader.add("SCENE", "studio-catalog", "v2");
        reader.add("POSE", "studio-catalog", "v3");
        reader.add("TEMPLATE", "studio-catalog", "v1");
        reader.add("HAIR", "hairstyles", "v2");
        reader.add("OUTFIT", "outfit-inspirations", "v1");
        return List.copyOf(reader.materials);
    }

    private void add(String kind, String dir, String version) {
        var file = root.resolve(dir).resolve(version).resolve("catalog.json").toFile();
        var rows = JSON.readTree(file);
        if (!rows.isArray())
            throw new IllegalArgumentException("Manifest must be an array: " + kind);
        int start = materials.size();
        Set<String> keys = new HashSet<>();

        for (var row : rows) {
            boolean professional = kind.equals("HAIR") || kind.equals("OUTFIT");
            if (!professional && !kind.equals(required(row, "kind"))) {
                if (kind.equals("TEMPLATE")) continue;
                throw new IllegalArgumentException(
                        "Unexpected catalog kind in " + dir + "/" + version);
            }
            if (row.has("active") && !row.get("active").isBoolean())
                throw new IllegalArgumentException("Invalid active flag");
            if (!row.path("active").asBoolean(true)) continue;
            String key = required(row, professional ? "id" : "key");
            if (!key.matches("[A-Za-z0-9_-]{1,64}")
                    || DEFAULT.equals(key)
                    || !keys.add(key)
                    || !required(row, "version").equals(version)) {
                throw new IllegalArgumentException("Invalid catalog entry: " + kind + "/" + key);
            }
            String category =
                    required(
                            row,
                            switch (kind) {
                                case "HAIR" -> "length";
                                case "OUTFIT" -> "primaryOccasion";
                                default -> "category";
                            });
            if (kind.equals("SCENE")) scenes.put(key, category);
            var presets = row.path("presets");
            List<String> sceneKeys = tags(presets, "sceneKeys");
            List<String> categories = tags(presets, "sceneCategories");
            List<Channel> channels =
                    switch (kind) {
                        case "SCENE" -> channelsFor(List.of(key, category));
                        case "POSE" ->
                                channelsFor(
                                        Stream.concat(sceneKeys.stream(), categories.stream())
                                                .toList());
                        default -> mappedChannels(kind, key);
                    };
            List<Integer> participants = professional ? List.of(1) : participants(row);
            if (participants.size() != new HashSet<>(participants).size()
                    || channels.isEmpty()
                    || participants.isEmpty()
                    || participants.stream().anyMatch(n -> n < 1 || n > 4)
                    || (kind.equals("POSE") && participants.size() != 1)
                    || !scenes.keySet().containsAll(sceneKeys)) {
                throw new IllegalArgumentException(
                        "Missing channels or invalid participants/scene references: " + key);
            }
            var styles = kind.equals("OUTFIT") ? values(row, "styles") : tags(presets, "styles");
            var occasions = kind.equals("OUTFIT") ? values(row, "occasions") : List.<String>of();
            if (kind.equals("OUTFIT") && (!occasions.contains(category) || styles.isEmpty()))
                throw new IllegalArgumentException("Invalid outfit: " + key);
            materials.add(
                    new Material(
                            kind,
                            key,
                            version,
                            category,
                            participants,
                            styles,
                            channels,
                            kind.equals("HAIR") ? required(row, "bangs") : null,
                            kind.equals("HAIR") ? required(row, "texture") : null,
                            occasions,
                            kind.equals("POSE")
                                    ? tiers(sceneKeys, categories, presets.hasNonNull("requires"))
                                    : null));
        }
        String seed = groups.getProperty(kind + ".showcase");
        if (seed != null) {
            var order = List.of(seed.split(","));
            materials
                    .subList(start, materials.size())
                    .sort(
                            Comparator.comparingInt(
                                    item -> {
                                        int index = order.indexOf(item.key());
                                        return index < 0 ? order.size() : index;
                                    }));
        }
        if (keys.isEmpty()) throw new IllegalArgumentException("Empty catalog: " + kind);
    }

    private static List<Integer> participants(JsonNode row) {
        var counts = row.path("participants");
        if (!counts.isArray() || counts.valueStream().anyMatch(n -> !n.isInt()))
            throw new IllegalArgumentException("Invalid participants");
        return counts.valueStream().map(JsonNode::asInt).toList();
    }

    private List<Channel> mappedChannels(String kind, String key) {
        List<Channel> result = new ArrayList<>();
        for (Channel channel : Channel.values()) {
            String ids = groups.getProperty(kind + "." + channel, "");
            if (Arrays.asList(ids.split(",")).contains(key)) result.add(channel);
        }
        return List.copyOf(result);
    }

    private static List<Channel> channelsFor(List<String> tags) {
        return Arrays.stream(Channel.values())
                .filter(c -> tags.stream().anyMatch(c::matches))
                .toList();
    }

    private Map<String, Integer> tiers(
            List<String> keys, List<String> categories, boolean requires) {
        Map<String, Integer> result = new HashMap<>();
        result.put(DEFAULT, requires ? 3 : 2);
        if (!requires) {
            scenes.forEach(
                    (key, category) -> {
                        if (categories.contains(category)
                                || (category.equals("LANDMARK")
                                        && Channel.HIKING.matches(key)
                                        && categories.contains("HIKING"))) result.put(key, 1);
                    });
        }
        for (String key : keys) result.put(key, 0);
        return Map.copyOf(result);
    }

    private static String required(JsonNode row, String field) {
        var value = row.path(field);
        if (!value.isString() || value.asString().isBlank())
            throw new IllegalArgumentException("Missing " + field);
        return value.asString();
    }

    private static List<String> values(JsonNode row, String field) {
        return row.path(field).valueStream().map(JsonNode::asString).toList();
    }

    private static List<String> tags(JsonNode row, String field) {
        return row.hasNonNull(field) ? List.of(required(row, field).split(",")) : List.of();
    }
}
