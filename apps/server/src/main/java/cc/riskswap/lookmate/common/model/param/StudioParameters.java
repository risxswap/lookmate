package cc.riskswap.lookmate.common.model.param;

import static cc.riskswap.lookmate.common.exception.ApiException.invalidField;

import cc.riskswap.lookmate.common.exception.ApiException;
import java.util.*;
import java.util.function.Supplier;

/** Normalization is independent of mutable account state so a replay can be checked first. */
public final class StudioParameters {
    public static final List<Integer> OUTPUT_COUNTS = List.of(1, 2, 4, 6);

    private StudioParameters() {}

    public static Map<String, Object> normalize(Map<String, Object> body) {
        if (body == null
                || !Set.of(
                                "kind",
                                "origin",
                                "template",
                                "source",
                                "participants",
                                "references",
                                "frame",
                                "output",
                                "requirements")
                        .containsAll(body.keySet())) throw invalidField("input", "包含未定义的设计字段");
        var kind = choice("kind", body.get("kind"), "STUDIO", "OUTFIT_EVALUATION", "OUTFIT_TRY_ON");
        boolean evaluation = kind.equals("OUTFIT_EVALUATION");
        var input = new LinkedHashMap<String, Object>();
        input.put("kind", kind);
        var origin =
                choice("origin", body.get("origin"), "FREE", "REFERENCE", "TEMPLATE", "CONTINUE");
        input.put("origin", origin);
        boolean continuation = "CONTINUE".equals(origin);
        boolean inherit = continuation || "TEMPLATE".equals(origin);
        if (continuation) {
            if (!"STUDIO".equals(kind)) throw invalidField("origin", "仅形象设计支持「继续设计」");
            input.put(
                    "source",
                    at(
                            "source",
                            () -> {
                                var source = object(body.get("source"));
                                fields(source, "groupId", "shotId");
                                id("groupId", source.get("groupId"));
                                id("shotId", source.get("shotId"));
                                return source;
                            }));
        } else if (body.containsKey("source")) throw invalidField("source", "请核对用于继续设计的原图");
        if ("TEMPLATE".equals(origin)) {
            if (!"STUDIO".equals(kind)) throw invalidField("origin", "仅形象设计可使用写真模板");
            input.put(
                    "template",
                    at(
                            "template",
                            () -> {
                                var template = object(body.get("template"));
                                fields(template, "key", "version");
                                catalog(template, "");
                                return template;
                            }));
        } else if (body.containsKey("template")) throw invalidField("template", "请核对模板来源");
        if (!(body.get("participants") instanceof List<?> raw) || raw.isEmpty() || raw.size() > 4)
            throw invalidField("participants", "请选择 1 至 4 位出镜人物");
        if (!"STUDIO".equals(kind) && raw.size() != 1)
            throw invalidField("participants", "常用搭配只支持一位人物");
        var actors = new ArrayList<Map<String, Object>>();
        var roleKeys = new HashSet<String>();
        var people = new HashSet<Object>();
        for (var entry : raw) {
            String path = "participants[" + actors.size() + "]";
            var actor = at(path, () -> participant(object(entry), kind, inherit));
            if (!roleKeys.add((String) actor.get("roleKey")))
                throw invalidField(path + ".roleKey", "出镜人物或角色不能重复");
            if (!people.add(actor.get("personId")))
                throw invalidField(path + ".personId", "出镜人物或角色不能重复");
            actors.add(actor);
        }
        for (int i = 0; i < actors.size(); i++) {
            var actor = actors.get(i);
            if (actor.containsKey("gazeTargetRoleKey")) {
                var target = actor.get("gazeTargetRoleKey");
                if (!roleKeys.contains(target)
                        || target.equals(actor.get("roleKey"))
                        || actor.containsKey("gaze"))
                    throw invalidField(
                            "participants[" + i + "].gazeTargetRoleKey", "请选择另一位出镜人物作为视线目标");
            }
        }
        input.put("participants", actors);
        var frame =
                at(
                        "frame",
                        () ->
                                frame(
                                        object(body.getOrDefault("frame", Map.of())),
                                        roleKeys,
                                        inherit));
        input.put("frame", frame);
        var references = references(body, actors, frame);
        if ("REFERENCE".equals(input.get("origin")) && references.isEmpty())
            throw invalidField("references", "请选择参考图片");
        input.put("references", references);
        if (evaluation) {
            var actor = actors.getFirst();
            var message = "文字评价只需选择搭配";
            if (body.containsKey("output")) throw invalidField("output", message);
            if (!references.isEmpty()) throw invalidField("references", message);
            for (var field : List.of("scene", "pose"))
                if (frame.containsKey(field)) throw invalidField("frame." + field, message);
            for (var field : List.of("expression", "gaze"))
                if (actor.containsKey(field))
                    throw invalidField("participants[0]." + field, message);
            if (!"KEEP".equals(object(actor.get("hair")).get("mode")))
                throw invalidField("participants[0].hair", message);
            if (!"REAL".equals(object(actor.get("beauty")).get("mode")))
                throw invalidField("participants[0].beauty", message);
        } else {
            var output = at("output", () -> object(body.getOrDefault("output", Map.of())));
            if (!Set.of("count", "variation").containsAll(output.keySet()))
                throw invalidField("output", "包含未定义的设计字段");
            if (!(output.getOrDefault("count", 1) instanceof Integer count)
                    || !OUTPUT_COUNTS.contains(count))
                throw invalidField("output.count", "请选择生成 1、2、4 或 6 张图片");
            if (count == 1) {
                if (output.containsKey("variation"))
                    throw invalidField("output.variation", "只生成一张图片时无需选择组图方式");
                input.put("output", Map.of("count", 1));
            } else {
                if (!"STUDIO".equals(kind)) throw invalidField("output.count", "搭配上身图只支持一张");
                String variation =
                        choice(
                                "output.variation",
                                output.get("variation"),
                                "SAME_PLAN",
                                "POSE_VARIANTS",
                                "FREE_SERIES");
                input.put("output", Map.of("count", count, "variation", variation));
            }
        }
        if (body.containsKey("requirements")) input.put("requirements", body.get("requirements"));
        optionalText(input, "requirements", 2000);
        return input;
    }

