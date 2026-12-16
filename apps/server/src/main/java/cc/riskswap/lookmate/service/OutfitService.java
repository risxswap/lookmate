package cc.riskswap.lookmate.service;

import static cc.riskswap.lookmate.common.model.param.OutfitParameters.*;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.dto.*;
import cc.riskswap.lookmate.common.model.param.OutfitSceneParameters;
import cc.riskswap.lookmate.dao.entity.*;
import cc.riskswap.lookmate.dao.mapper.*;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class OutfitService {
    private static final List<String> PRESET_SCENES = List.of("通勤", "日常", "约会", "运动", "聚会", "旅行");
    private static final Set<String> CREATE =
            Set.of("name", "note", "dressIds", "groupIds", "pinned");
    private static final Set<String> PATCH =
            Set.of("version", "name", "note", "dressIds", "groupIds", "pinned");
    private final OutfitMapper mapper;
    private final PersonService people;
    private final DressMapper dresses;
    private final WardrobeService wardrobe;
    private final JsonMapper json;
    private final FileReferenceService references;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageDto<OutfitDto> list(
            Long user, Long person, String pageValue, String sizeValue, String groupValue) {
        return list(user, person, pageValue, sizeValue, groupValue, null);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageDto<OutfitDto> list(
            Long user,
            Long person,
            String pageValue,
            String sizeValue,
            String groupValue,
            String sceneValue) {
        people.requireActive(user, person);
        String scene = sceneValue == null ? null : OutfitSceneParameters.name(sceneValue);
        int page = page(pageValue, 1, Integer.MAX_VALUE), size = page(sizeValue, 20, 100);
        Long group = groupValue == null ? null : id(groupValue);
        if (group != null) requireGroup(user, person, group);
        return new PageDto<>(
                dtos(
                        user,
                        person,
                        mapper.list(user, person, group, scene, size, ((long) page - 1) * size)),
                page,
                size,
                mapper.count(user, person, group, scene));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public OutfitDto detail(Long user, Long person, String value) {
        people.requireActive(user, person);
        return dto(user, person, require(user, person, id(value)));
    }

    @Transactional(readOnly = true)
    public Map<String, Object> snapshotForGeneration(
            Long user, Long person, String value, String revision) {
        people.requireActive(user, person);
        var row = require(user, person, id(value));
        if (row.getRevision() != version(revision))
            throw new ApiException(409, "OUTFIT_CHANGED", "搭配已修改，请刷新后重试");
        var result = new LinkedHashMap<String, Object>();
        result.put("id", row.getId().toString());
        result.put("name", row.getName());
        result.put("note", row.getNote());
        result.put("revision", row.getRevision().toString());
        result.put("items", items(user, person, row.getId()));
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OutfitDto create(Long user, Long person, Map<String, Object> body) {
        fields(body, CREATE);
        String name = text(body.get("name"), 100, false);
        var selected = ids(body.get("dressIds"), 1, 32);
        people.lockActive(user, person);
        var row = new OutfitRow();
        row.setUserId(user);
        row.setPersonId(person);
        row.setName(name);
        row.setNote(text(body.get("note"), 2000, true));
        row.setPinned(body.containsKey("pinned") && flag(body.get("pinned")));
        var groups = groupIds(user, person, body);
        var snapshots = select(user, person, selected, List.of());
        mapper.insert(row);
        saveItems(user, person, row.getId(), snapshots);
        saveGroups(user, person, row.getId(), groups);
        return dto(user, person, require(user, person, row.getId()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OutfitDto patch(Long user, Long person, String value, Map<String, Object> body) {
        fields(body, PATCH);
        long version = version(body.get("version"));
        people.lockActive(user, person);
        var row = require(user, person, id(value));
        checkVersion(row.getVersion(), version);
        List<Map<String, Object>> nextItems = null;
        if (body.containsKey("dressIds")) {
            var selected = ids(body.get("dressIds"), 1, 32);
            var old = items(user, person, row.getId());
            if (!selected.equals(old.stream().map(item -> id(item.get("dressId"))).toList()))
                nextItems = select(user, person, selected, old);
        }
        String note = body.containsKey("note") ? text(body.get("note"), 2000, true) : row.getNote();
        if (nextItems != null || !Objects.equals(note, row.getNote())) {
            if (row.getRevision() == Long.MAX_VALUE) throw conflict();
            row.setRevision(row.getRevision() + 1);
        }
        row.setNote(note);
        if (body.containsKey("name")) row.setName(text(body.get("name"), 100, false));
        if (body.containsKey("pinned")) row.setPinned(flag(body.get("pinned")));
        if (body.containsKey("groupIds")) {
            var groups = ids(body.get("groupIds"), 0, 20);
            var oldGroups =
                    mapper.memberships(user, person, List.of(row.getId())).stream()
                            .map(OutfitGroupRow::getId)
                            .collect(Collectors.toSet());
            if (!oldGroups.equals(new HashSet<>(groups))) {
                for (Long group : groups)
                    if (!oldGroups.contains(group)) requireGroup(user, person, group);
                saveGroups(user, person, row.getId(), groups);
            }
        }
        if (nextItems != null) saveItems(user, person, row.getId(), nextItems);
        if (mapper.update(row) != 1) throw conflict();
        return dto(user, person, require(user, person, row.getId()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(Long user, Long person, String value, String expected) {
        long v = version(expected);
        people.lockActive(user, person);
        var row = require(user, person, id(value));
        checkVersion(row.getVersion(), v);
        var assets = new java.util.TreeSet<>(mapper.assets(user, row.getId()));
        if (row.getSourceOutputFileId() != null) assets.add(row.getSourceOutputFileId());
        references.lockOutfitAssets(user, assets, Map.of());
        mapper.deleteScenes(user, person, row.getId());
        mapper.deleteMembers(user, person, row.getId());
        mapper.deleteItems(user, person, row.getId());
        mapper.deleteAssets(user, row.getId());
        mapper.delete(user, person, row.getId());
        for (Long asset : assets) {
            references.release(user, asset);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OutfitDto fromDesign(
            Long user, Long person, String groupValue, Map<String, Object> body) {
        fields(body, Set.of("shotId", "name", "groupIds", "pinned"));
        long group = id(groupValue), shot = id(body.get("shotId"));
        people.lockActive(user, person);
        var source = mapper.source(user, person, group, shot);
        if (source == null) throw new ApiException(404, "DESIGN_NOT_FOUND", "来源作品不存在");
        var plan = read(source.shotPlan());
        var look =
                maps(plan.get("participants")).stream()
                        .filter(p -> source.roleKey().equals(p.get("roleKey")))
                        .findFirst()
                        .orElseThrow(() -> new ApiException(404, "DESIGN_NOT_FOUND", "来源作品不存在"));
        if (!(look.get("dressIds") instanceof List<?> selected)
                || selected.isEmpty()
                || selected.size() > 32)
            throw new ApiException(409, "DESIGN_NOT_USABLE", "该人物没有可保存的实物单品");
        var candidates = maps(read(source.stylingSnapshot()).get("items"));
        var snapshots = new ArrayList<Map<String, Object>>();
        var categories =
                dresses.categories().stream()
                        .collect(Collectors.toMap(DressCategoryDto::getCode, c -> c));
        for (Object dress : selected) {
            var c =
                    candidates.stream()
                            .filter(i -> dress.equals(i.get("dressId")))
                            .findFirst()
                            .orElseThrow(
                                    () -> new ApiException(409, "DESIGN_NOT_USABLE", "方案缺少单品快照"));
            var item = new LinkedHashMap<String, Object>();
            item.put("dressId", dress);
            item.put("ownerPersonId", c.get("ownerPersonId"));
            item.put("dressName", c.get("name"));
            item.put("categoryCode", c.get("categoryCode"));
            var category = categories.get(c.get("categoryCode"));
            if (category == null) throw new ApiException(409, "DESIGN_NOT_USABLE", "方案分类不可用");
            item.put("categoryId", category.getId());
            item.put("categoryName", category.getName());
            item.put("color", c.get("color"));
            item.put("imageFileIds", List.of(c.get("fileId")));
            item.put("features", List.of(Map.of()));
            snapshots.add(item);
        }
        var row = new OutfitRow();
        row.setUserId(user);
        row.setPersonId(person);
        // Source copy defaults fit the editable fields; explicitly supplied names remain strict.
        row.setName(
                body.containsKey("name")
                        ? text(body.get("name"), 100, false)
                        : copyText(plan.get("summary"), 100));
        row.setNote(copyText(plan.get("summary"), 2000));
        row.setSourceDesignId(group);
        row.setSourceShotId(shot);
        row.setSourceOutputFileId(source.outputFileId());
        row.setPinned(body.containsKey("pinned") && flag(body.get("pinned")));
        var groups = groupIds(user, person, body);
        mapper.insert(row);
        saveItems(user, person, row.getId(), snapshots);
        saveGroups(user, person, row.getId(), groups);
        return dto(user, person, require(user, person, row.getId()));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageDto<OutfitGroupDto> groups(
            Long user, Long person, String pageValue, String sizeValue) {
        people.requireActive(user, person);
        int page = page(pageValue, 1, Integer.MAX_VALUE), size = page(sizeValue, 20, 100);
        return new PageDto<>(
                mapper.groups(user, person, size, ((long) page - 1) * size).stream()
                        .map(this::groupDto)
                        .toList(),
                page,
                size,
                mapper.groupCount(user, person));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OutfitGroupDto createGroup(Long user, Long person, Map<String, Object> body) {
        fields(body, Set.of("name"));
        String name = text(body.get("name"), 50, false);
        people.lockActive(user, person);
        var row = new OutfitGroupRow();
        row.setUserId(user);
        row.setPersonId(person);
        row.setName(name);
        try {
            mapper.insertGroup(row);
        } catch (DuplicateKeyException e) {
            throw groupExists();
        }
        return groupDto(requireGroup(user, person, row.getId()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OutfitGroupDto patchGroup(
            Long user, Long person, String value, Map<String, Object> body) {
        fields(body, Set.of("name", "version"));
        String name = text(body.get("name"), 50, false);
        long v = version(body.get("version"));
        people.lockActive(user, person);
        var row = requireGroup(user, person, id(value));
        checkVersion(row.getVersion(), v);
        row.setName(name);
        try {
            if (mapper.updateGroup(row) != 1) throw conflict();
        } catch (DuplicateKeyException e) {
            throw groupExists();
        }
        return groupDto(requireGroup(user, person, row.getId()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteGroup(Long user, Long person, String value, String expected) {
        long v = version(expected);
        people.lockActive(user, person);
        var row = requireGroup(user, person, id(value));
        checkVersion(row.getVersion(), v);
        for (var outfit : mapper.groupOutfits(user, person, row.getId())) {
            checkVersion(outfit.getVersion(), outfit.getVersion());
            if (mapper.update(outfit) != 1) throw conflict();
        }
        mapper.unlinkGroup(user, person, row.getId());
        mapper.deleteGroup(user, person, row.getId());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageDto<Map<String, String>> sceneOptions(
            Long user, Long person, String pageValue, String sizeValue) {
        people.requireActive(user, person);
        int page = OutfitSceneParameters.page(pageValue, 1, Integer.MAX_VALUE);
        int size = OutfitSceneParameters.page(sizeValue, 20, 100);
        long offset = ((long) page - 1) * size;
        var names = new ArrayList<String>();
        if (offset < PRESET_SCENES.size())
            names.addAll(
                    PRESET_SCENES.subList(
                            (int) offset, Math.min(PRESET_SCENES.size(), (int) offset + size)));
        if (names.size() < size)
            names.addAll(
                    mapper.sceneOptions(
                            user,
                            person,
                            size - names.size(),
                            Math.max(0, offset - PRESET_SCENES.size())));
        return new PageDto<>(
                names.stream().map(n -> Map.of("name", n)).toList(),
                page,
                size,
                PRESET_SCENES.size() + mapper.sceneOptionCount(user, person));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OutfitDto setScenes(Long user, Long person, String value, Map<String, Object> body) {
        var request = OutfitSceneParameters.parse(value, body);
        people.lockActive(user, person);
        var row = require(user, person, request.outfitId());
        checkVersion(row.getVersion(), request.version());
        mapper.deleteScenes(user, person, row.getId());
        for (var name : request.names()) {
            mapper.scene(user, person, row.getId(), name);
            if (!PRESET_SCENES.contains(name)) mapper.rememberScene(user, person, name);
        }
        if (mapper.update(row) != 1) throw conflict();
        return dto(user, person, require(user, person, row.getId()));
    }

    private List<Map<String, Object>> select(
            Long user, Long person, List<Long> selected, List<Map<String, Object>> old) {
        var prior =
                old.stream().collect(Collectors.toMap(i -> i.get("dressId").toString(), i -> i));
        var result = new ArrayList<Map<String, Object>>();
        var categories =
                dresses.categories().stream()
                        .collect(Collectors.toMap(DressCategoryDto::getId, c -> c));
        for (Long dress : selected) {
            if (prior.containsKey(dress.toString())) {
                result.add(prior.get(dress.toString()));
                continue;
            }
            var d = wardrobe.detail(user, person, dress.toString());
            var c = categories.get(d.getCategoryId());
            if (c == null || d.getImages().isEmpty())
                throw new ApiException(409, "DRESS_NOT_USABLE", "所选衣物不可用");
            var item = new LinkedHashMap<String, Object>();
            item.put("dressId", d.getId());
            item.put("ownerPersonId", person.toString());
            item.put("dressName", d.getName());
            item.put("categoryId", d.getCategoryId());
            item.put("categoryCode", c.getCode());
            item.put("categoryName", c.getName());
            item.put("color", d.getColor());
            item.put("imageFileIds", d.getImages().stream().map(DressImageDto::getFileId).toList());
            item.put(
                    "features",
                    d.getImages().stream().map(DressImageDto::getEffectiveFeatures).toList());
            result.add(item);
        }
        return result;
    }

    private void saveItems(Long user, Long person, Long outfit, List<Map<String, Object>> next) {
        var oldAssets = mapper.assets(user, outfit);
        // The owners come only from the server's wardrobe or retained design snapshots.
        var owners = new TreeMap<Long, Long>();
        for (var item : next) {
            long owner = id(item.get("ownerPersonId"));
            for (Object file : (List<?>) item.get("imageFileIds")) {
                Long previous = owners.putIfAbsent(id(file), owner);
                if (previous != null && previous != owner)
                    throw new ApiException(409, "FILE_NOT_USABLE", "单品图片归属不一致");
            }
        }
        Long output = mapper.get(user, person, outfit).getSourceOutputFileId();
        if (output != null && owners.put(output, null) != null)
            throw new ApiException(409, "FILE_NOT_USABLE", "成图不能作为单品图片");
        references.lockOutfitAssets(user, oldAssets, owners);
        var nextAssets = owners.keySet();
        mapper.deleteItems(user, person, outfit);
        mapper.deleteAssets(user, outfit);
        for (int position = 0; position < next.size(); position++) {
            var snapshot = new LinkedHashMap<>(next.get(position));
            snapshot.remove("missing");
            var item = new OutfitItemRow();
            item.setUserId(user);
            item.setPersonId(person);
            item.setOutfitId(outfit);
            item.setDressId(id(snapshot.get("dressId")));
            item.setPosition(position);
            item.setSnapshot(json.writeValueAsString(snapshot));
            mapper.insertItem(item);
        }
        for (Long asset : nextAssets) mapper.asset(user, outfit, asset);
        for (Long asset : oldAssets)
            if (!nextAssets.contains(asset)) references.release(user, asset);
    }

    private List<Long> groupIds(Long user, Long person, Map<String, Object> body) {
        var groups =
                body.containsKey("groupIds") ? ids(body.get("groupIds"), 0, 20) : List.<Long>of();
        for (Long group : groups) requireGroup(user, person, group);
        return groups;
    }

    private void saveGroups(Long user, Long person, Long outfit, List<Long> groups) {
        mapper.deleteMembers(user, person, outfit);
        for (Long group : groups) mapper.member(user, person, outfit, group);
    }

    private List<Map<String, Object>> items(Long user, Long person, Long outfit) {
        return mapper.items(user, person, List.of(outfit)).stream().map(this::item).toList();
    }

    private Map<String, Object> item(OutfitItemRow row) {
        var value = read(row.getSnapshot());
        value.putIfAbsent("ownerPersonId", row.getPersonId().toString());
        value.put("missing", row.isMissing());
        return value;
    }

    private OutfitDto dto(Long user, Long person, OutfitRow row) {
        return dtos(user, person, List.of(row)).getFirst();
    }

    private List<OutfitDto> dtos(Long user, Long person, List<OutfitRow> rows) {
        if (rows.isEmpty()) return List.of();
        var ids = rows.stream().map(OutfitRow::getId).toList();
        var items =
                mapper.items(user, person, ids).stream()
                        .collect(
                                Collectors.groupingBy(
                                        OutfitItemRow::getOutfitId,
                                        Collectors.mapping(this::item, Collectors.toList())));
        var groups =
                mapper.memberships(user, person, ids).stream()
                        .collect(
                                Collectors.groupingBy(
                                        OutfitGroupRow::getOutfitId,
                                        Collectors.mapping(this::groupDto, Collectors.toList())));
        var scenes =
                mapper.scenes(user, person, ids).stream()
                        .collect(
                                Collectors.groupingBy(
                                        OutfitSceneRow::outfitId,
                                        Collectors.mapping(
                                                OutfitSceneRow::name, Collectors.toList())));
        return rows.stream()
                .map(
                        row ->
                                dto(
                                        row,
                                        items.getOrDefault(row.getId(), List.of()),
                                        groups.getOrDefault(row.getId(), List.of()),
                                        scenes.getOrDefault(row.getId(), List.of())))
                .toList();
    }

    private OutfitDto dto(
            OutfitRow row,
            List<Map<String, Object>> items,
            List<OutfitGroupDto> groups,
            List<String> scenes) {
        var d = new OutfitDto();
        d.setId(row.getId().toString());
        d.setPersonId(row.getPersonId().toString());
        d.setName(row.getName());
        d.setNote(row.getNote());
        d.setPinned(row.isPinned());
        d.setVersion(row.getVersion().toString());
        d.setRevision(row.getRevision().toString());
        d.setSourceDesignId(
                row.getSourceDesignId() == null ? null : row.getSourceDesignId().toString());
        d.setSourceShotId(row.getSourceShotId() == null ? null : row.getSourceShotId().toString());
        d.setSourceOutputFileId(
                row.getSourceOutputFileId() == null
                        ? null
                        : row.getSourceOutputFileId().toString());
        d.setCreatedAt(utc(row.getCreatedAt()));
        d.setUpdatedAt(utc(row.getUpdatedAt()));
        d.setScenes(scenes);
        d.setItems(items);
        d.setGroups(groups);
        return d;
    }

    private OutfitGroupDto groupDto(OutfitGroupRow row) {
        var d = new OutfitGroupDto();
        d.setId(row.getId().toString());
        d.setPersonId(row.getPersonId().toString());
        d.setName(row.getName());
        d.setVersion(row.getVersion().toString());
        d.setCreatedAt(utc(row.getCreatedAt()));
        d.setUpdatedAt(utc(row.getUpdatedAt()));
        return d;
    }

    private OutfitRow require(Long user, Long person, Long id) {
        var row = mapper.get(user, person, id);
        if (row == null) throw new ApiException(404, "OUTFIT_NOT_FOUND", "搭配不存在");
        return row;
    }

    private OutfitGroupRow requireGroup(Long user, Long person, Long id) {
        var row = mapper.group(user, person, id);
        if (row == null) throw new ApiException(404, "OUTFIT_GROUP_NOT_FOUND", "分组不存在");
        return row;
    }

    private static void checkVersion(long actual, long expected) {
        if (actual != expected || actual == Long.MAX_VALUE) throw conflict();
    }

    private static ApiException conflict() {
        return new ApiException(409, "VERSION_CONFLICT", "内容已更新，请刷新后重试");
    }

    private static ApiException groupExists() {
        return new ApiException(409, "OUTFIT_GROUP_NAME_EXISTS", "分组名称已存在");
    }

    private static String copyText(Object raw, int maximum) {
        if (raw == null) return null;
        String value = raw.toString();
        return value.codePointCount(0, value.length()) <= maximum
                ? value
                : value.substring(0, value.offsetByCodePoints(0, maximum));
    }

    private static String utc(LocalDateTime time) {
        return time.toInstant(ZoneOffset.UTC).toString();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> read(String raw) {
        return new LinkedHashMap<>(json.readValue(raw, Map.class));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object raw) {
        return raw instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
    }
}
