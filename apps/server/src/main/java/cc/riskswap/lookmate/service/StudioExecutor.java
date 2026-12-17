package cc.riskswap.lookmate.service;

import cc.riskswap.lookmate.config.AssetProperties;
import cc.riskswap.lookmate.config.GenerationProperties;
import cc.riskswap.lookmate.dao.entity.StudioExecutionRow;
import cc.riskswap.lookmate.dao.mapper.FileMapper;
import cc.riskswap.lookmate.dao.mapper.StudioExecutionMapper;
import cc.riskswap.lookmate.integration.ai.GenerationFailure;
import cc.riskswap.lookmate.integration.storage.InvalidImageException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Service
@Slf4j
@RequiredArgsConstructor
public class StudioExecutor {
    private final StudioExecutionMapper work;
    private final StudioQueueService queue;
    private final FileMapper files;
    private final TransactionTemplate tx;
    private final GenerationService generation;
    private final GenerationProperties properties;
    private final AssetProperties assets;
    private final StudioEngine engine;
    private final StudioExecutionStaging staging;
    private final PlanningSlots slots;
    private final ObjectMapper json;
    private final Map<Long, String> running = new ConcurrentHashMap<>();

    public List<StudioExecutionRow> pending() {
        return assets.isMaintenance() ? List.of() : work.pending();
    }

    private int lease() {
        return Math.max(60, properties.getTimeoutSeconds() * 3 + 120);
    }

    // Admission is serialized in this server; the DB lock and token protect each individual claim.
    private synchronized StudioExecutionRow claim(StudioExecutionRow candidate) {
        return tx.execute(
                s -> {
                    files.lockUser(candidate.getUserId());
                    var row = work.lock(candidate);
                    if (row == null
                            || row.getAttemptToken() != null
                            || !row.getDue()
                            || !Objects.equals(row.getStatus(), candidate.getStatus())
                            || !Objects.equals(row.getShotStatus(), candidate.getShotStatus()))
                        return null;
                    boolean plan = "QUEUED".equals(row.getStatus());
                    if (plan) {
                        if (work.active() >= properties.workerCount()) return null;
                    } else if (row.cancelling()) {
                        if (!row.saving()) return null;
                    } else if (!"RUNNING".equals(row.getStatus())
                            || !Set.of("READY", "SAVING").contains(row.getShotStatus()))
                        return null;
                    row.setAttemptToken(UUID.randomUUID().toString());
                    if (plan) row.setStatus("PLANNING");
                    check(
                            work.claim(
                                    row.getGroupId(),
                                    row.getStatus(),
                                    row.getAttemptToken(),
                                    lease()));
                    if (!plan) {
                        if (!row.saving()) row.setShotStatus("GENERATING");
                        check(
                                work.claimShot(
                                        row.getShotId(),
                                        row.getShotStatus(),
                                        row.getAttemptToken(),
                                        lease()));
                    }
                    return row;
                });
    }

    public void execute(StudioExecutionRow candidate) {
        if (assets.isMaintenance()) return;
        var row = claim(candidate);
        if (row == null) return;
        running.put(row.getGroupId(), row.getAttemptToken());
        try {
            if (row.saving()) {
                save(row);
                return;
            }
            var snapshot = generation.read(row.getInputSnapshot());
            var config =
                    generation.credentials(
                            generation.read(row.getConfigSnapshot()), row.evaluation());
            if (row.planning()) plan(row, snapshot, config);
            else image(row, snapshot, config);
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            log.warn(
                    "Studio group={} shot={} stage={} failure={}",
                    row.getGroupId(),
                    row.getShotId(),
                    row.planning() ? "PLAN" : row.getShotStatus(),
                    failure.getClass().getSimpleName());
            owned(
                    row,
                    current -> {
                        if (current.saving()) {
                            if (failure instanceof InvalidImageException
                                    || failure instanceof java.nio.file.NoSuchFileException)
                                fail(current, false, "RESULT_SAVE_FAILED");
                            else retryUpload(current);
                        } else if (!current.planning() && staging.published(current)) {
                            deferSave(current);
                        } else {
                            boolean unknown =
                                    failure instanceof GenerationFailure f
                                            ? f.isUncertain()
                                            : !(failure instanceof InvalidImageException)
                                                    && work.sent(current.getAttemptToken());
                            String code =
                                    failure instanceof GenerationFailure f
                                            ? f.getCode()
                                            : current.planning() ? "PLAN_FAILED" : "IMAGE_FAILED";
                            fail(current, unknown, code);
                        }
                    });
        } finally {
            running.remove(row.getGroupId(), row.getAttemptToken());
        }
    }

