package cc.riskswap.lookmate.service;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.dto.PageDto;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

/** Immutable studio manifests. Only the configured version may supply new selections. */
@Service
public class StudioCatalogService {
    public record Role(String key, String label) {}

    public record Image(String filename, long sizeBytes, String sha256) {}

    public record Item(
            String kind,
            String key,
            String version,
            boolean active,
            String name,
            String category,
            List<Integer> participants,
            List<Role> roles,
            Map<String, String> presets,
            Image image) {
        public Item {
            participants = List.copyOf(participants);
            roles = List.copyOf(roles);
            presets = Map.copyOf(presets);
        }

        boolean tagged(String field, String value) {
            return List.of(presets.getOrDefault(field, "").split(",")).contains(value);
        }

        int sceneRank(Item scene) {
            if (scene != null && "POSE".equals(kind)) {
                if (tagged("sceneKeys", scene.key())) return 0;
                if (tagged("sceneCategories", scene.category())) return 1;
            }
            return 2;
        }

        // Multi-person display strings contain one labelled clause per template role, in role
        // order.
        // Strip the position label so that a cropped or reassigned role never inherits a stale
        // location.
        List<String> roleDescriptions(String field) {
            var text = presets.get(field);
            if (roles.size() == 1) return List.of(text);
            var sections = text.split("；", -1);
            if (sections.length != roles.size()) throw unavailable();
            var descriptions = new ArrayList<String>();
            var labels = new HashSet<String>();
            for (var section : sections) {
                int label = section.indexOf('：');
                var description = section.substring(label + 1).strip();
                if (label <= 0
                        || section.substring(0, label).isBlank()
                        || !labels.add(section.substring(0, label).strip())
                        || description.isBlank()) throw unavailable();
                descriptions.add(description);
            }
            return descriptions;
        }
    }

    private static final JsonMapper JSON =
            JsonMapper.builder()
                    .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                    .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                    .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                    .build();
    private static final Map<String, Set<String>> PRESET_FIELDS =
            Map.of(
                    "SCENE", Set.of("scene"),
                    "POSE", Set.of("pose"),
                    "TEMPLATE",
                            Set.of("scene", "pose", "hair", "clothing", "composition", "light"));
    private static final Set<String> POSE_FIELDS =
            Set.of("pose", "styles", "sceneCategories", "sceneKeys", "requires", "source");
    static final Set<String> POSE_STYLES =
            Set.of("GUFENG", "HK", "KOREAN", "STREET", "RELAXED", "CINEMATIC");
    private final String poseVersion;
    private final String currentVersion;
    private final String sceneVersion;
    private final Function<String, Resource> resources;
    private final ConcurrentMap<String, List<Item>> versions = new ConcurrentHashMap<>();

    @Autowired
    public StudioCatalogService(
            @Value("${lookmate.studio-catalog.current-version:v1}") String version,
            @Value("${lookmate.studio-catalog.scene-version:v2}") String sceneVersion,
            @Value("${lookmate.studio-catalog.pose-version:v3}") String poseVersion) {
        this(
                version,
                sceneVersion,
                poseVersion,
                path -> new ClassPathResource("studio-catalog/" + path));
    }

    public StudioCatalogService(String version, String sceneVersion) {
        this(version, sceneVersion, version);
    }

    public StudioCatalogService(String version) {
        this(version, version);
    }

    StudioCatalogService(String version, Function<String, Resource> resources) {
        this(version, version, version, resources);
    }

    StudioCatalogService(
            String version,
            String sceneVersion,
            String poseVersion,
            Function<String, Resource> resources) {
        this.poseVersion = poseVersion;
        this.currentVersion = version;
        this.sceneVersion = sceneVersion;
        this.resources = resources;
    }

    private String versionFor(String kind) {
        if ("POSE".equals(kind)) return poseVersion;
        return "SCENE".equals(kind) ? sceneVersion : currentVersion;
    }

    public PageDto<Item> list(
            String kind, String category, Integer participants, int page, int pageSize) {
        return list(kind, category, participants, null, null, page, pageSize);
    }

    PageDto<Item> list(
            String kind,
            String category,
            Integer participants,
            String style,
            Item scene,
            int page,
            int pageSize) {
        return listFiltered(
                kind,
                category,
                participants == null ? List.of() : List.of(participants),
                style,
                scene,
                page,
                pageSize);
    }

