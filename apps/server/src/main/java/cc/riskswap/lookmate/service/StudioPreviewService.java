package cc.riskswap.lookmate.service;

import static cc.riskswap.lookmate.service.GenerationService.list;
import static cc.riskswap.lookmate.service.GenerationService.map;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.param.StudioParameters;
import cc.riskswap.lookmate.config.GenerationProperties;
import cc.riskswap.lookmate.dao.entity.*;
import cc.riskswap.lookmate.dao.mapper.PersonPhotoMapper;
import cc.riskswap.lookmate.dao.mapper.StudioPreviewMapper;
import cc.riskswap.lookmate.integration.ai.ModelProtocols;
import cc.riskswap.lookmate.service.StudioWardrobeService.Garment;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
public class StudioPreviewService {
    private static final String DEFAULT_SIZE = "768x1024";
    private static final Pattern PIXELS = Pattern.compile("([1-9][0-9]{0,8})x([1-9][0-9]{0,8})");
    private static final List<String> PORTRAIT =
            List.of("PORTRAIT", "LEFT_FACE", "RIGHT_FACE", "FULL_BODY", "SIDE_BODY", "SUPPLEMENT");
    private static final List<String> BODY =
            List.of("PORTRAIT", "FULL_BODY", "SIDE_BODY", "LEFT_FACE", "RIGHT_FACE", "SUPPLEMENT");
    private final StudioPreviewMapper files;
    private final PersonPhotoMapper photos;
    private final PersonService people;
    private final PersonProfileService profiles;
    private final StudioWardrobeService wardrobe;
    private final HairstyleCatalogService hairstyles;
    private final OutfitInspirationCatalogService inspirations;
    private final GenerationService generation;
    private final GenerationProperties properties;
    private final ObjectMapper json;
    private final Clock clock;
    private final PlatformTransactionManager transactions;
    private final StudioRoleService roles;
    private final StudioPresetService presets;
    private final StudioSourceService continued;

    public record Prepared(Map<String, Object> snapshot, Map<String, Object> config) {}

    public Map<String, Object> capabilities() {
        var limits = new LinkedHashMap<String, Integer>();
        for (var angle : BODY) limits.put(angle, "SUPPLEMENT".equals(angle) ? 5 : 1);
        var budgets = generation.budgets();
        var counts = outputCounts();
        int capacity =
                Math.min(
                        (int) budgets.get("planningMaxImages"),
                        (int) budgets.get("imageMaxImages"));
        return Map.of(
                "maxParticipants",
                participantLimit(),
                "outputCounts",
                counts,
                "ratios",
                List.of("3:4"),
                "angleLimits",
                limits,
                "maxReferenceImages",
                Math.max(0, capacity),
                "configVersion",
                generation.digest(List.of(budgets, participantLimit(), counts)));
    }

    public Map<String, Object> normalize(Map<String, Object> input) {
        return StudioParameters.normalize(input);
    }

    public Map<String, Object> preview(Long user, Map<String, Object> body) {
        var input = normalize(body);
        var warnings = new ArrayList<String>();
        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        var prepared =
                Objects.requireNonNull(read.execute(status -> prepare(user, input, warnings)));
        // Reading files and recognizing roles may involve network I/O. All database reads have
        // finished.
        var references = resolve(user, prepared, true);
        var members = list(prepared.snapshot().get("participants"));
        var participants = new ArrayList<Map<String, Object>>();
        for (var actor : list(input.get("participants"))) {
            var member = members.get(participants.size());
            var p = new LinkedHashMap<>(actor);
            p.put("name", map(member.get("person")).get("name"));
            p.put("photos", member.get("photos"));
            p.put("items", member.get("items"));
            participants.add(p);
        }
        var expiry = clock.instant().plusSeconds(properties.getPreviewSeconds()).getEpochSecond();
        var response = new LinkedHashMap<String, Object>();
        response.put("previewToken", token(user, prepared, expiry));
        response.put("expiresAt", Instant.ofEpochSecond(expiry).toString());
        response.put("participants", participants);
        response.put("referenceSummary", references);
        response.put("frame", input.get("frame"));
        if (input.containsKey("template")) response.put("template", input.get("template"));
        if (input.containsKey("source")) {
            var source = new LinkedHashMap<>(map(input.get("source")));
            source.put("outputFileId", map(prepared.snapshot().get("source")).get("fileId"));
            response.put("source", source);
        }
        response.put("output", input.get("output"));
        response.put("warnings", warnings);
        return response;
    }