    private void plan(
            StudioExecutionRow row, Map<String, Object> snapshot, Map<String, Object> config)
            throws InterruptedException {
        var images = engine.images(row.getUserId(), snapshot, config, null);
        if (!slots.acquire(true, properties.getTimeoutSeconds() * 1000L))
            throw new GenerationFailure("PLAN_PROVIDER_BUSY", false);
        Map<String, Object> plan;
        try {
            if (!bind(row, config)) return;
            plan = engine.plan(snapshot, config, images);
        } finally {
            slots.release();
        }
        // Derive immutable image plans before locking anything. No supplier work on resume.
        var shots = new ArrayList<String>();
        for (int position = 1; position <= row.getShotCount(); position++) {
            shots.add(json.writeValueAsString(engine.freezeShot(snapshot, plan, position)));
        }
        String value = json.writeValueAsString(plan);
        tx.executeWithoutResult(
                s -> {
                    files.lockUser(row.getUserId());
                    var current = work.lock(row);
                    String paused = row.evaluation() ? "SUCCEEDED" : "AWAITING_RESUME";
                    if (sameOwner(row, current)) {
                        boolean active =
                                !row.evaluation() && !Boolean.TRUE.equals(current.getExpired());
                        check(work.finishCall(row.getAttemptToken(), "SUCCEEDED", null));
                        if (current.cancelling() && !row.evaluation()) {
                            advanceGroup(current, "CANCELLED", null, null);
                            return;
                        }
                        advanceGroup(current, active ? "RUNNING" : paused, value, null);
                    } else if (current == null
                            || !"UNKNOWN".equals(current.getStatus())
                            || work.acceptLatePlan(row, paused, value) == 0
                            || "CANCELLED".equals(work.lock(row).getStatus())) {
                        return;
                    }
                    for (var member : GenerationService.list(plan.get("participants"))) {
                        check(
                                work.participantPlan(
                                        row.getGroupId(),
                                        row.getUserId(),
                                        (String) member.get("roleKey"),
                                        json.writeValueAsString(member)));
                    }
                    for (int i = 0; i < shots.size(); i++)
                        check(work.prepareShot(row, i + 1, shots.get(i)));
                });
    }

    private void image(
            StudioExecutionRow row, Map<String, Object> snapshot, Map<String, Object> config)
            throws Exception {
        var plan = generation.read(row.getPlanSnapshot());
        engine.validateShot(snapshot, plan);
        var images = engine.images(row.getUserId(), snapshot, config, plan);
        if (!GenerationStaging.hasSpace(properties))
            throw new GenerationFailure("STAGING_UNAVAILABLE", false);
        if (!bind(row, config)) return;
        row.setImageToken(row.getAttemptToken());
        byte[] output = engine.generate(snapshot, plan, config, images);
        staging.stage(row, output, ((Number) config.get("maxResponseBytes")).intValue());
        if (!owned(row, current -> deferSave(current))) reconcileImage(row);
    }

    private boolean bind(StudioExecutionRow row, Map<String, Object> config) {
        String prefix = row.planning() ? "plan" : "image";
        return owned(
                row,
                current -> {
                    work.call(
                            current,
                            row.planning() ? null : row.getShotId(),
                            row.planning() ? "PLAN" : "IMAGE",
                            (String) config.get(prefix + "Provider"),
                            (String) config.get(prefix + "Model"));
                    check(row.planning() ? work.planSent(current) : work.imageSent(current));
                });
    }

    private void save(StudioExecutionRow row) throws Exception {
        var file = staging.upload(row);
        if (owned(
                row,
                current -> {
                    work.output(file);
                    files.addReference(
                            current.getUserId(),
                            file.getId(),
                            "DESIGN_SHOT",
                            current.getShotId(),
                            "OUTPUT",
                            1);
                    advanceShot(current, "SUCCEEDED", null, file.getId(), 0);
                })) {
            try {
                staging.remove(row);
            } catch (java.io.IOException ignored) {
                log.warn(
                        "Studio group={} shot={} staging cleanup pending",
                        row.getGroupId(),
                        row.getShotId());
            }
        }
    }

    private boolean owned(StudioExecutionRow row, Consumer<StudioExecutionRow> operation) {
        return Boolean.TRUE.equals(
                tx.execute(
                        s -> {
                            files.lockUser(row.getUserId());
                            var current = work.lock(row);
                            if (!sameOwner(row, current)
                                    || Boolean.TRUE.equals(current.getExpired())) return false;
                            operation.accept(current);
                            return true;
                        }));
    }

    private static boolean sameOwner(StudioExecutionRow row, StudioExecutionRow current) {
        return current != null
                && row.getAttemptToken() != null
                && row.getAttemptToken().equals(current.getAttemptToken())
                && (row.getStatus().equals(current.getStatus()) || current.cancelling())
                && Objects.equals(row.getShotStatus(), current.getShotStatus());
    }

