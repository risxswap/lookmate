package cc.riskswap.lookmate.service;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.dto.PageDto;
import cc.riskswap.lookmate.common.model.dto.StudioRecordDto;
import cc.riskswap.lookmate.common.model.param.RecordParameters;
import cc.riskswap.lookmate.dao.mapper.PersonMapper;
import cc.riskswap.lookmate.dao.mapper.StudioRecordsMapper;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class StudioRecordsService {
    private final StudioRecordsMapper records;
    private final PersonMapper people;
    private final tools.jackson.databind.ObjectMapper json;

    public StudioRecordDto detail(Long user, String id) {
        var group = records.detail(user, RecordParameters.id(id));
        if (group == null) throw new ApiException(404, "DESIGN_NOT_FOUND", "设计不存在");
        populate(user, List.of(group), true);
        numberRounds(user, List.of(group));
        var input = records.settings(user, Long.valueOf(id));
        if (input != null) group.setSettings(settings(group, input));
        return group;
    }

    public PageDto<StudioRecordDto> tasks(Long user, String page, String pageSize) {
        return history(user, null, page, pageSize);
    }

    public PageDto<StudioRecordDto> rounds(Long user, String id, String page, String pageSize) {
        return history(user, RecordParameters.id(id), page, pageSize);
    }

    private PageDto<StudioRecordDto> history(Long user, Long group, String page, String pageSize) {
        int number = RecordParameters.page(page, 1, Integer.MAX_VALUE);
        int size = RecordParameters.page(pageSize, 20, 100);
        long offset = (long) (number - 1) * size;
        long total;
        List<StudioRecordDto> items;
        if (group == null) {
            total = records.taskCount(user);
            items = offset >= total ? List.of() : records.tasks(user, size, offset);
        } else {
            var seed = List.of(group);
            total = records.roundCount(user, seed);
            if (total == 0) throw new ApiException(404, "DESIGN_NOT_FOUND", "设计不存在");
            items = offset >= total ? List.of() : records.rounds(user, seed, size, offset);
        }
        populate(user, items, false);
        numberRounds(user, items);
        return new PageDto<>(items, number, size, total);
    }

    private void numberRounds(Long user, List<StudioRecordDto> items) {
        if (items.isEmpty()) return;
        var byId = new LinkedHashMap<Long, StudioRecordDto>();
        int waiting = records.waiting(user);
        for (var item : items) {
            byId.put(Long.valueOf(item.getGroupId()), item);
            item.setWaitingCount(waiting);
        }
        for (var row : records.numbers(user, List.copyOf(byId.keySet()))) {
            var item = byId.get(row.id());
            item.setRoundNumber(row.ordinal());
            item.setSourceRoundNumber(row.sourceOrdinal());
        }
    }

    private List<StudioRecordDto.Setting> settings(StudioRecordDto group, String input) {
        var snapshot = json.readTree(input);
        var data = snapshot.path("input");
        var catalog = snapshot.path("catalogSources");
        var selections = new HashMap<String, JsonNode>();
        for (var actor : snapshot.path("participants"))
            selections.put(actor.path("roleKey").asText(), actor);
        var result = new ArrayList<StudioRecordDto.Setting>();
        var names = new HashMap<String, String>();
        for (var person : group.getParticipants()) names.put(person.getRoleKey(), person.getName());
        String template = data.path("template").path("name").asText("");
        if (!template.isBlank()) result.add(new StudioRecordDto.Setting("写真模板", template));
        for (var member : data.path("participants")) {
            String role = member.path("roleKey").asText();
            String prefix = names.getOrDefault(role, "人物") + " · ";
            var selection = selections.getOrDefault(role, json.missingNode());
            setting(result, prefix + "发型", member.path("hair"), selection.path("hairstyle"));
            setting(
                    result,
                    prefix + "穿搭",
                    member.path("clothing"),
                    selection.path("outfitInspiration"));
            setting(result, prefix + "美化", member.path("beauty"), null);
            if (member.path("useMeasurements").asBoolean(false))
                result.add(new StudioRecordDto.Setting(prefix + "尺寸", "使用身体尺寸"));
            String target = names.get(member.path("gazeTargetRoleKey").asText(""));
            if (target != null)
                result.add(new StudioRecordDto.Setting(prefix + "视线", "看向" + target));
            for (var field : List.of("expression", "gaze")) {
                if (member.path(field).isString())
                    result.add(
                            new StudioRecordDto.Setting(
                                    prefix + ("expression".equals(field) ? "表情" : "视线"),
                                    member.path(field).asText()));
            }
        }
        var frame = data.path("frame");
        setting(result, "场景", frame.path("scene"), catalog.path("scene"));
        setting(result, "动作", frame.path("pose"), catalog.path("pose"));
        if (frame.path("composition").isString())
            result.add(
                    new StudioRecordDto.Setting(
                            "构图",
                            "PORTRAIT".equals(frame.path("composition").asText()) ? "发型特写" : "全身"));
        return result;
    }

    private static void setting(
            List<StudioRecordDto.Setting> result,
            String label,
            JsonNode value,
            JsonNode selection) {
        String name = selection == null ? "" : selection.path("name").asText("");
        if (!name.isBlank()) {
            result.add(new StudioRecordDto.Setting(label, name));
            return;
        }
        String mode =
                switch (value.path("mode").asText("")) {
                    case "KEEP" -> "保留原样";
                    case "AI" -> "AI 设计";
                    case "FIXED" -> "常用搭配";
                    case "WARDROBE" -> "衣橱搭配";
                    case "REFERENCE" -> "参考图";
                    case "SOURCE" -> "沿用原图";
                    case "CATALOG" -> "图库";
                    case "REAL" -> "真实还原";
                    case "NATURAL" -> "自然美化";
                    case "RETOUCH" -> "写真精修";
                    default -> "";
                };
        String description = value.path("description").asText("");
        String text = description.isBlank() ? mode : description;
        if (!text.isBlank()) result.add(new StudioRecordDto.Setting(label, text));
    }

    public PageDto<StudioRecordDto> designs(
            Long user, String page, String pageSize, String personId, String kind) {
        int number = RecordParameters.page(page, 1, Integer.MAX_VALUE);
        int size = RecordParameters.page(pageSize, 20, 100);
        Long person = personId == null ? null : RecordParameters.id(personId);
        if (kind != null && !Set.of("STUDIO", "OUTFIT_EVALUATION", "OUTFIT_TRY_ON").contains(kind))
            throw RecordParameters.invalid();
        if (person != null && people.find(user, person) == null)
            throw new ApiException(404, "PERSON_NOT_FOUND", "人物不存在");
        long total = records.count(user, person, kind);
        long offset = (long) (number - 1) * size;
        List<StudioRecordDto> items =
                offset >= total ? List.of() : records.page(user, person, kind, size, offset);
        populate(user, items, false);
        return new PageDto<>(items, number, size, total);
    }

    private void populateStyling(StudioRecordDto.Participant participant, String styling) {
        var real = new ArrayList<StudioRecordDto.RealItem>();
        var virtual = new ArrayList<String>();
        if (styling != null) {
            var plan = json.readTree(styling);
            var ids = new HashSet<String>();
            for (var id : plan.path("dressIds")) ids.add(id.asText());
            for (var item : plan.path("items")) {
                String id = item.path("dressId").asText();
                if (ids.contains(id))
                    real.add(
                            new StudioRecordDto.RealItem(
                                    id,
                                    item.path("ownerPersonId").asText(),
                                    item.path("name").asText()));
            }
            for (var item : plan.path("virtualClothing"))
                if (item.isString()) virtual.add(item.asText());
        }
        participant.setRealItems(real);
        participant.setVirtualClothing(virtual);
    }

    private void populate(Long user, List<StudioRecordDto> items, boolean detail) {
        if (items.isEmpty()) return;
        var groups = new LinkedHashMap<String, StudioRecordDto>();
        for (var item : items) groups.put(item.getGroupId(), item);
        var ids = groups.keySet().stream().map(Long::valueOf).toList();
        for (var participant : records.participants(user, ids, detail)) {
            if (detail) populateStyling(participant, participant.getStyling());
            groups.get(participant.getGroupId()).getParticipants().add(participant);
        }
        for (var shot : records.shots(user, ids)) {
            groups.get(shot.getGroupId()).getShots().add(shot);
        }
        for (var group : items) actions(group);
    }

    // The action service reuses these decisions after locking the account and group.
    private static void actions(StudioRecordDto group) {
        String status = group.getStatus();
        boolean terminal = Set.of("PARTIAL", "FAILED", "SUCCEEDED", "CANCELLED").contains(status);
        boolean available =
                !group.isUnavailableParticipants() && !group.getParticipants().isEmpty();
        boolean canRetry =
                available && group.isPlanned() && Set.of("PARTIAL", "FAILED").contains(status);
        var actions = new LinkedHashSet<String>();
        for (var shot : group.getShots()) {
            switch (shot.getStatus()) {
                case "SUCCEEDED" -> {
                    if (shot.getOutputFileId() == null) continue;
                    group.setSucceeded(group.getSucceeded() + 1);
                    actions.add("SAVE");
                    actions.add("FAVORITE");
                    var options = new ArrayList<>(List.of("SAVE", "FAVORITE"));
                    options.add("CONTINUE");
                    if (terminal) options.add("DELETE");
                    shot.setActions(options);
                }
                case "FAILED" -> {
                    group.setFailed(group.getFailed() + 1);
                    if (canRetry && shot.isPlanned() && !shot.isRetried()) {
                        shot.setActions(List.of("RETRY"));
                        actions.add("RETRY_FAILED");
                    }
                }
                case "UNKNOWN" -> group.setUnknown(group.getUnknown() + 1);
            }
        }
        if (available
                && "FAILED".equals(status)
                && !group.isPlanned()
                && !group.isRetried()
                && group.getShots().size() == group.getTotal()
                && group.getShots().stream().allMatch(shot -> "SKIPPED".equals(shot.getStatus())))
            actions.add("RETRY_FULL");
        if (available
                && "AWAITING_RESUME".equals(status)
                && group.isPlanned()
                && group.getTotal() > 0
                && group.getShots().size() == group.getTotal()
                && group.getShots().stream()
                        .allMatch(shot -> "READY".equals(shot.getStatus()) && shot.isPlanned()))
            actions.add("RESUME");
        if ("UNKNOWN".equals(status) && group.getSucceeded() == 0) actions.add("HIDE");
        if ("WAITING".equals(status)
                || group.isActive() && Set.of("QUEUED", "PLANNING", "RUNNING").contains(status))
            actions.add("CANCEL");
        if (terminal) actions.add("DELETE");
        group.setTotal(group.getShots().size());
        group.setActions(List.copyOf(actions));
    }
}
