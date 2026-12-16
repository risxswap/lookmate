package cc.riskswap.lookmate.service;

import static cc.riskswap.lookmate.service.GenerationService.list;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.config.GenerationProperties;
import cc.riskswap.lookmate.dao.entity.*;
import cc.riskswap.lookmate.dao.mapper.StudioPreviewMapper;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Resolve required garments first. Other people's wardrobes are never searched for candidates. */
@Service
@RequiredArgsConstructor
public class StudioWardrobeService {
    private final StudioPreviewMapper mapper;
    private final GenerationProperties properties;
    private final OutfitService outfits;

    record Garment(Map<String, Object> description, long bytes) {
        String category() {
            return (String) description.get("categoryCode");
        }
    }

    record Selection(List<Garment> required, List<Garment> candidates, boolean completeLook) {
        boolean complete(Collection<Garment> selected) {
            if (!completeLook) return true;
            var categories = selected.stream().map(Garment::category).collect(Collectors.toSet());
            return categories.contains("DRESS") || categories.containsAll(Set.of("TOP", "BOTTOM"));
        }
    }

    Selection select(Long user, Long wearer, Map<String, Object> clothing, boolean evaluation) {
        if ("FIXED".equals(clothing.get("mode"))) return fixed(user, wearer, clothing, evaluation);
        if (!"WARDROBE".equals(clothing.get("mode")))
            return new Selection(List.of(), List.of(), false);
        var required = required(user, wearer, clothing);
        if ("AI".equals(clothing.get("fillMode"))) return new Selection(required, List.of(), false);
        var ids =
                required.stream()
                        .map(item -> item.description().get("dressId"))
                        .collect(Collectors.toSet());
        var candidates =
                mapper.candidates(user, wearer, properties.getWardrobeScanLimit()).stream()
                        .filter(StudioWardrobeService::ready)
                        .filter(row -> !ids.contains(row.getDressId().toString()))
                        .map(row -> garment(row, false))
                        .toList();
        return new Selection(required, candidates, true);
    }

    private List<Garment> required(Long user, Long wearer, Map<String, Object> clothing) {
        var requested = new LinkedHashMap<Long, Map<String, Object>>();
        for (var item : list(clothing.get("requiredItems")))
            requested.put(Long.valueOf((String) item.get("dressId")), item);
        if (clothing.get("requiredDressIds") instanceof List<?> ids) {
            for (var id : ids)
                requested.put(
                        Long.valueOf((String) id), Map.of("ownerPersonId", wearer.toString()));
        }
        if (requested.isEmpty()) return List.of();
        var rows =
                mapper.requested(user, List.copyOf(requested.keySet())).stream()
                        .collect(Collectors.toMap(StudioDressRow::getDressId, Function.identity()));
        var required = new ArrayList<Garment>();
        requested.forEach(
                (id, request) -> {
                    var row = rows.get(id);
                    if (row == null
                            || !row.getPersonId().toString().equals(request.get("ownerPersonId")))
                        throw new ApiException(404, "DRESS_NOT_FOUND", "必穿单品不存在或物主不可用");
                    if (request.containsKey("version")
                            && !row.getDressVersion().toString().equals(request.get("version")))
                        throw new ApiException(409, "VERSION_CONFLICT", "必穿单品已变更，请重新选择");
                    if (!ready(row)) throw unavailable();
                    required.add(garment(row, true));
                });
        return required;
    }

    private Garment garment(StudioDressRow row, boolean required) {
        var values = new LinkedHashMap<String, Object>();
        values.put("dressId", row.getDressId().toString());
        values.put("ownerPersonId", row.getPersonId().toString());
        values.put("name", row.getDressName());
        values.put("categoryCode", row.getCategoryCode());
        values.put("required", required);
        values.put("version", row.getDressVersion().toString());
        values.put("imageRevision", row.getImageRevision().toString());
        if (row.getColor() != null) values.put("color", row.getColor());
        values.put("fileId", row.getId().toString());
        return new Garment(values, row.getSizeBytes());
    }

    private Selection fixed(
            Long user, Long wearer, Map<String, Object> clothing, boolean evaluation) {
        var outfit =
                outfits.snapshotForGeneration(
                        user,
                        wearer,
                        (String) clothing.get("outfitId"),
                        (String) clothing.get("revision"));
        var items = list(outfit.get("items"));
        if (items.isEmpty()) throw unavailable();
        var ids = new ArrayList<Long>();
        for (var item : items) {
            if (!evaluation && Boolean.TRUE.equals(item.get("missing"))) throw unavailable();
            if (!(item.get("imageFileIds") instanceof List<?> files) || files.isEmpty())
                throw unavailable();
            ids.add(Long.valueOf((String) files.getFirst()));
        }
        var assets =
                mapper.files(user, ids).stream()
                        .collect(Collectors.toMap(FileAssetRow::getId, Function.identity()));
        var required = new ArrayList<Garment>();
        for (int index = 0; index < ids.size(); index++) {
            var fileId = ids.get(index);
            var item = items.get(index);
            var file = assets.get(fileId);
            var owner = (String) item.get("ownerPersonId");
            if (file == null
                    || owner == null
                    || !owner.equals(Objects.toString(file.getPersonId(), null))
                    || !"DRESS".equals(file.getScope())
                    || !ready(file)) throw unavailable();
            Map<String, Object> snapshot =
                    Map.of(
                            "dressId",
                            item.get("dressId"),
                            "ownerPersonId",
                            owner,
                            "name",
                            item.get("dressName"),
                            "categoryCode",
                            item.get("categoryCode"),
                            "fileId",
                            fileId.toString(),
                            "required",
                            true,
                            "missing",
                            Boolean.TRUE.equals(item.get("missing")));
            required.add(new Garment(snapshot, file.getSizeBytes()));
        }
        return new Selection(required, List.of(), !evaluation);
    }

    private static boolean ready(FileAssetRow file) {
        return "READY".equals(file.getStatus()) && FileReferenceService.usable(file);
    }

    private ApiException unavailable() {
        return new ApiException(422, "WARDROBE_INCOMPLETE", "指定衣物或搭配图片不可用，请重新选择");
    }
}
