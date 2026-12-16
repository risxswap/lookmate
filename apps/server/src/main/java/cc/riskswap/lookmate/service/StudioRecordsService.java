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
        return group;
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
        boolean terminal = Set.of("PARTIAL", "FAILED", "SUCCEEDED").contains(status);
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
        if (terminal) actions.add("DELETE");
        group.setTotal(group.getShots().size());
        group.setActions(List.copyOf(actions));
    }
}
