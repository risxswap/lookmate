package cc.riskswap.lookmate.service;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.dto.PageDto;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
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
    private final String currentVersion;
    private final Function<String, Resource> resources;
    private final ConcurrentMap<String, List<Item>> versions = new ConcurrentHashMap<>();

    @Autowired
    public StudioCatalogService(
            @Value("${lookmate.studio-catalog.current-version:v1}") String version) {
        this(version, path -> new ClassPathResource("studio-catalog/" + path));
    }

    StudioCatalogService(String version, Function<String, Resource> resources) {
        this.currentVersion = version;
        this.resources = resources;
    }

    public PageDto<Item> list(
            String kind, String category, Integer participants, int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new ApiException(400, "INVALID_ARGUMENT", "素材分页参数不正确");
        }
        List<Item> rows = matching(kind, category, participants);
        long offset = (page - 1L) * pageSize;
        return new PageDto<>(
                rows.stream().skip(offset).limit(pageSize).toList(),
                page,
                pageSize,
                (long) rows.size());
    }

    List<Item> matching(String kind, String category, Integer participants) {
        if (kind == null
                || !PRESET_FIELDS.containsKey(kind)
                || (category != null && !identifier(category))
                || (participants != null && (participants < 1 || participants > 4))) {
            throw new ApiException(400, "INVALID_ARGUMENT", "素材筛选或分页参数不正确");
        }
        return catalog(currentVersion).stream()
                .filter(item -> item.active() && item.kind().equals(kind))
                .filter(item -> category == null || item.category().equals(category))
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
        return catalog(currentVersion).stream()
                .filter(item -> item.active() && item.kind().equals(kind) && item.key().equals(key))
                .findFirst();
    }

    /** Historical image reads are allowed only for references retained in accepted snapshots. */
    public byte[] reference(Item snapshot) {
        var original =
                catalog(snapshot.version()).stream()
                        .filter(
                                item ->
                                        item.kind().equals(snapshot.kind())
                                                && item.key().equals(snapshot.key()))
                        .findFirst()
                        .orElseThrow(StudioCatalogService::missing);
        if (!original.image().equals(snapshot.image())) {
            throw new ApiException(409, "RETRY_INPUT_UNAVAILABLE", "参考素材已改变，请重新选择");
        }
        return verifiedBytes(snapshot.version(), original.image());
    }

    public byte[] asset(String kind, String version, String filename) {
        Image image =
                catalog(version).stream()
                        .filter(
                                item ->
                                        item.kind().equals(kind)
                                                && item.image().filename().equals(filename))
                        .map(Item::image)
                        .findFirst()
                        .orElseThrow(StudioCatalogService::missing);
        return verifiedBytes(version, image);
    }

    String previewObjectKey(String kind, String version, String filename) {
        if (!currentVersion.equals(version)) throw missing();
        Image image =
                catalog(version).stream()
                        .filter(
                                item ->
                                        item.active()
                                                && item.kind().equals(kind)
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
        if (!manifest.exists() && !currentVersion.equals(version)) throw missing();
        try (var input = manifest.getInputStream()) {
            var entries = List.of(JSON.readValue(input, Item[].class));
            var keys = new HashSet<String>();
            var files = new HashSet<String>();
            for (var item : entries) {
                if (!version.equals(item.version())
                        || !valid(item)
                        || !keys.add(item.kind() + "/" + item.key())
                        || !files.add(item.image().filename())) throw unavailable();
                if (item.active() && "TEMPLATE".equals(item.kind())) {
                    if (!Set.of("FULL_BODY", "PORTRAIT")
                            .contains(item.presets().get("composition"))) throw unavailable();
                    item.roleDescriptions("hair");
                    item.roleDescriptions("clothing");
                }
                verifiedBytes(version, item.image());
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
                && item.presets().keySet().equals(PRESET_FIELDS.get(item.kind()))
                && item.presets().values().stream().noneMatch(String::isBlank)
                && image.filename().matches("[a-zA-Z0-9][a-zA-Z0-9_-]{0,99}\\.(png|jpg|jpeg|webp)")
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
        return new ApiException(503, "STUDIO_CATALOG_UNAVAILABLE", "工作室素材暂不可用");
    }
}
