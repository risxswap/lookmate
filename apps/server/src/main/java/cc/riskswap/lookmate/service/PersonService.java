package cc.riskswap.lookmate.service;

import static cc.riskswap.lookmate.common.model.param.PersonParameters.*;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.dto.PageDto;
import cc.riskswap.lookmate.common.model.dto.PersonDto;
import cc.riskswap.lookmate.common.model.param.ProfileParameters;
import cc.riskswap.lookmate.common.model.param.RecordParameters;
import cc.riskswap.lookmate.common.model.param.StrictRequestBody;
import cc.riskswap.lookmate.common.util.PersonCreationHash;
import cc.riskswap.lookmate.dao.entity.PersonRow;
import cc.riskswap.lookmate.dao.entity.UserEntity;
import cc.riskswap.lookmate.dao.mapper.PersonMapper;
import cc.riskswap.lookmate.dao.mapper.RecommendationMapper;
import cc.riskswap.lookmate.dao.mapper.UserMapper;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PersonService {
    private final UserMapper users;
    private final PersonMapper people;
    private final RecommendationMapper recommendations;
    private final Clock clock;
    private final int maxActive;

    public PersonService(
            UserMapper users,
            PersonMapper people,
            RecommendationMapper recommendations,
            Clock clock,
            @Value("${lookmate.people.max-active:20}") int maxActive) {
        if (maxActive < 1)
            throw new IllegalArgumentException("lookmate.people.max-active must be positive");
        this.users = users;
        this.people = people;
        this.recommendations = recommendations;
        this.clock = clock;
        this.maxActive = maxActive;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageDto<PersonDto> list(Long userId, String status, String page, String pageSize) {
        if (status == null) status = "ACTIVE";
        if (!status.equals("ACTIVE") && !status.equals("ARCHIVED")) throw invalid();
        int number = RecordParameters.page(page, 1, Integer.MAX_VALUE);
        int size = RecordParameters.page(pageSize, 20, 100);
        Long defaultId = account(users.selectById(userId)).getDefaultPersonId();
        long total = people.count(userId, status);
        var items =
                people.list(userId, status, size, (number - 1L) * size).stream()
                        .map(row -> PersonDto.from(row, defaultId))
                        .toList();
        return new PageDto<>(items, number, size, total);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PersonDto get(Long userId, Long id) {
        var row = require(people.find(userId, id));
        return PersonDto.from(row, account(users.selectById(userId)).getDefaultPersonId());
    }

    public PersonRow requireActive(Long userId, Long personId) {
        return active(people.find(userId, personId));
    }

    /** 供人物资源写入使用，锁持续到调用方事务结束。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public PersonRow lockActive(Long userId, Long personId) {
        account(users.lock(userId));
        return active(people.lock(userId, personId));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public PersonRow lockActive(Long userId, Long personId, Long version) {
        var row = lockActive(userId, personId);
        checkVersion(row, version);
        return row;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PersonDto create(Long userId, String body) {
        var fields = StrictRequestBody.parse(body, "name", "relationship", "clientRequestId");
        var key = requestId(fields.get("clientRequestId"));
        var name = name(fields.get("name"));
        var relationship = relationship(fields.get("relationship"));
        var hash = PersonCreationHash.of(name, relationship);
        var user = account(users.lock(userId));
        var prior = people.byRequest(userId, key);
        if (prior != null) {
            if (!MessageDigest.isEqual(prior.getCreateHash(), hash))
                throw new ApiException(409, "IDEMPOTENCY_CONFLICT", "该创建请求已用于其他人物资料");
            return PersonDto.from(prior, user.getDefaultPersonId());
        }
        checkRoom(userId);
        var row = new PersonRow();
        row.setUserId(userId);
        row.setName(name);
        row.setRelationship(relationship);
        row.setClientRequestId(key);
        row.setCreateHash(hash);
        people.insert(row);
        return PersonDto.from(people.find(userId, row.getId()), user.getDefaultPersonId());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PersonDto patch(Long userId, Long id, String body) {
        var fields =
                StrictRequestBody.parse(
                        body, "version", "name", "relationship", "gender", "birthDate");
        var expected = version(fields.get("version"));
        if (fields.size() == 1) throw invalid();
        var user = account(users.lock(userId));
        var row = active(people.lock(userId, id));
        checkVersion(row, expected);
        if (fields.containsKey("name")) row.setName(name(fields.get("name")));
        if (fields.containsKey("relationship"))
            row.setRelationship(relationship(fields.get("relationship")));
        if (fields.containsKey("gender"))
            row.setGender(ProfileParameters.gender(fields.get("gender"), false));
        if (fields.containsKey("birthDate"))
            row.setBirthDate(ProfileParameters.birthDate(fields.get("birthDate"), clock));
        return save(row, user);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PersonDto archive(Long userId, Long id, String body) {
        var fields = StrictRequestBody.parse(body, "version", "replacementPersonId");
        var expected = version(fields.get("version"));
        Long next =
                fields.containsKey("replacementPersonId")
                        ? ProfileParameters.id(fields.get("replacementPersonId"))
                        : null;
        var user = account(users.lock(userId));
        boolean isDefault = id.equals(user.getDefaultPersonId());
        // 同时锁定原档案与接替档案时始终按 ID 升序。
        if (isDefault && next != null && next < id) active(people.lock(userId, next));
        var row = active(people.lock(userId, id));
        checkVersion(row, expected);
        if (user.getActiveGroupId() != null
                && people.participates(userId, user.getActiveGroupId(), id))
            throw conflict("该人物参与的设计尚未完成");
        if (isDefault) {
            if (next == null || next.equals(id)) throw conflict("请先选择另一位可用人物接替默认人物");
            if (next > id) active(people.lock(userId, next));
            if (users.setDefaultPerson(userId, next) != 1) throw conflict("接替人物不可用");
            user.setDefaultPersonId(next);
        } else if (next != null) throw invalid();
        row.setStatus("ARCHIVED");
        return save(row, user);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PersonDto restore(Long userId, Long id, String body) {
        var expected = version(StrictRequestBody.parse(body, "version").get("version"));
        var user = account(users.lock(userId));
        var row = require(people.lock(userId, id));
        checkVersion(row, expected);
        if (!"ARCHIVED".equals(row.getStatus())) throw conflict("只能恢复已归档人物");
        checkRoom(userId);
        row.setStatus("ACTIVE");
        var restored = save(row, user);
        recommendations.scheduleRestored(userId, id);
        return restored;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PersonDto consent(Long userId, Long id, String body) {
        var fields = StrictRequestBody.parse(body, "version", "accepted");
        if (!Boolean.TRUE.equals(fields.get("accepted"))) throw invalid();
        var expected = version(fields.get("version"));
        var user = account(users.lock(userId));
        var row = active(people.lock(userId, id));
        if (row.getPhotoConsentAt() != null) return PersonDto.from(row, user.getDefaultPersonId());
        checkVersion(row, expected);
        row.setPhotoConsentAt(
                LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)
                        .truncatedTo(ChronoUnit.MILLIS));
        return save(row, user);
    }

    private PersonDto save(PersonRow row, UserEntity user) {
        if (people.update(row) != 1) throw stale();
        row.setVersion(row.getVersion() + 1);
        return PersonDto.from(row, user.getDefaultPersonId());
    }

    private void checkRoom(Long userId) {
        if (people.count(userId, "ACTIVE") >= maxActive)
            throw new ApiException(409, "PERSON_LIMIT_REACHED", "可用人物已达上限，请先归档其他人物");
    }

    private static UserEntity account(UserEntity user) {
        if (user == null || !"ACTIVE".equals(user.getStatus()))
            throw new ApiException(401, "UNAUTHORIZED", "请重新登录");
        return user;
    }

    private static PersonRow require(PersonRow row) {
        if (row == null) throw new ApiException(404, "PERSON_NOT_FOUND", "人物不存在");
        return row;
    }

    private static PersonRow active(PersonRow row) {
        if (!"ACTIVE".equals(require(row).getStatus())) throw conflict("请先恢复已归档人物");
        return row;
    }

    private static void checkVersion(PersonRow row, Long expected) {
        if (!row.getVersion().equals(expected)) throw stale();
    }

    private static ApiException stale() {
        return new ApiException(409, "VERSION_CONFLICT", "人物资料已更新，请刷新后重试");
    }

    private static ApiException conflict(String message) {
        return new ApiException(409, "ACTION_NOT_ALLOWED", message);
    }
}