    private static Map<String, Object> frame(
            Map<String, Object> frame, Set<String> roleKeys, boolean inherit) {
        fields(frame, "composition", "ratio", "scene", "pose");
        if (!inherit || frame.containsKey("composition"))
            frame.put(
                    "composition",
                    choice(
                            "composition",
                            frame.getOrDefault("composition", "FULL_BODY"),
                            "PORTRAIT",
                            "FULL_BODY"));
        frame.put("ratio", choice("ratio", frame.getOrDefault("ratio", "3:4"), "3:4"));
        for (var field : List.of("scene", "pose")) {
            if (!frame.containsKey(field)) continue;
            var setting = at(field, () -> object(frame.get(field)));
            var mode =
                    choice(
                            field + ".mode",
                            setting.get("mode"),
                            "AI",
                            "TEXT",
                            "KEEP",
                            "REFERENCE",
                            "CATALOG");
            if (mode.equals("TEXT")) {
                fields(setting, "mode", "description");
                optionalText(setting, "description", 1000, field + ".");
                if (!setting.containsKey("description"))
                    throw invalidField(field + ".description", "请填写场景或动作说明");
            } else if (mode.equals("CATALOG")) {
                if (field.equals("pose") && setting.containsKey("roleOrder")) {
                    fields(setting, "mode", "key", "version", "roleOrder");
                    if (!(setting.get("roleOrder") instanceof List<?> order)
                            || order.size() != roleKeys.size()
                            || !roleKeys.equals(new HashSet<>(order)))
                        throw invalidField("pose.roleOrder", "请为每个动作位置选择一位不同的出镜人物");
                    setting.put("roleOrder", List.copyOf(order));
                } else fields(setting, "mode", "key", "version");
                catalog(setting, field + ".");
            } else fields(setting, "mode");
            if (field.equals("scene") && mode.equals("KEEP") && roleKeys.size() > 1)
                throw invalidField(field, "多人需要选择共同背景，不能同时保留多张原图背景");
            frame.put(field, setting);
        }
        return frame;
    }

