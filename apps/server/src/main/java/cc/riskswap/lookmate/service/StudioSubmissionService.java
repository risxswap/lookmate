package cc.riskswap.lookmate.service;

import static cc.riskswap.lookmate.service.GenerationService.list;
import static cc.riskswap.lookmate.service.GenerationService.map;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.param.StudioParameters;
import cc.riskswap.lookmate.config.GenerationProperties;
import cc.riskswap.lookmate.dao.entity.StudioGroupRow;
import cc.riskswap.lookmate.dao.mapper.StudioSeriesMapper;
import cc.riskswap.lookmate.dao.mapper.StudioSubmissionMapper;
import cc.riskswap.lookmate.dao.mapper.UserMapper;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
public class StudioSubmissionService {
    private final StudioPreviewService previews;
    private final GenerationService generation;
    private final StudioSubmissionMapper groups;
    private final UserMapper users;
    private final StudioSeriesMapper series;
    private final FileReferenceService references;
    private final GenerationProperties properties;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final Object admission = new Object();

    Object admissionLock() {
        return admission;
    }

    // Call only after checking idempotency under the admission and account locks.
    void requireCapacity(int shotCount) {
        if (groups.pending() >= properties.getPendingLimit()
                || shotCount > 0
                        && (groups.pendingShots() + shotCount > properties.getPendingShotLimit()
                                || !GenerationStaging.hasSpace(properties)))
            throw new ApiException(503, "TASK_CAPACITY_EXCEEDED", "设计队列或图片暂存空间不足，请稍后再试");
    }

    public Map<String, Object> byKey(Long user, String key) {
        var row = groups.byKey(user, requestKey(key));
        if (row == null || row.getHiddenAt() != null)
            throw new ApiException(404, "DESIGN_NOT_FOUND", "设计不存在");
        return receipt(row);
    }

    public Map<String, Object> submit(Long user, String key, Map<String, Object> body) {
        String requestId = requestKey(key);
        if (!body.keySet().equals(Set.of("input", "previewToken"))
                || !(body.get("previewToken") instanceof String token)) throw invalid();
        var input = map(body.get("input"));
        var normalized = previews.normalize(input);
        byte[] hash =
                HexFormat.of()
                        .parseHex(
                                generation.digest(
                                        Map.of(
                                                "operation",
                                                "CREATE",
                                                "input",
                                                StudioParameters.forDigest(normalized))));
        // Serialize capacity decisions through commit in the single server process.
        synchronized (admission) {
            return tx.execute(
                    transaction -> {
                        var account = users.lock(user);
                        if (account == null || !"ACTIVE".equals(account.getStatus()))
                            throw new ApiException(401, "UNAUTHORIZED", "请重新登录");
                        var existing = groups.byKey(user, requestId);
                        if (existing != null) {
                            if (existing.getHiddenAt() != null)
                                throw new ApiException(
                                        409, "DESIGN_REQUEST_HIDDEN", "原提交已隐藏，请使用新的提交键");
                            if (!Arrays.equals(existing.getRequestHash(), hash))
                                throw new ApiException(409, "IDEMPOTENCY_CONFLICT", "提交键对应不同输入");
                            return receipt(existing);
                        }
                        boolean waiting = account.getActiveGroupId() != null;
                        if (waiting && !"STUDIO".equals(normalized.get("kind"))) throw active();
                        int shotCount =
                                (int) map(normalized.get("output")).getOrDefault("count", 0);
                        requireCapacity(shotCount);
                        var prepared = previews.verify(user, input, token);
                        return create(user, requestId, hash, prepared, shotCount, waiting);
                    });
        }
    }