    private List<Map<String, Object>> resolve(Long user, Prepared prepared, boolean preview) {
        var snapshot = prepared.snapshot();
        var summary = roles.resolve(user, map(snapshot.get("input")), prepared.config(), preview);
        snapshot.put("references", StudioRoleService.withoutTokens(summary));
        if (json.writeValueAsString(snapshot).length() > properties.getMaxTextChars())
            throw new ApiException(422, "REFERENCE_BUDGET_EXCEEDED", "设计资料过长，请精简要求");
        return summary;
    }

    private List<Integer> outputCounts() {
        int max = Math.max(1, properties.getMaxShots());
        return StudioParameters.OUTPUT_COUNTS.stream().filter(count -> count <= max).toList();
    }

    private int participantLimit() {
        return Math.clamp(properties.getMaxParticipants(), 1, 4);
    }

    /** The admission transaction already holds the user lock; rebuild the exact input before retaining files. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Prepared verify(Long user, Map<String, Object> body, String token) {
        if (token == null || !token.matches("[0-9]{1,18}\\.[a-zA-Z0-9_-]{43}")) throw stale();
        long expiry = Long.parseLong(token.substring(0, token.indexOf('.')));
        if (expiry <= clock.instant().getEpochSecond()) throw stale();
        var prepared = prepare(user, normalize(body), new ArrayList<>());
        resolve(user, prepared, false);
        if (!MessageDigest.isEqual(
                token(user, prepared, expiry).getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8))) throw stale();
        return prepared;
    }

    private String token(Long user, Prepared prepared, long expiry) {
        String hash =
                generation.digest(
                        List.of(
                                "studio-v4",
                                user.toString(),
                                expiry,
                                prepared.snapshot(),
                                prepared.config()));
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(
                    new SecretKeySpec(
                            properties.getPreviewSecret().getBytes(StandardCharsets.UTF_8),
                            "HmacSHA256"));
            return expiry
                    + "."
                    + Base64.getUrlEncoder()
                            .withoutPadding()
                            .encodeToString(mac.doFinal(hash.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("工作室签名不可用", e);
        }
    }

    private Prepared prepare(Long user, Map<String, Object> input, List<String> warnings) {
        var counts = outputCounts();
        if (input.containsKey("output") && !counts.contains(map(input.get("output")).get("count")))
            throw ApiException.invalidField(
                    "output.count", "当前最多可生成 " + counts.getLast() + " 张图片，请重新选择");
        var sources = presets.expand(input, warnings);
        var selectedSource =
                input.containsKey("source") ? continued.expand(user, input, warnings) : null;
        boolean evaluation = "OUTFIT_EVALUATION".equals(input.get("kind"));
        boolean closeup = "PORTRAIT".equals(map(input.get("frame")).get("composition"));
        var actors = list(input.get("participants"));
        if (actors.size() > participantLimit())
            throw new ApiException(
                    400, "INVALID_ARGUMENT", "本次最多支持 " + participantLimit() + " 位出镜人物");
        if (properties.getPreviewSecret() == null
                || properties.getPreviewSecret().length() < 32
                || properties.getPreviewSeconds() < 1)
            throw new ApiException(503, "GENERATION_UNAVAILABLE", "预览尚未配置");
        generation.requireAvailable(evaluation);
        var config = generation.configuration(closeup ? "HAIRSTYLE" : "OVERALL");
        if (!evaluation) applyImageSize(config);
        // A template with a composition reference and no explicit crop follows the reference.
        if (!map(input.get("frame")).containsKey("composition")) config.remove("compositionType");
        config.put("promptVersion", StudioEngine.PROMPT_VERSION);
        config.put("maxParticipants", participantLimit());
        config.put("outputCounts", counts);
        var capacity = new Capacity(config, evaluation);
        var references = list(input.get("references"));
        if (selectedSource != null) capacity.require(1, selectedSource.bytes());
        for (var field : List.of("scene", "pose")) {
            if (map(sources.get(field)).get("referenceBytes") instanceof Number bytes)
                capacity.require(1, bytes.longValue());
        }
        reserveReferences(user, references, capacity);
        var members = new ArrayList<Member>();
        for (var actor : actors) {
            var person = people.requireActive(user, Long.valueOf((String) actor.get("personId")));
            if (!person.getVersion().toString().equals(actor.get("version")))
                throw new ApiException(
                        409, "VERSION_CONFLICT", person.getName() + " 的资料已变更，请刷新后重新预览");
            capacity.name = person.getName();
            var data = new LinkedHashMap<String, Object>();
            data.put("roleKey", actor.get("roleKey"));
            data.put("person", profile(user, person, actor));
            var available = usablePhotos(user, person, evaluation, closeup, capacity);
            var clothing = map(actor.get("clothing"));
            catalog(map(actor.get("hair")), map(clothing.get("inspiration")), data, capacity);
            var selection =
                    selectedSource != null && "SOURCE".equals(clothing.get("mode"))
                            ? new StudioWardrobeService.Selection(
                                    selectedSource.garments().get(actor.get("roleKey")),
                                    List.of(),
                                    false)
                            : wardrobe.select(user, person.getId(), clothing, evaluation);
            var selected = new ArrayList<>(selection.required());
            for (var garment : selected) capacity.requireGarment(garment);
            var chosen = new ArrayList<Map<String, Object>>();
            if (!available.isEmpty()) chosen.add(available.getFirst().value());
            members.add(
                    new Member(
                            person.getName(),
                            data,
                            available,
                            chosen,
                            selection,
                            selected,
                            selection.candidates().iterator()));
        }
        // Spend the common budget only after reserving all identities and required images.
        for (var member : members) {
            if (!member.selection.complete(member.selected)) {
                capacity.name = member.name;
                complete(member.name, member.selection.candidates(), member.selected, capacity);
            }
        }
        for (int i = 1; i < 3; i++) {
            for (var member : members) {
                if (i >= member.available.size()) continue;
                var photo = member.available.get(i);
                if (capacity.take(1, photo.bytes())) member.chosen.add(photo.value());
            }
        }
        for (var member : members) {
            if (member.chosen.size() < Math.min(3, member.available.size()))
                warnings.add(member.name + " 已按图片容量减少补充照片");
        }
        // Each turn gives one actual option, skipping garments already reserved to complete a look.
        boolean added;
        do {
            added = false;
            for (var member : members) {
                if (member.selected.size() >= properties.getCandidateTarget()) continue;
                while (member.candidates.hasNext()) {
                    var item = member.candidates.next();
                    if (member.selected.contains(item) || !capacity.takeGarment(item)) continue;
                    member.selected.add(item);
                    added = true;
                    break;
                }
            }
        } while (added);
        var snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("schemaVersion", 4);
        snapshot.put("input", input);
        if (selectedSource != null) snapshot.put("source", selectedSource.snapshot());
        if (!sources.isEmpty()) snapshot.put("catalogSources", sources);
        snapshot.put("participants", members.stream().map(Member::freeze).toList());
        return new Prepared(snapshot, config);
    }

    private record Member(
            String name,
            Map<String, Object> data,
            List<Photo> available,
            List<Map<String, Object>> chosen,
            StudioWardrobeService.Selection selection,
            List<Garment> selected,
            Iterator<Garment> candidates) {
        Map<String, Object> freeze() {
            data.put("photos", chosen);
            data.put("items", selected.stream().map(Garment::description).toList());
            return data;
        }
    }

    private static void applyImageSize(Map<String, Object> config) {
        var parameters = map(config.get("imageParameters"));
        var key =
                ModelProtocols.SILICONFLOW_IMAGES.equals(config.get("imageProtocol"))
                        ? "image_size"
                        : "size";
        var value = parameters.computeIfAbsent(key, ignored -> DEFAULT_SIZE);
        var dimensions = PIXELS.matcher(value instanceof String size ? size : "");
        if (!dimensions.matches()
                || Long.parseLong(dimensions.group(1)) * 4
                        != Long.parseLong(dimensions.group(2)) * 3)
            throw new ApiException(503, "GENERATION_UNAVAILABLE", "当前图片尺寸配置不符合形象设计要求的 3:4 比例");
    }

    private Map<String, Object> profile(Long user, PersonRow row, Map<String, Object> participant) {
        var profile = profiles.get(user, row.getId());
        var value = new LinkedHashMap<String, Object>();
        value.put("id", row.getId().toString());
        value.put("name", row.getName());
        value.put("version", row.getVersion().toString());
        value.put("gender", row.getGender());
        if (row.getBirthDate() != null)
            value.put(
                    "age",
                    Period.between(
                                    row.getBirthDate(),
                                    LocalDate.now(clock.withZone(ZoneId.of("Asia/Shanghai"))))
                            .getYears());
        value.put("preferences", profile.getPreferences());
        if (Boolean.TRUE.equals(participant.get("useMeasurements"))) {
            if (profile.getCurrentMeasurement() == null)
                throw new ApiException(422, "MEASUREMENT_REQUIRED", row.getName() + " 尚未填写尺寸");
            var sizes = json.convertValue(profile.getCurrentMeasurement(), Map.class);
            for (var field : List.of("id", "createdAt", "updatedAt", "current"))
                sizes.remove(field);
            value.put("measurements", sizes);
        }
        return value;
    }

    private void catalog(
            Map<String, Object> hair,
            Map<String, Object> style,
            Map<String, Object> snapshot,
            Capacity capacity) {
        if ("CATALOG".equals(hair.get("mode"))) {
            var selected =
                    hairstyles.select((String) hair.get("key"), (String) hair.get("version"));
            if (capacity.catalog.add("hair:" + hair.get("key")))
                capacity.require(
                        list(selected.get("images")).size(), hairstyles.referenceBytes(selected));
            snapshot.put("hairstyle", selected);
        }
        if (!style.isEmpty()) {
            var selected =
                    inspirations.select((String) style.get("key"), (String) style.get("version"));
            if (capacity.catalog.add("style:" + style.get("key")))
                capacity.planningOnly(inspirations.referenceBytes(selected));
            snapshot.put("outfitInspiration", selected);
        }
    }

    private record Photo(Map<String, Object> value, long bytes) {}

    private void reserveReferences(
            Long user, List<Map<String, Object>> references, Capacity capacity) {
        if (references.isEmpty()) return;
        var ids = references.stream().map(ref -> Long.valueOf((String) ref.get("fileId"))).toList();
        var assets =
                files.files(user, ids).stream()
                        .collect(Collectors.toMap(FileAssetRow::getId, Function.identity()));
        for (var ref : references) {
            var file = assets.get(Long.valueOf((String) ref.get("fileId")));
            if (file == null || file.getPersonId() != null || !"REFERENCE".equals(file.getScope()))
                throw new ApiException(404, "FILE_NOT_FOUND", "参考图不存在");
            if (!FileReferenceService.usable(file))
                throw new ApiException(409, "PREVIEW_STALE", "参考图已失效，请重新上传");
            capacity.require(1, file.getSizeBytes());
        }
    }

    private List<Photo> usablePhotos(
            Long user, PersonRow person, boolean evaluation, boolean closeup, Capacity capacity) {
        if (evaluation) return List.of();
        var order = closeup ? PORTRAIT : BODY;
        var rows =
                photos.list(user, person.getId()).stream()
                        .filter(p -> order.contains(p.getAngle()))
                        .sorted(
                                Comparator.comparingInt(
                                                (PersonPhotoRow p) -> order.indexOf(p.getAngle()))
                                        .thenComparing(PersonPhotoRow::getPosition)
                                        .thenComparing(PersonPhotoRow::getId))
                        .toList();
        if (person.getPhotoConsentAt() == null || rows.isEmpty()) throw missingPhoto(person);
        var ids = rows.stream().map(PersonPhotoRow::getFileId).collect(Collectors.toSet());

        var assets =
                files.files(user, ids).stream()
                        .collect(Collectors.toMap(FileAssetRow::getId, Function.identity()));
        var available = new ArrayList<Photo>();
        for (var row : rows) {
            var f = assets.get(row.getFileId());
            if (f == null
                    || !"PERSON_PHOTO".equals(f.getScope())
                    || !person.getId().equals(f.getPersonId())
                    || !"READY".equals(f.getStatus())
                    || !FileReferenceService.usable(f)) continue;
            available.add(
                    new Photo(
                            Map.of("fileId", row.getFileId().toString(), "angle", row.getAngle()),
                            f.getSizeBytes()));
        }
        if (available.isEmpty()) throw missingPhoto(person);
        capacity.require(1, available.getFirst().bytes());
        return available;
    }

    private static ApiException missingPhoto(PersonRow person) {
        return new ApiException(
                422, "PERSON_PHOTO_REQUIRED", person.getName() + " 缺少可用照片，请先到人物档案添加");
    }

    /** Reserve enough room for a real outfit before spending spare slots on extra angles or candidates. */
    private static void complete(
            String name, List<Garment> candidates, List<Garment> selected, Capacity capacity) {
        var needed = new LinkedHashSet<>(List.of("TOP", "BOTTOM"));
        selected.forEach(g -> needed.remove(g.category()));
        var lightest = new HashMap<String, Garment>();
        for (var c : candidates)
            lightest.merge(c.category(), c, (a, b) -> a.bytes() <= b.bytes() ? a : b);
        var dress = lightest.get("DRESS");
        if (dress != null && capacity.takeGarment(dress)) {
            selected.add(dress);
            return;
        }
        if (!lightest.keySet().containsAll(needed)) {
            if (dress != null) throw capacity.exceeded();
            throw new ApiException(
                    422, "WARDROBE_INCOMPLETE", name + " 缺少完整穿搭，请补充上装和下装、连衣裙，或改用 AI");
        }
        for (String code : needed) {
            var item = lightest.get(code);
            capacity.requireGarment(item);
            selected.add(item);
        }
    }