    private static Map<String, Object> participant(
            Map<String, Object> participant, String kind, boolean inherit) {
        fields(
                participant,
                "personId",
                "version",
                "roleKey",
                "photos",
                "hair",
                "clothing",
                "beauty",
                "expression",
                "gaze",
                "gazeTargetRoleKey",
                "useMeasurements");
        id("personId", participant.get("personId"));
        at("version", () -> PersonParameters.version(participant.get("version")));
        if (!(participant.get("roleKey") instanceof String key)
                || !key.matches("[a-zA-Z][a-zA-Z0-9_-]{0,31}"))
            throw invalidField("roleKey", "人物角色无效");
        if (!(participant.getOrDefault("useMeasurements", false) instanceof Boolean measurements))
            throw invalidField("useMeasurements", "是否使用尺寸的格式不正确");
        if (!measurements) participant.remove("useMeasurements");
        var photos =
                at(
                        "photos",
                        () -> object(participant.getOrDefault("photos", Map.of("mode", "AUTO"))));
        fields(photos, "mode");
        choice("photos.mode", photos.get("mode"), "AUTO");
        if (!inherit || participant.containsKey("hair")) {
            participant.put(
                    "hair",
                    at(
                            "hair",
                            () ->
                                    style(
                                            participant,
                                            "hair",
                                            "KEEP",
                                            "CATALOG",
                                            "AI",
                                            "REFERENCE")));
        }
        var beauty =
                at(
                        "beauty",
                        () -> style(participant, "beauty", "REAL", "NATURAL", "RETOUCH", "CUSTOM"));
        if (!inherit || participant.containsKey("clothing")) {
            var clothing = at("clothing", () -> clothing(participant));
            if (!kind.equals("STUDIO") && !"FIXED".equals(clothing.get("mode")))
                throw invalidField("clothing", "请选择常用搭配");
            participant.put("clothing", clothing);
        }
        participant.put("photos", photos);
        participant.put("beauty", beauty);
        for (var field : List.of("expression", "gaze")) optionalText(participant, field, 200);
        return participant;
    }

    private static Map<String, Object> style(
            Map<String, Object> participant, String field, String... modes) {
        var style = object(participant.getOrDefault(field, Map.of("mode", modes[0])));
        var mode = choice("mode", style.get("mode"), modes);
        switch (mode) {
            case "CATALOG" -> {
                fields(style, "mode", "key", "version");
                catalog(style, "");
            }
            case "AI", "CUSTOM" -> {
                fields(style, "mode", "description");
                optionalText(style, "description", 1000);
                if (mode.equals("CUSTOM") && !style.containsKey("description"))
                    throw invalidField("description", "请补充自定义美化要求");
            }
            default -> fields(style, "mode");
        }
        return style;
    }

