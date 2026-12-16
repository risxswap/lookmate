package cc.riskswap.lookmate.service;

import static cc.riskswap.lookmate.common.model.param.RecordParameters.*;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.dao.mapper.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@RequiredArgsConstructor
public class StudioSeriesService {
    private final StudioSeriesMapper series;
    private final UserMapper users;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> pageOf(Long user, String id, String number, String size) {
        Long seriesId = id(id);
        int index = page(number, 1, Integer.MAX_VALUE);
        int limit = page(size, 20, 100);
        var cover = series.cover(user, seriesId);
        if (cover == null) throw missing();
        long total = series.count(user, seriesId);
        long offset = (index - 1L) * limit;
        var result = new LinkedHashMap<String, Object>();
        result.put("coverShotId", cover.coverShotId());
        if (index == 1) {
            result.put("coverShot", cover.shot());
        }
        result.put("version", cover.version());
        result.put("page", index);
        result.put("pageSize", limit);
        result.put("total", total);
        result.put(
                "items", offset >= total ? List.of() : series.shots(user, seriesId, limit, offset));
        return result;
    }

    @Transactional
    public Map<String, String> cover(Long user, String value, Map<String, Object> body) {
        Long seriesId = id(value);
        if (!body.keySet().equals(Set.of("shotId", "version"))
                || !(body.get("shotId") instanceof String shot)) throw invalid();
        Long shotId = id(shot);
        long version =
                "0".equals(body.get("version"))
                        ? 0
                        : id(body.get("version") instanceof String expected ? expected : null);
        var account = users.lock(user);
        if (account == null || !"ACTIVE".equals(account.getStatus()))
            throw new ApiException(401, "UNAUTHORIZED", "请重新登录");
        if (!series.contains(user, seriesId, shotId)) throw missing();
        if (series.change(user, seriesId, shotId, version) != 1)
            throw new ApiException(409, "VERSION_CONFLICT", "系列封面已变更，请刷新后再试");
        return Map.of("coverShotId", shot, "version", Long.toString(version + 1));
    }

    private static ApiException missing() {
        return new ApiException(404, "SERIES_NOT_FOUND", "系列或图片不可用");
    }
}
