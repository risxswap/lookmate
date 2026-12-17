package cc.riskswap.lookmate.service;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.param.RecordParameters;
import cc.riskswap.lookmate.config.AssetProperties;
import cc.riskswap.lookmate.dao.mapper.DesignLifecycleMapper;
import cc.riskswap.lookmate.dao.mapper.DesignLifecycleMapper.Group;
import cc.riskswap.lookmate.dao.mapper.FileMapper;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
@Slf4j
public class DesignLifecycleService {
    private final DesignLifecycleMapper lifecycle;
    private final FileMapper files;
    private final TransactionTemplate tx;
    private final AssetProperties properties;
    private final FileReferenceService references;
    private final StudioRecordsService records;

    @Transactional
    public void hide(Long user, String value) {
        var group = lock(user, RecordParameters.id(value));
        if (group.hidden()) return;
        if (!canHide(group)) throw denied();
        lifecycle.hide(user, group.id());
    }

    @Transactional
    public void remove(Long user, String value) {
        delete(deletable(user, value), null);
    }

    @Transactional
    public Object removeShot(Long user, String value, String shotValue) {
        Long shot = RecordParameters.id(shotValue);
        var group = deletable(user, value);
        if (!lifecycle.hasShot(user, group.id(), shot))
            throw new ApiException(404, "SHOT_NOT_FOUND", "图片不存在");
        if (!lifecycle.hasOutput(user, group.id(), shot)) throw denied();
        if (lifecycle.remaining(user, group.id()) == 1) {
            delete(group, null);
            return Map.of("groupDeleted", true);
        }
        if (lifecycle.removeShot(user, group.id(), shot) != 1) throw denied();
        delete(group, shot);
        return records.detail(user, value);
    }

    private Group deletable(Long user, String value) {
        var group = lock(user, RecordParameters.id(value));
        if (group.hidden()) throw missing();
        if (!Set.of("SUCCEEDED", "PARTIAL", "FAILED", "CANCELLED").contains(group.status()))
            throw denied();
        return group;
    }

    private Group lock(Long user, Long id) {
        if (files.lockUser(user) == null) throw new ApiException(401, "UNAUTHENTICATED", "请先登录");
        var group = lifecycle.lock(user, id);
        if (group == null) throw missing();
        return group;
    }

    private boolean canHide(Group group) {
        return "UNKNOWN".equals(group.status())
                && !lifecycle.hasOutput(group.userId(), group.id(), null);
    }

    public void cleanup() {
        if (properties.isMaintenance()) return;
        for (var candidate : lifecycle.purgeCandidates()) {
            try {
                tx.executeWithoutResult(
                        s -> {
                            var current = lock(candidate.userId(), candidate.id());
                            if (current.hidden() && current.expired() && canHide(current))
                                delete(current, null);
                        });
            } catch (RuntimeException failure) {
                log.warn(
                        "Design cleanup deferred: group={}, type={}",
                        candidate.id(),
                        failure.getClass().getSimpleName());
            }
        }
    }

    // A null shot purges the whole group. Lock each affected file before dropping its pointers.
    private void delete(Group row, Long shot) {
        Long user = row.userId();
        Long group = row.id();
        var assets = lifecycle.assets(user, group, shot);
        for (Long asset : assets) if (files.lock(user, asset) == null) throw denied();
        boolean removeGroupFavorite = shot == null || !lifecycle.hasOutput(user, group, null);
        lifecycle.folderItems(user, group, shot, removeGroupFavorite);
        lifecycle.favorites(user, group, shot, removeGroupFavorite);
        lifecycle.detachGroups(user, group, shot);
        lifecycle.detachShots(user, group, shot);
        lifecycle.detachOutfits(user, group, shot);
        lifecycle.references(user, group, shot);
        Long series = row.seriesId();
        if (series != null) {
            Long replacement = lifecycle.firstVisible(user, series, group, shot);
            lifecycle.adjustSeries(user, series, group, shot, replacement);
        }
        if (shot == null) {
            lifecycle.calls(user, group);
            lifecycle.participants(user, group);
            lifecycle.shots(user, group);
            lifecycle.removeGroup(user, group);
            if (series != null) lifecycle.removeEmptySeries(user, series);
        }
        for (Long asset : assets) references.release(user, asset);
    }

    private static ApiException denied() {
        return new ApiException(409, "ACTION_NOT_ALLOWED", "当前状态不能执行此操作");
    }

    private static ApiException missing() {
        return new ApiException(404, "DESIGN_NOT_FOUND", "设计记录不存在");
    }
}