    private static Map<String, Object> clothing(Map<String, Object> participant) {
        var clothing = object(participant.getOrDefault("clothing", Map.of("mode", "KEEP")));
        switch (choice(
                "mode", clothing.get("mode"), "KEEP", "WARDROBE", "FIXED", "REFERENCE", "AI")) {
            case "WARDROBE" -> {
                fields(
                        clothing,
                        "mode",
                        "requiredItems",
                        "requiredDressIds",
                        "fillMode",
                        "inspiration");
                String fill =
                        choice(
                                "fillMode",
                                clothing.getOrDefault("fillMode", "WARDROBE"),
                                "AI",
                                "WARDROBE");
                clothing.put("fillMode", fill);
                boolean brief = clothing.containsKey("requiredDressIds");
                if (brief && clothing.containsKey("requiredItems")) throw invalid("必穿单品请使用一种指定方式");
                String field = brief ? "requiredDressIds" : "requiredItems";
                if (!(clothing.getOrDefault(field, List.of()) instanceof List<?> items)
                        || items.size() > 32) throw invalidField(field, "指定的衣物过多或格式不正确");
                var unique = new HashSet<String>();
                for (Object raw : items) {
                    String path = field + "[" + unique.size() + "]";
                    String dress;
                    if (brief) dress = id(path, raw);
                    else {
                        var item = at(path, () -> object(raw));
                        fields(item, "ownerPersonId", "dressId", "version");
                        id(path + ".ownerPersonId", item.get("ownerPersonId"));
                        dress = id(path + ".dressId", item.get("dressId"));
                        at(path + ".version", () -> PersonParameters.version(item.get("version")));
                    }
                    if (!unique.add(dress)) throw invalidField(path, "请勿重复选择同一件衣物");
                }
                if (items.isEmpty()) {
                    clothing.remove(field);
                    if (fill.equals("AI")) throw invalidField(field, "由 AI 补齐时请先指定必穿单品");
                }
                if (clothing.containsKey("inspiration")) {
                    var ref = at("inspiration", () -> object(clothing.get("inspiration")));
                    fields(ref, "key", "version");
                    catalog(ref, "inspiration.");
                }
            }
            case "FIXED" -> {
                fields(clothing, "mode", "outfitId", "revision");
                id("outfitId", clothing.get("outfitId"));
                at("revision", () -> PersonParameters.version(clothing.get("revision")));
            }
            case "AI" -> {
                fields(clothing, "mode", "description");
                optionalText(clothing, "description", 1000);
            }
            default -> fields(clothing, "mode");
        }
        return clothing;
    }

    /** Expiry and signature do not change the intent of an idempotent submission. */
    public static Map<String, Object> forDigest(Map<String, Object> normalized) {
        var result = new LinkedHashMap<>(normalized);
        var refs = new ArrayList<Map<String, Object>>();
        for (var entry : (List<?>) normalized.get("references")) {
            var ref = object(entry);
            ref.remove("roleToken");
            refs.add(ref);
        }
        result.put("references", refs);
        return result;
    }

    private static final Set<String> SHARED = Set.of("SCENE", "LIGHT", "COMPOSITION");
    private static final Set<String> LOCAL = Set.of("POSE", "EXPRESSION", "HAIR", "CLOTHING");

    private static List<Map<String, Object>> references(
            Map<String, Object> body, List<Map<String, Object>> actors, Map<String, Object> frame) {
        if (!(body.getOrDefault("references", List.of()) instanceof List<?> refs)
                || refs.size() > SHARED.size() + LOCAL.size() * actors.size())
            throw invalidField("references", "请核对参考图数量");
        var ids = new HashSet<String>();
        var result = new ArrayList<Map<String, Object>>();
        var shared = new HashSet<String>();
        var assigned = new HashMap<String, Set<String>>();
        for (var actor : actors) {
            String key = (String) actor.get("roleKey");
            assigned.put(key, new HashSet<>());
        }
        for (var raw : refs) {
            var ref =
                    at(
                            "references[" + result.size() + "]",
                            () -> reference(raw, actors, ids, shared, assigned));
            result.add(ref);
        }
        for (int i = 0; i < actors.size(); i++) {
            var actor = actors.get(i);
            var used = assigned.get((String) actor.get("roleKey"));
            for (var field : List.of("hair", "clothing")) {
                if (isReference(actor, field) != used.contains(field.toUpperCase(Locale.ROOT)))
                    throw invalidField("participants[" + i + "]." + field, "请为每位出镜人物上传对应的发型或穿搭参考图");
            }
        }
        if (shared.contains("SCENE") != isReference(frame, "scene"))
            throw invalidField("frame.scene", "请核对场景与参考图用途，避免冲突");
        if (assigned.values().stream().anyMatch(uses -> uses.contains("POSE"))
                != isReference(frame, "pose")) throw invalidField("frame.pose", "请核对动作与参考图用途，避免冲突");
        return result;
    }

