package cc.riskswap.lookmate.service;

import static cc.riskswap.lookmate.service.GenerationService.list;
import static cc.riskswap.lookmate.service.GenerationService.map;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.dao.entity.FileAssetRow;
import cc.riskswap.lookmate.dao.mapper.StudioPreviewMapper;
import cc.riskswap.lookmate.dao.mapper.StudioSeriesMapper;
import cc.riskswap.lookmate.service.StudioWardrobeService.Garment;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class StudioSourceService {
    private final StudioSeriesMapper series;
    private final StudioPreviewMapper files;
    private final GenerationService generation;
    private static final Map<String, String> SOURCE = Map.of("mode", "SOURCE");
    private static final Map<String, String> KEEP = Map.of("mode", "KEEP");

    record Selection(
            Map<String, Object> snapshot, long bytes, Map<String, List<Garment>> garments) {}

    // Retain a single frame, never its ancestors or the other shots in the source group.
    Selection expand(Long user, Map<String, Object> input, List<String> warnings) {
        var ids = map(input.get("source"));
        var row =
                series.source(
                        user,
                        Long.valueOf((String) ids.get("groupId")),
                        Long.valueOf((String) ids.get("shotId")));
        if (row == null || row.shotPlan() == null) throw missing();
        var output =
                files.files(user, List.of(row.outputFileId())).stream()
                        .findFirst()
                        .orElseThrow(StudioSourceService::missing);
        if (!available(output, "OUTPUT", null)) throw missing();
        var source = generation.read(row.inputSnapshot());
        var sourceInput = map(source.get("input"));
        var plan = generation.read(row.shotPlan());
        var previous = byRole(sourceInput);
        var oldMembers = byRole(source);
        var priorLooks = byRole(plan);
        var actors = list(input.get("participants"));
        boolean sameCast = actors.size() == previous.size();
        boolean sameClothing = true;
        var garments = new LinkedHashMap<String, List<Garment>>();
        var inherited = new LinkedHashMap<String, Object>();
        for (var actor : actors) {
            String role = (String) actor.get("roleKey");
            var original = previous.get(role);
            boolean matched =
                    original != null && actor.get("personId").equals(original.get("personId"));
            sameCast &= matched;
            actor.putIfAbsent("hair", matched ? SOURCE : KEEP);
            if (actor.containsKey("clothing") || !matched) {
                actor.putIfAbsent("clothing", KEEP);
                sameClothing = false;
                continue;
            }
            actor.put("clothing", SOURCE);
            var look = priorLooks.get(role);
            if (look == null || !oldMembers.containsKey(role)) throw missing();
            inherited.put(role, look);
            garments.put(role, garments(user, oldMembers.get(role), look));
        }
        var frame = map(input.get("frame"));
        boolean composition =
                list(input.get("references")).stream()
                        .anyMatch(ref -> ((List<?>) ref.get("uses")).contains("COMPOSITION"));
        if (!composition && map(sourceInput.get("frame")).get("composition") instanceof String crop)
            frame.putIfAbsent("composition", crop);
        frame.putIfAbsent("scene", SOURCE);
        frame.putIfAbsent("pose", sameCast ? SOURCE : Map.of("mode", "AI"));
        if (!sameCast) {
            if (!composition) frame.putIfAbsent("layout", actors.size() + " 人同框，仅保留本次出镜人物。");
            warnings.add("出镜人物已变更，请核对动作和构图。");
        }
        var snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("fileId", output.getId().toString());
        snapshot.put("shotPlan", plan);
        snapshot.put("frame", sourceInput.get("frame"));
        snapshot.put("participants", sourceInput.get("participants"));
        snapshot.put("inheritedLooks", inherited);
        snapshot.put("sameCast", sameCast);
        if (sameCast && sameClothing && row.seriesId() != null)
            snapshot.put("seriesId", row.seriesId().toString());
        return new Selection(snapshot, output.getSizeBytes(), garments);
    }

    private static Map<String, Map<String, Object>> byRole(Map<String, Object> input) {
        var roles = new LinkedHashMap<String, Map<String, Object>>();
        for (var actor : list(input.get("participants")))
            roles.put((String) actor.get("roleKey"), actor);
        return roles;
    }

    private static boolean available(FileAssetRow file, String scope, String owner) {
        return file != null
                && scope.equals(file.getScope())
                && Objects.equals(owner, Objects.toString(file.getPersonId(), null))
                && "READY".equals(file.getStatus())
                && FileReferenceService.usable(file);
    }

    // Use the exact selected assets, even when the original wardrobe entry changed later.
    private List<Garment> garments(
            Long user, Map<String, Object> member, Map<String, Object> look) {
        if (!(look.get("dressIds") instanceof List<?> ids)) throw missing();
        if (ids.isEmpty()) return List.of();
        var selected =
                list(member.get("items")).stream()
                        .filter(item -> ids.contains(item.get("dressId")))
                        .toList();
        if (selected.size() != ids.size()) throw missing();
        var filesById = new HashMap<Long, FileAssetRow>();
        for (var file :
                files.files(
                        user,
                        selected.stream()
                                .map(item -> Long.valueOf((String) item.get("fileId")))
                                .toList())) filesById.put(file.getId(), file);
        var result = new ArrayList<Garment>();
        for (var item : selected) {
            var file = filesById.get(Long.valueOf((String) item.get("fileId")));
            if (!available(file, "DRESS", (String) item.get("ownerPersonId"))) throw missing();
            var retained = new LinkedHashMap<>(item);
            retained.put("required", true);
            result.add(new Garment(retained, file.getSizeBytes()));
        }
        return result;
    }

    private static ApiException missing() {
        return new ApiException(404, "SOURCE_NOT_FOUND", "来源作品或图片不可用，请重新选择");
    }
}