    PageDto<Item> listFiltered(
            String kind,
            String category,
            List<Integer> participants,
            String style,
            Item scene,
            int page,
            int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new ApiException(400, "INVALID_ARGUMENT", "素材分页参数不正确");
        }
        List<Item> rows = matching(kind, category, participants, style);
        if (scene != null)
            rows =
                    rows.stream()
                            .sorted(Comparator.comparingInt(item -> item.sceneRank(scene)))
                            .toList();
        long offset = (page - 1L) * pageSize;
        return new PageDto<>(
                rows.stream().skip(offset).limit(pageSize).toList(),
                page,
                pageSize,
                (long) rows.size());
    }

    List<Item> matching(String kind, String category, List<Integer> participants, String style) {
        if (style != null && !"POSE".equals(kind))
            throw new ApiException(400, "INVALID_ARGUMENT", "动作风格不正确");
        var styles = CatalogSelections.codes(style, POSE_STYLES::contains);
        var rows =
                matching(kind, category, participants.size() == 1 ? participants.getFirst() : null);
        if (styles.isEmpty() && participants.size() < 2) return rows;
        return rows.stream()
                .filter(
                        item ->
                                participants.size() < 2
                                        || !Collections.disjoint(participants, item.participants()))
                .filter(
                        item ->
                                styles.isEmpty()
                                        || styles.stream()
                                                .anyMatch(value -> item.tagged("styles", value)))
                .toList();
    }

    List<Item> matching(String kind, String category, Integer participants) {
        if (kind == null
                || !PRESET_FIELDS.containsKey(kind)
                || (participants != null && (participants < 1 || participants > 4))) {
            throw new ApiException(400, "INVALID_ARGUMENT", "素材筛选或分页参数不正确");
        }
        var categories = CatalogSelections.codes(category, StudioCatalogService::identifier);
        return catalog(versionFor(kind)).stream()
                .filter(item -> item.active() && item.kind().equals(kind))
                .filter(item -> categories.isEmpty() || categories.contains(item.category()))
                .filter(item -> participants == null || item.participants().contains(participants))
                .toList();
    }

    public Item detail(String kind, String key) {
        return current(kind, key).orElseThrow(StudioCatalogService::missing);
    }

    public Item select(String kind, String key, String version) {
        return current(kind, key)
                .filter(item -> item.version().equals(version))
                .orElseThrow(() -> new ApiException(409, "PREVIEW_STALE", "素材已下架或更新，请重新选择"));
    }

    Optional<Item> current(String kind, String key) {
        return catalog(versionFor(kind)).stream()
                .filter(item -> item.active() && item.kind().equals(kind) && item.key().equals(key))
                .findFirst();
    }

    /** Historical image reads are allowed only for references retained in accepted snapshots. */
    public byte[] reference(Item snapshot) {
        var image = historicalImage(snapshot.kind(), snapshot.key(), snapshot.version());
        if (!image.equals(snapshot.image())) throw changed();
        return verifiedBytes(snapshot.version(), image);
    }

    byte[] frameReference(String kind, Map<String, Object> source) {
        String version = (String) source.get("version");
        if ("v1".equals(version)) throw changed();
        var image = historicalImage(kind, (String) source.get("key"), version);
        if (!image.sha256().equals(source.get("imageSha256"))
                || !(source.get("referenceBytes") instanceof Number size)
                || image.sizeBytes() != size.longValue()) throw changed();
        return verifiedBytes(version, image);
    }

    private Image historicalImage(String kind, String key, String version) {
        var item =
                catalog(version).stream()
                        .filter(entry -> entry.kind().equals(kind) && entry.key().equals(key))
                        .findFirst()
                        .orElseThrow(StudioCatalogService::missing);
        if (item.image() == null) throw changed();
        return item.image();
    }

    private static ApiException changed() {
        return new ApiException(409, "RETRY_INPUT_UNAVAILABLE", "参考素材已改变，请重新选择");
    }

    public byte[] asset(String kind, String version, String filename) {
        Image image =
                catalog(version).stream()
                        .filter(
                                item ->
                                        item.kind().equals(kind)
                                                && item.image() != null
                                                && item.image().filename().equals(filename))
                        .map(Item::image)
                        .findFirst()
                        .orElseThrow(StudioCatalogService::missing);
        return verifiedBytes(version, image);
    }

    String previewObjectKey(String kind, String version, String filename) {
        if (!versionFor(kind).equals(version)) throw missing();
        Image image =
                catalog(version).stream()
                        .filter(
                                item ->
                                        item.active()
                                                && item.kind().equals(kind)
                                                && item.image() != null
                                                && item.image().filename().equals(filename))
                        .map(Item::image)
                        .findFirst()
                        .orElseThrow(StudioCatalogService::missing);
        return "platform-catalog/studio-catalog/" + version + "/" + image.sha256() + "/" + filename;
    }

    private List<Item> catalog(String version) {
        if (version == null || !version.matches("v[1-9][0-9]{0,8}")) throw missing();
        return versions.computeIfAbsent(version, this::load);
    }

    private List<Item> load(String version) {
        Resource manifest = resources.apply(version + "/catalog.json");
        if (!manifest.exists()
                && !currentVersion.equals(version)
                && !sceneVersion.equals(version)
                && !poseVersion.equals(version)) throw missing();
        try (var input = manifest.getInputStream()) {
            var entries = List.of(JSON.readValue(input, Item[].class));
            var keys = new HashSet<String>();
            var files = new HashSet<String>();
            for (var item : entries) {
                if (!version.equals(item.version())
                        || !valid(item)
                        || !keys.add(item.kind() + "/" + item.key())
                        || (item.image() != null && !files.add(item.image().filename())))
                    throw unavailable();
                if (item.active() && "TEMPLATE".equals(item.kind())) {
                    if (!Set.of("FULL_BODY", "PORTRAIT")
                            .contains(item.presets().get("composition"))) throw unavailable();
                    item.roleDescriptions("hair");
                    item.roleDescriptions("clothing");
                }
                if (item.image() != null) verifiedBytes(version, item.image());
            }
            return entries;
        } catch (IOException | RuntimeException e) {
            throw unavailable();
        }
    }

    private static boolean valid(Item item) {
        Image image = item.image();
        var participants = item.participants();
        var roles = item.roles();
        return identifier(item.key())
                && identifier(item.category())
                && !item.name().isBlank()
                && !participants.isEmpty()
                && new HashSet<>(participants).size() == participants.size()
                && participants.stream().allMatch(count -> count >= 1 && count <= 4)
                && roles.stream()
                        .allMatch(role -> identifier(role.key()) && !role.label().isBlank())
                && roles.stream().map(Role::key).distinct().count() == roles.size()
                && ("SCENE".equals(item.kind())
                        ? roles.isEmpty()
                        : participants.contains(roles.size()))
                && item.presets().values().stream().noneMatch(String::isBlank)
                && (image == null || validImage(image))
                && validPresets(item);
    }

    private static boolean validPresets(Item item) {
        var presets = item.presets();
        boolean legacy = "v1".equals(item.version());
        if (legacy || !"POSE".equals(item.kind())) {
            return presets.keySet().equals(PRESET_FIELDS.get(item.kind()))
                    && (item.image() != null || (!legacy && "SCENE".equals(item.kind())));
        }
        if (item.participants().size() != 1
                || !POSE_FIELDS.containsAll(presets.keySet())
                || !presets.keySet()
                        .containsAll(List.of("pose", "styles", "sceneCategories", "source")))
            return false;
        for (int i = 0; i < item.roles().size(); i++) {
            if (!item.roles().get(i).key().equals("p" + (i + 1))) return false;
        }
        for (var field : List.of("styles", "sceneCategories", "sceneKeys")) {
            if (!presets.containsKey(field)) continue;
            var tags = List.of(presets.get(field).split(",", -1));
            if (new HashSet<>(tags).size() != tags.size()
                    || tags.stream().anyMatch(tag -> !identifier(tag))
                    || ("styles".equals(field) && !POSE_STYLES.containsAll(tags))) return false;
        }
        return item.image() == null
                ? "TEXT".equals(presets.get("source"))
                : Set.of("PHOTO", "AI").contains(presets.get("source"));
    }

    private static boolean validImage(Image image) {
        return image.filename().matches("[a-zA-Z0-9][a-zA-Z0-9_-]{0,99}\\.(png|jpg|jpeg|webp)")
                && image.sizeBytes() >= 1
                && image.sizeBytes() <= 20 * 1024 * 1024
                && image.sha256().matches("[a-f0-9]{64}");
    }

    private byte[] verifiedBytes(String version, Image image) {
        try (var in = resources.apply(version + "/" + image.filename()).getInputStream()) {
            var bytes = in.readNBytes(Math.toIntExact(image.sizeBytes()) + 1);
            var digest =
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            if (bytes.length != image.sizeBytes() || !digest.equals(image.sha256()))
                throw unavailable();
            return bytes;
        } catch (IOException | NoSuchAlgorithmException e) {
            throw unavailable();
        }
    }

    static boolean identifier(String value) {
        return value != null && value.matches("[a-zA-Z0-9][a-zA-Z0-9_-]{0,63}");
    }

    private static ApiException missing() {
        return new ApiException(404, "RESOURCE_NOT_FOUND", "素材不存在");
    }

    private static ApiException unavailable() {
        return new ApiException(503, "STUDIO_CATALOG_UNAVAILABLE", "形象设计素材暂不可用");
    }
}
