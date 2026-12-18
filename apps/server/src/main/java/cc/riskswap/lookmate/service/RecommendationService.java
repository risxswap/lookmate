package cc.riskswap.lookmate.service;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.dto.RecommendationDto;
import cc.riskswap.lookmate.common.model.param.RecommendationParameters;
import cc.riskswap.lookmate.dao.entity.PersonRow;
import cc.riskswap.lookmate.dao.mapper.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
public class RecommendationService {
    private final RecommendationMapper mapper;
    private final PersonMapper people;
    private final UserMapper users;
    private final ObjectMapper json;

    @Value("${lookmate.recommend.release:lm1}")
    private String release;

    @Value("${lookmate.recommend.use-delay-seconds:600}")
    private int delaySeconds;

    private static void check(PersonRow person) {
        if (person == null || !"ACTIVE".equals(person.getStatus()))
            throw new ApiException(404, "PERSON_NOT_FOUND", "人物不存在");
    }

    private void lock(Long user, Long person) {
        var account = users.lock(user);
        if (account == null || !"ACTIVE".equals(account.getStatus()))
            throw new ApiException(401, "UNAUTHENTICATED", "请重新登录");
        check(people.lock(user, person));
    }

    RecommendationMapper.Profile requireProfile(Long user, Long person) {
        check(people.find(user, person));
        return mapper.preference(user, person);
    }

    private RecommendationDto dto(RecommendationMapper.Profile row) {
        if (row == null) return new RecommendationDto(List.of(), "0");
        return new RecommendationDto(
                row.followedChannels() == null
                        ? List.of()
                        : List.of(json.readValue(row.followedChannels(), String[].class)),
                row.channelVersion().toString());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public RecommendationDto get(Long user, Long person) {
        return dto(requireProfile(user, person));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RecommendationDto save(Long user, Long person, String body) {
        var edit = RecommendationParameters.preferences(body);
        lock(user, person);
        var row = mapper.preference(user, person);
        var current = dto(row);
        if (current.channels().equals(edit.channels())) return current;
        if (!current.version().equals(Long.toString(edit.version())))
            throw new ApiException(409, "VERSION_CONFLICT", "频道已更新，请刷新后再保存");
        if (row == null) mapper.create(user, person);
        mapper.follow(user, person, json.writeValueAsString(edit.channels()));
        return dto(mapper.preference(user, person));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void recordUse(Long user, Long person, String body) {
        var event = RecommendationParameters.event(body);
        lock(user, person);
        // Requests retried after a catalog release must still match the original versions.
        var previous = mapper.prior(user, person, event.eventId());
        if (!previous.isEmpty()) {
            if (!previous.equals(event.items()))
                throw new ApiException(409, "IDEMPOTENCY_CONFLICT", "该请求已登记其他素材");
            return;
        }
        var materials = mapper.materials(release, event.items());
        if (materials.size() != event.items().size())
            throw new ApiException(409, "CATALOG_STALE", "素材版本已更新或下架");
        if (mapper.preference(user, person) == null) mapper.create(user, person);
        mapper.recordUse(user, person, event.eventId(), materials);
        mapper.schedule(user, person, delaySeconds);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void clear(Long user, Long person) {
        lock(user, person);
        // Keep the batch counter monotonic so stale pagination cannot select a future batch.
        mapper.invalidate(user, person);
        mapper.clearUses(user, person);
        mapper.clearRanks(user, person);
    }
}