    private Map<String, Object> create(
            Long user,
            String requestId,
            byte[] hash,
            StudioPreviewService.Prepared prepared,
            int shotCount,
            boolean waiting) {
        var snapshot = prepared.snapshot();
        var input = map(snapshot.get("input"));
        var group = new StudioGroupRow();
        group.setUserId(user);
        group.setClientRequestId(requestId);
        group.setRequestHash(hash);
        group.setKind((String) input.get("kind"));
        group.setOrigin((String) input.get("origin"));
        group.setStatus(waiting ? "WAITING" : "QUEUED");
        group.setShotCount(shotCount);
        group.setVariation((String) map(input.get("output")).get("variation"));
        group.setInputSnapshot(json.writeValueAsString(snapshot));
        group.setConfigSnapshot(json.writeValueAsString(prepared.config()));
        var source = map(snapshot.get("source"));
        if (!source.isEmpty()) {
            var ids = map(input.get("source"));
            group.setSourceGroupId(Long.valueOf((String) ids.get("groupId")));
            group.setSourceShotId(Long.valueOf((String) ids.get("shotId")));
            if (source.containsKey("seriesId"))
                group.setSeriesId(Long.valueOf((String) source.get("seriesId")));
        }
        if (shotCount > 0 && group.getSeriesId() == null) series.create(group);
        groups.insert(group);
        var actors = list(input.get("participants"));
        var members = list(snapshot.get("participants"));
        if (members.size() != actors.size()) throw invalid();
        var assets = new TreeMap<Long, Asset>();
        if (!source.isEmpty()) addAsset(assets, source, "OUTPUT", null);
        for (int index = 0; index < actors.size(); index++) {
            var actor = actors.get(index);
            var member = members.get(index);
            var person = map(member.get("person"));
            var role = (String) actor.get("roleKey");
            if (!role.equals(member.get("roleKey"))
                    || !actor.get("personId").equals(person.get("id"))) throw invalid();
            Long personId = Long.valueOf((String) person.get("id"));
            var styling = new LinkedHashMap<>(actor);
            styling.put("items", member.get("items"));
            groups.participant(
                    user,
                    group.getId(),
                    personId,
                    role,
                    index + 1,
                    json.writeValueAsString(person),
                    json.writeValueAsString(styling));
            for (var photo : list(member.get("photos")))
                addAsset(assets, photo, "PERSON_PHOTO", personId);
            for (var item : list(member.get("items")))
                addAsset(assets, item, "DRESS", Long.valueOf((String) item.get("ownerPersonId")));
        }
        for (var ref : list(snapshot.get("references"))) addAsset(assets, ref, "REFERENCE", null);
        for (int position = 1; position <= shotCount; position++)
            groups.shot(user, group.getId(), position);
        // A shared candidate has one group reference. Lock all input files in ascending ID order.
        var positions = new HashMap<String, Integer>();
        for (var asset : assets.values()) {
            references.retain(
                    user,
                    asset.id(),
                    asset.scope(),
                    asset.owner(),
                    "DESIGN_GROUP",
                    group.getId(),
                    asset.scope(),
                    positions.merge(asset.scope(), 1, Integer::sum));
        }
        if (!waiting && groups.activate(user, group.getId()) != 1) throw active();
        return receipt(group);
    }

    private record Asset(Long id, String scope, Long owner) {}

    private static void addAsset(
            Map<Long, Asset> assets, Map<String, Object> source, String scope, Long owner) {
        Long id = Long.valueOf((String) source.get("fileId"));
        var asset = new Asset(id, scope, owner);
        var existing = assets.putIfAbsent(id, asset);
        if (existing != null && !existing.equals(asset)) throw invalid();
    }

    private static Map<String, Object> receipt(StudioGroupRow row) {
        return Map.of("groupId", row.getId().toString(), "status", row.getStatus());
    }

    private static String requestKey(String key) {
        if (key == null || !key.matches("(?i)[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            throw invalid();
        return key.toLowerCase(Locale.ROOT);
    }

    private static ApiException invalid() {
        return new ApiException(400, "INVALID_ARGUMENT", "请检查设计内容、预览凭据和提交键");
    }

    private static ApiException active() {
        return new ApiException(409, "ACTIVE_DESIGN_EXISTS", "已有进行中的设计，请先查看结果");
    }
}
