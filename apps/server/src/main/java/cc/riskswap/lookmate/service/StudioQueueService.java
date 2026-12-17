package cc.riskswap.lookmate.service;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.dto.StudioRecordDto;
import cc.riskswap.lookmate.common.model.param.RecordParameters;
import cc.riskswap.lookmate.dao.entity.StudioExecutionRow;
import cc.riskswap.lookmate.dao.mapper.StudioExecutionMapper;
import cc.riskswap.lookmate.dao.mapper.UserMapper;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class StudioQueueService {
    private final StudioExecutionMapper work;
    private final UserMapper users;
    private final StudioRecordsService records;
    static final String CANCEL_UNKNOWN =
            """
            {"code":"EXTERNAL_RESULT_UNKNOWN","cancelled":true}
            """;

    // The same account lock guards provider dispatch (bind), cancellation and slot transfer.
    @Transactional
    public StudioRecordDto cancel(Long user, String id, String expected) {
        Long group = RecordParameters.id(id);
        if (!"WAITING".equals(expected) && !"ACTIVE".equals(expected))
            throw RecordParameters.invalid();
        var account = users.lock(user);
        if (account == null || !"ACTIVE".equals(account.getStatus()))
            throw new ApiException(401, "UNAUTHORIZED", "请重新登录");
        var target = new StudioExecutionRow();
        target.setUserId(user);
        target.setGroupId(group);
        var row = work.lock(target);
        if (row == null) throw new ApiException(404, "DESIGN_NOT_FOUND", "设计不存在");
        if (row.cancelling() || "CANCELLED".equals(row.getStatus()))
            return records.detail(user, id);
        boolean waiting = "WAITING".equals(row.getStatus());
        if (waiting != "WAITING".equals(expected)
                || !waiting
                        && (!group.equals(account.getActiveGroupId())
                                || !Set.of("QUEUED", "PLANNING", "RUNNING")
                                        .contains(row.getStatus())))
            throw new ApiException(409, "ACTION_NOT_ALLOWED", "任务状态已变化，请刷新后重新确认");

        // An unsent claim loses its token. A sent request or claimed upload must still settle.
        String token = row.getAttemptToken();
        boolean sent = token != null && work.sent(token);
        work.stopShots(user, group, sent);
        var states = work.shotStates(row);
        boolean saving = states.contains("SAVING");
        boolean pending = sent || saving;
        boolean unknown = !pending && states.contains("UNKNOWN");
        String status = pending ? "CANCELLING" : unknown ? "UNKNOWN" : "CANCELLED";
        boolean keepToken = sent || (saving && token != null && work.uploadClaimed(row));
        if (work.stop(user, group, status, unknown ? CANCEL_UNKNOWN : null, keepToken) != 1)
            throw new IllegalStateException("Studio cancellation changed");
        if (!waiting && !pending) release(row);
        return records.detail(user, id);
    }

    // Must run in the terminal transition transaction, with user locked. Late saves do not
    // own the current slot and must never promote another group.
    @Transactional(propagation = Propagation.MANDATORY)
    public void release(StudioExecutionRow row) {
        Long user = row.getUserId();
        Long next = work.nextWaiting(user);
        if (work.transfer(user, row.getGroupId(), next) == 0) return;
        if (next != null && work.promote(user, next) != 1)
            throw new IllegalStateException("Studio queue changed");
    }
}