    private static Map<String, Object> reference(
            Object raw,
            List<Map<String, Object>> actors,
            Set<String> ids,
            Set<String> shared,
            Map<String, Set<String>> assigned) {
        var value = object(raw);

        fields(value, "fileId", "uses", "sceneMode", "targetRoleKeys", "bindings", "roleToken");
        if (!ids.add(id("fileId", value.get("fileId"))))
            throw invalidField("fileId", "同一张图请合并勾选参考用途");
        var uses = at("uses", () -> uniqueStrings(value.get("uses"), 7));
        value.put("uses", uses);
        for (var use : uses) {
            if (SHARED.contains(use)) {
                if (!shared.add(use)) throw invalidField("uses", "共同画面同一用途只能指定一张图");
            } else if (!LOCAL.contains(use)) throw invalidField("uses", "参考图用途不正确");
        }
        if (uses.contains("SCENE"))
            choice("sceneMode", value.get("sceneMode"), "PRESERVE", "RECREATE");
        else if (value.containsKey("sceneMode")) throw invalidField("sceneMode", "未选场景背景时不能指定场景用法");
        if (value.containsKey("targetRoleKeys")) {
            var targets =
                    at(
                            "targetRoleKeys",
                            () -> uniqueStrings(value.get("targetRoleKeys"), actors.size()));
            if (!assigned.keySet().containsAll(targets))
                throw invalidField("targetRoleKeys", "参考图目标人物无效");
            value.put("targetRoleKeys", targets);
        }
        var expected = at("uses", () -> targets(value, actors));
        for (var entry : expected.entrySet()) {
            for (var use : entry.getValue())
                if (!assigned.get(entry.getKey()).add(use))
                    throw invalidField("uses", "同一人物的同一用途不能指定多张图");
        }
        if (value.containsKey("bindings") || value.containsKey("roleToken")) {
            if (actors.size() == 1
                    || expected.isEmpty()
                    || !(value.get("roleToken") instanceof String token)
                    || token.isBlank()
                    || token.length() > 4096) throw invalidField("roleToken", "参考图角色信息无效，请重新预览");
            value.put("bindings", at("bindings", () -> bindings(value.get("bindings"), expected)));
        }
        return value;
    }

    private static boolean isReference(Map<String, Object> container, String field) {
        return container.get(field) instanceof Map<?, ?> style
                && "REFERENCE".equals(style.get("mode"));
    }

    /** Keep participant order when suggesting the initial assignment. */
    public static Map<String, Set<String>> targets(
            Map<String, Object> ref, List<Map<String, Object>> actors) {
        var result = new LinkedHashMap<String, Set<String>>();
        var explicit = ref.get("targetRoleKeys") instanceof List<?> list ? list : null;
        var uses = (List<?>) ref.get("uses");
        var remaining = new HashSet<>(uses);
        remaining.removeAll(SHARED);
        for (var actor : actors) {
            var key = (String) actor.get("roleKey");
            if (explicit != null && !explicit.contains(key)) continue;
            var selected = new TreeSet<String>();
            for (var use : LOCAL) {
                if (!uses.contains(use)) continue;
                if ((use.equals("HAIR") || use.equals("CLOTHING"))
                        && !isReference(actor, use.toLowerCase(Locale.ROOT))) continue;
                if (use.equals("EXPRESSION") && actor.containsKey("expression"))
                    throw invalid("请在参考表情与指定表情中选择一种");
                selected.add(use);
            }
            if (!selected.isEmpty()) {
                result.put(key, selected);
                remaining.removeAll(selected);
            } else if (explicit != null) throw invalid("参考图指定的人物与用途不匹配");
        }
        if (!remaining.isEmpty()) throw invalid("参考图用途与人物设置冲突");
        return result;
    }

    private static List<String> uniqueStrings(Object raw, int limit) {
        if (!(raw instanceof List<?> values) || values.isEmpty() || values.size() > limit)
            throw invalid("请核对参考图用途和角色数量");
        var set = new TreeSet<String>();
        for (var value : values) {
            if (!(value instanceof String text) || !set.add(text)) throw invalid("参考用途或角色无效或重复");
        }
        return List.copyOf(set);
    }

