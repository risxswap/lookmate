package cc.riskswap.lookmate.service;

import static cc.riskswap.lookmate.service.GenerationService.list;
import static cc.riskswap.lookmate.service.GenerationService.map;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.service.StudioCatalogService.Item;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Expand only private normalized inputs. The sparse request remains the idempotency key's intent. */
@Service
@RequiredArgsConstructor
public class StudioPresetService {
    private final StudioCatalogService catalog;
    private final GenerationService generation;

    Map<String, Object> expand(Map<String, Object> input, List<String> warnings) {
        var sources = new LinkedHashMap<String, Object>();
        var frame = map(input.get("frame"));
        var actors = list(input.get("participants"));
        for (var field : List.of("scene", "pose")) {
            var choice = map(frame.get(field));
            if (!"CATALOG".equals(choice.get("mode"))) continue;
            var item = select(field, choice, sources);
            if (!item.participants().contains(actors.size()))
                throw new ApiException(
                        422,
                        "CATALOG_PARTICIPANTS_MISMATCH",
                        "所选" + ("scene".equals(field) ? "场景" : "动作") + "不适合当前人数，请重新选择");
            frame.put(field, text(item.presets().get(field)));
            if ("pose".equals(field)) {
                var order =
                        choice.get("roleOrder") instanceof List<?> selected
                                ? selected.stream().map(String.class::cast).toList()
                                : assignRoles(actors, item);
                map(sources.get(field)).put("roleOrder", order);
                var positions = new StringJoiner("、");
                for (int i = 0; i < order.size(); i++) {
                    positions.add(item.roles().get(i).label() + "（" + order.get(i) + "）");
                }
                frame.put("layout", positions.toString());
            }
        }
        if (input.containsKey("template")) {
            var template = select("template", map(input.get("template")), sources);
            applyTemplate(input, frame, actors, template, map(sources.get("template")), warnings);
        }
        return sources;
    }

    private Item select(String field, Map<String, Object> selected, Map<String, Object> sources) {
        var item =
                catalog.select(
                        field.toUpperCase(Locale.ROOT),
                        (String) selected.get("key"),
                        (String) selected.get("version"));
        var source = new LinkedHashMap<String, Object>();
        source.put("key", item.key());
        source.put("version", item.version());
        // Scene and pose become TEXT in the expanded input. Preserve the submitted label, too.
        if (!"template".equals(field)) source.put("name", item.name());
        if (item.image() != null) {
            source.put("imageSha256", item.image().sha256());
            // Legacy thumbnails and template covers must never become generation inputs.
            if (!"template".equals(field) && !"v1".equals(item.version()))
                source.put("referenceBytes", item.image().sizeBytes());
        }
        source.put("presetDigest", generation.digest(List.of(item.roles(), item.presets())));
        sources.put(field, source);
        return item;
    }

    private static void applyTemplate(
            Map<String, Object> input,
            Map<String, Object> frame,
            List<Map<String, Object>> actors,
            Item template,
            Map<String, Object> source,
            List<String> warnings) {
        var presets = template.presets();
        int count = actors.size();
        boolean adjusted = template.roles().size() != count;
        var references = list(input.get("references"));
        boolean compositionReference = uses(references, "COMPOSITION");
        boolean inheritPose = !frame.containsKey("pose");
        var roleOrder = assignRoles(actors, template);
        source.put("roleOrder", roleOrder);
        source.put(
                "frameOverrides",
                List.of("scene", "pose", "composition").stream()
                        .filter(frame::containsKey)
                        .toList());
        frame.putIfAbsent("scene", text(presets.get("scene")));
        if (!compositionReference) frame.putIfAbsent("composition", presets.get("composition"));
        if (adjusted) {
            var pose = count == 1 ? "单人自然站立，双臂放松。" : count + " 人自然并肩站立，彼此留出间距。";
            frame.putIfAbsent("pose", text(pose));
            if (!compositionReference)
                frame.putIfAbsent(
                        "layout", count == 1 ? "单人居中，四周留白。" : count + " 人同框，左右均衡，每张脸完整可见。");
            warnings.add(
                    "原模板为 "
                            + template.roles().size()
                            + " 人，当前 "
                            + count
                            + " 人。已按人数调整未指定的动作与构图，请确认预览。");
        } else {
            frame.putIfAbsent("pose", text(presets.get("pose")));
            if (count > 1 && inheritPose && !compositionReference)
                frame.put("layout", layout(roleOrder));
        }
        input.put(
                "template",
                Map.of(
                        "key",
                        template.key(),
                        "version",
                        template.version(),
                        "name",
                        template.name(),
                        "adjusted",
                        adjusted,
                        "light",
                        uses(references, "LIGHT") ? "" : presets.get("light")));
        for (var field : List.of("hair", "clothing")) {
            var descriptions = template.roleDescriptions(field);
            var inherited = new ArrayList<String>();
            for (var actor : actors) {
                if (actor.containsKey(field)) continue;
                String key = (String) actor.get("roleKey");
                int position = roleOrder.indexOf(key);
                String description =
                        position < descriptions.size()
                                ? descriptions.get(position)
                                : "与同框人物的整体风格协调，适合此人。";
                actor.put(field, Map.of("mode", "AI", "description", description));
                inherited.add(key);
            }
            source.put(field, inherited);
        }
    }

    private static String layout(List<String> roleOrder) {
        return "动作从左至右依次对应 " + String.join("、", roleOrder) + "。";
    }

    // Preserve existing role positions across reordering and removals. Unmatched participants take
    // unoccupied slots first. Empty slots must not shift surviving people into another look.
    private static List<String> assignRoles(List<Map<String, Object>> actors, Item template) {
        var keys = new LinkedHashSet<String>();
        for (var actor : actors) keys.add((String) actor.get("roleKey"));
        var ordered = new ArrayList<String>();
        for (var role : template.roles()) ordered.add(keys.remove(role.key()) ? role.key() : "");
        for (var key : keys) {
            int slot = ordered.indexOf("");
            if (slot < 0) ordered.add(key);
            else ordered.set(slot, key);
        }
        return ordered;
    }

    private static boolean uses(List<Map<String, Object>> references, String use) {
        return references.stream().anyMatch(ref -> ((List<?>) ref.get("uses")).contains(use));
    }

    private static Map<String, String> text(String description) {
        return Map.of("mode", "TEXT", "description", description);
    }
}