    private static ApiException stale() {
        return new ApiException(409, "PREVIEW_STALE", "预览已过期或资料已变更，请重新预览");
    }

    private static final class Capacity {
        private String name = "共同画面";
        private final Set<String> catalog = new HashSet<>();
        private final Set<Object> garments = new HashSet<>();

        boolean takeGarment(Garment garment) {
            var id = garment.description().get("fileId");
            if (garments.contains(id)) return true;
            if (!take(1, garment.bytes())) return false;
            garments.add(id);
            return true;
        }

        void requireGarment(Garment garment) {
            if (!takeGarment(garment)) throw exceeded();
        }

        private int planning, image;
        private long bytes;

        Capacity(Map<String, Object> config, boolean evaluation) {
            planning = (int) config.get("planningMaxImages");
            image = evaluation ? Integer.MAX_VALUE : (int) config.get("imageMaxImages");
            bytes = ((Number) config.get("maxInputBytes")).longValue();
        }

        void planningOnly(long size) {
            if (--planning < 0 || (bytes -= size) < 0) throw exceeded();
        }

        void require(int count, long size) {
            if (!take(count, size)) throw exceeded();
        }

        boolean take(int count, long size) {
            if (count > planning || count > image || size > bytes) return false;
            planning -= count;
            image -= count;
            bytes -= size;
            return true;
        }

        ApiException exceeded() {
            return new ApiException(
                    422, "REFERENCE_BUDGET_EXCEEDED", name + " 的照片、必穿衣物和参考图超出图片容量，请减少必需图片");
        }
    }
}