    private static List<Map<String, Object>> bindings(
            Object raw, Map<String, Set<String>> expected) {
        if (!(raw instanceof List<?> entries)
                || entries.isEmpty()
                || entries.size() > expected.size() * LOCAL.size()) throw invalid("请完整指定参考角色");
        var assigned = new HashMap<String, Set<String>>();
        var taken = new HashMap<String, Set<String>>();
        var grouped = new TreeMap<String, Map<String, Set<String>>>();
        for (var entry : entries) {
            var binding = object(entry);
            fields(binding, "roleKey", "referenceRole", "uses");
            if (!(binding.get("roleKey") instanceof String key)
                    || !expected.containsKey(key)
                    || !(binding.get("referenceRole") instanceof String source)
                    || !source.matches("[a-zA-Z][a-zA-Z0-9_-]{0,31}")) throw invalid("参考角色无效");
            for (var use : uniqueStrings(binding.get("uses"), LOCAL.size())) {
                if (!expected.get(key).contains(use)
                        || !assigned.computeIfAbsent(key, k -> new HashSet<>()).add(use)
                        || !taken.computeIfAbsent(source, k -> new HashSet<>()).add(use))
                    throw invalid("参考图角色或用途重复或冲突");
                grouped.computeIfAbsent(key, k -> new TreeMap<>())
                        .computeIfAbsent(source, k -> new TreeSet<>())
                        .add(use);
            }
        }
        if (!assigned.equals(expected)) throw invalid("请为每位出镜人物补齐参考角色");
        var result = new ArrayList<Map<String, Object>>();
        grouped.forEach(
                (key, mapping) ->
                        mapping.forEach(
                                (source, uses) ->
                                        result.add(
                                                Map.of(
                                                        "roleKey",
                                                        key,
                                                        "referenceRole",
                                                        source,
                                                        "uses",
                                                        List.copyOf(uses)))));
        return result;
    }

    private static String choice(String field, Object value, String... allowed) {
        if (!(value instanceof String s) || !Arrays.asList(allowed).contains(s))
            throw invalidField(field, "设计选项不正确");
        return s;
    }

    private static void optionalText(Map<String, Object> values, String field, int limit) {
        optionalText(values, field, limit, "");
    }

    private static void optionalText(
            Map<String, Object> values, String field, int limit, String prefix) {
        if (!values.containsKey(field)) return;
        if (!(values.get(field) instanceof String text)
                || text.codePointCount(0, text.length()) > limit
                || text.codePoints()
                        .anyMatch(
                                c ->
                                        Character.getType(c) == Character.SURROGATE
                                                || (Character.isISOControl(c)
                                                        && !Character.isWhitespace(c))))
            throw invalidField(prefix + field, "请核对设计描述的格式与长度");
        if (text.isBlank()) values.remove(field);
        else values.put(field, text.strip());
    }

    private static String id(String field, Object value) {
        if (!(value instanceof String s) || !s.matches("[1-9][0-9]{0,18}"))
            throw invalidField(field, "资源编号无效");
        try {
            Long.parseLong(s);
            return s;
        } catch (NumberFormatException e) {
            throw invalidField(field, "资源编号无效");
        }
    }

    private static void catalog(Map<String, Object> data, String prefix) {
        for (var field : List.of("key", "version")) {
            if (!(data.get(field) instanceof String s) || s.isBlank() || s.length() > 100)
                throw invalidField(prefix + field, "请选择有效的款式版本");
        }
    }

    private static void fields(Map<String, Object> obj, String... names) {
        if (obj == null || !Set.of(names).containsAll(obj.keySet())) throw invalid("包含未定义的设计字段");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object raw) {
        if (!(raw instanceof Map<?, ?>)) throw invalid("设计字段格式不正确");
        return new LinkedHashMap<>((Map<String, Object>) raw);
    }

    /** Paths are assembled exclusively from schema fields and numeric positions. */
    private static <T> T at(String path, Supplier<T> validate) {
        try {
            return validate.get();
        } catch (ApiException error) {
            if (!"INVALID_ARGUMENT".equals(error.getCode())) throw error;
            String field = error.getField();
            throw invalidField(field == null ? path : path + "." + field, error.getMessage());
        }
    }

    private static ApiException invalid(String message) {
        return new ApiException(400, "INVALID_ARGUMENT", message);
    }
}