    private void retryUpload(StudioExecutionRow row) {
        int failures = row.getSaveFailures() + 1;
        boolean pause = failures >= Math.max(1, properties.getSaveRetryLimit());
        if (pause)
            log.error(
                    "Studio group={} shot={} save suspended after {} failures",
                    row.getGroupId(),
                    row.getShotId(),
                    failures);
        String outcome =
                json.writeValueAsString(
                        Map.of(
                                "saveFailures",
                                failures,
                                "code",
                                pause ? "SAVE_REVIEW_REQUIRED" : "SAVE_RETRY"));
        advanceShot(row, "SAVING", outcome, null, pause ? 0 : properties.getSaveRetrySeconds());
    }

    private void deferSave(StudioExecutionRow row) {
        if (!row.saving()) check(work.finishCall(row.getAttemptToken(), "SUCCEEDED", null));
        String outcome =
                row.getSaveFailures() == 0
                        ? null
                        : json.writeValueAsString(Map.of("saveFailures", row.getSaveFailures()));
        advanceShot(row, "SAVING", outcome, null, 0);
    }

    private void fail(StudioExecutionRow row, boolean uncertain, String code) {
        String status = uncertain ? "UNKNOWN" : "FAILED";
        String error = uncertain ? "EXTERNAL_RESULT_UNKNOWN" : code;
        work.finishCall(row.getAttemptToken(), status, error);
        String outcome = json.writeValueAsString(Map.of("code", error));
        if (row.planning()) {
            if (row.cancelling()) {
                advanceGroup(
                        row,
                        uncertain ? "UNKNOWN" : "CANCELLED",
                        null,
                        uncertain ? StudioQueueService.CANCEL_UNKNOWN : null);
                return;
            }
            if (!uncertain && work.skipShots(row, outcome) != row.getShotCount())
                throw new IllegalStateException("Studio shot count changed");
            advanceGroup(row, status, null, outcome);
        } else advanceShot(row, status, outcome, null, 0);
    }

    private void advanceShot(
            StudioExecutionRow row, String status, String outcome, Long file, int delay) {
        check(work.advanceShot(row, status, outcome, file, delay));
        var states = work.shotStates(row);
        if (states.size() != row.getShotCount())
            throw new IllegalStateException("Studio shot count changed");
        String group;
        String error = null;
        if (states.contains("READY") || states.contains("SAVING") || states.contains("GENERATING"))
            group = row.cancelling() ? "CANCELLING" : "RUNNING";
        else if (states.contains("UNKNOWN")) {
            group = "UNKNOWN";
            error =
                    row.cancelling()
                            ? StudioQueueService.CANCEL_UNKNOWN
                            : json.writeValueAsString(Map.of("code", "EXTERNAL_RESULT_UNKNOWN"));
        } else if (row.cancelling() && !states.stream().allMatch("SUCCEEDED"::equals)) {
            group = "CANCELLED";
        } else if (states.contains("FAILED")) {
            group = states.contains("SUCCEEDED") ? "PARTIAL" : "FAILED";
            error =
                    outcome != null
                            ? outcome
                            : json.writeValueAsString(Map.of("code", "IMAGE_FAILED"));
        } else if (states.stream().allMatch("SUCCEEDED"::equals)) group = "SUCCEEDED";
        else throw new IllegalStateException("Unexpected studio shot state");
        advanceGroup(row, group, null, error);
    }

    private void advanceGroup(StudioExecutionRow row, String group, String plan, String outcome) {
        check(work.advance(row, group, plan, outcome));
        if (!Set.of("QUEUED", "RUNNING", "CANCELLING").contains(group)) queue.release(row);
    }

    // Reconcile only the manifest tied to the shot's last recorded supplier call. An unrelated
    // group may now own this account's slot, so never re-acquire the slot just to persist bytes.
    private void reconcileImage(StudioExecutionRow image) {
        tx.executeWithoutResult(
                s -> {
                    files.lockUser(image.getUserId());
                    work.acceptLateImage(image);
                });
    }

    private static void check(int count) {
        if (count != 1) throw new IllegalStateException("Studio execution changed");
    }

    public void renew() {
        running.forEach((id, token) -> work.renew(id, token, lease()));
    }

    public void recover() {
        if (assets.isMaintenance()) return;
        for (var expired : work.expired()) {
            tx.executeWithoutResult(
                    s -> {
                        files.lockUser(expired.getUserId());
                        var row = work.lock(expired);
                        if (!sameOwner(expired, row) || !Boolean.TRUE.equals(row.getExpired()))
                            return;
                        if (row.saving() || (!row.planning() && staging.published(row))) {
                            deferSave(row);
                        } else if (work.sent(row.getAttemptToken())) {
                            fail(row, true, "EXTERNAL_RESULT_UNKNOWN");
                        } else {
                            if (row.planning()) advanceGroup(row, "QUEUED", null, null);
                            else advanceShot(row, "READY", null, null, 0);
                        }
                    });
        }
        // A crash can leave a durable result after a concurrent timeout was recorded.
        for (var image : work.unknownImages()) {
            if (staging.published(image)) reconcileImage(image);
            else work.postponeCheck(image);
        }
    }
}
