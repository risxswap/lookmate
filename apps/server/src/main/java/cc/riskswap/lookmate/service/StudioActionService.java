package cc.riskswap.lookmate.service;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.dto.StudioRecordDto;
import cc.riskswap.lookmate.common.model.param.RecordParameters;
import cc.riskswap.lookmate.dao.entity.StudioGroupRow;
import cc.riskswap.lookmate.dao.mapper.StudioActionMapper;
import cc.riskswap.lookmate.dao.mapper.StudioSubmissionMapper;
import cc.riskswap.lookmate.dao.mapper.UserMapper;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
public class StudioActionService {
    private final StudioActionMapper actions;
    private final StudioSubmissionMapper groups;
    private final UserMapper users;
    private final StudioSubmissionService submissions;
    private final StudioRecordsService records;
    private final FileReferenceService references;
    private final GenerationService generation;
    private final TransactionTemplate tx;

    public Map<String, Object> retry(
            Long user, String group, String key, Map<String, Object> body) {
        if ("FULL".equals(body.get("mode")) && body.size() == 1)
            return run(user, group, key, "RETRY_FULL", List.of());
        if (!"FAILED_SHOTS".equals(body.get("mode"))
                || body.size() != 2
                || !(body.get("shotIds") instanceof List<?> ids)
                || ids.isEmpty()
                || ids.size() > 6) throw invalid();
        var selected = new TreeSet<Long>();
        for (Object id : ids) {
            if (!(id instanceof String text) || !selected.add(RecordParameters.id(text)))
                throw invalid();
        }
        return run(user, group, key, "RETRY_FAILED", List.copyOf(selected));
    }

    public Map<String, Object> resume(Long user, String group, String key) {
        return run(user, group, key, "RESUME", List.of());
    }

    private Map<String, Object> run(
            Long user, String group, String key, String operation, List<Long> ids) {
        if (key == null || !key.matches("(?i)[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            throw invalid();
        String request = key.toLowerCase(Locale.ROOT);
        Long source = RecordParameters.id(group);
        byte[] hash =
                HexFormat.of()
                        .parseHex(
                                generation.digest(
                                        Map.of(
                                                "operation",
                                                operation,
                                                "groupId",
                                                group,
                                                "shotIds",
                                                ids)));
        synchronized (submissions.admissionLock()) {
            return tx.execute(
                    transaction -> {
                        var account = users.lock(user);
                        if (account == null || !"ACTIVE".equals(account.getStatus()))
                            throw new ApiException(401, "UNAUTHORIZED", "请重新登录");
                        var existing = groups.byKey(user, request);
                        if (existing != null) {
                            if (existing.getHiddenAt() != null)
                                throw new ApiException(
                                        409, "DESIGN_REQUEST_HIDDEN", "原提交已隐藏，请使用新的提交键");
                            if (!Arrays.equals(existing.getRequestHash(), hash))
                                throw new ApiException(409, "IDEMPOTENCY_CONFLICT", "提交键对应不同操作");
                            return receipt(existing.getId(), existing.getStatus());
                        }
                        if (actions.lock(user, source) == null)
                            throw new ApiException(404, "DESIGN_NOT_FOUND", "设计不存在");
                        var record = records.detail(user, group);
                        if (!record.getActions().contains(operation)) throw denied();
                        var selected =
                                record.getShots().stream()
                                        .filter(shot -> shot.getActions().contains("RETRY"))
                                        .map(shot -> Long.valueOf(shot.getShotId()))
                                        .filter(ids::contains)
                                        .toList();
                        if (selected.size() != ids.size()) throw denied();
                        if (account.getActiveGroupId() != null)
                            throw new ApiException(409, "ACTIVE_DESIGN_EXISTS", "已有进行中的设计，请先查看结果");
                        submissions.requireCapacity(ids.isEmpty() ? record.getTotal() : ids.size());
                        if ("RESUME".equals(operation)) {
                            if (actions.resume(user, source, request, hash) != 1
                                    || groups.activate(user, source) != 1) throw denied();
                            return receipt(source, "RUNNING");
                        }
                        return copy(user, source, request, hash, record, selected);
                    });
        }
    }

    private Map<String, Object> copy(
            Long user,
            Long source,
            String request,
            byte[] hash,
            StudioRecordDto record,
            List<Long> selected) {
        boolean full = selected.isEmpty();
        var target = new StudioGroupRow();
        target.setUserId(user);
        target.setClientRequestId(request);
        target.setRequestHash(hash);
        target.setStatus(full ? "QUEUED" : "RUNNING");
        target.setShotCount(full ? record.getTotal() : selected.size());
        if (actions.copyGroup(source, target, full) != 1) throw denied();
        Long id = target.getId();
        if (actions.copyPeople(user, source, id, full) != record.getParticipants().size())
            throw denied();
        for (int i = 0; i < target.getShotCount(); i++) {
            if (full) groups.shot(user, id, i + 1);
            else if (actions.copyShot(user, source, id, selected.get(i), i + 1) != 1)
                throw denied();
        }
        var inputs = actions.inputs(user, source);
        if (inputs.isEmpty()) throw denied();
        for (var input : inputs) {
            references.retain(
                    user,
                    input.fileId(),
                    input.scope(),
                    input.personId(),
                    "DESIGN_GROUP",
                    id,
                    input.role(),
                    input.position());
        }
        if (groups.activate(user, id) != 1) throw denied();
        return receipt(id, target.getStatus());
    }

    private static Map<String, Object> receipt(Long id, String status) {
        return Map.of("groupId", id.toString(), "status", status);
    }

    private static ApiException invalid() {
        return new ApiException(400, "INVALID_ARGUMENT", "请核对提交键、重试方式与分镜编号");
    }

    private static ApiException denied() {
        return new ApiException(409, "ACTION_NOT_ALLOWED", "现在不能执行此操作，请刷新设计详情");
    }
}
