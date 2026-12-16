package cc.riskswap.lookmate.service;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.dto.*;
import cc.riskswap.lookmate.common.model.param.*;
import cc.riskswap.lookmate.dao.entity.*;
import cc.riskswap.lookmate.dao.mapper.*;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@RequiredArgsConstructor
public class PersonProfileService {

    private final PersonProfileMapper mapper;
    private final PersonMapper people;
    private final PersonService persons;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ProfileDto get(Long user, Long person) {
        return dto(persons.requireActive(user, person));
    }

    private PersonRow edit(Long user, Long person, Map<String, Object> body) {
        var version = PersonParameters.version(body.get("version"));
        if (version == Long.MAX_VALUE) throw conflict();
        return persons.lockActive(user, person, version);
    }

    private ProfileDto save(PersonRow row) {
        if (people.update(row) != 1) throw conflict();
        row.setVersion(row.getVersion() + 1);
        return dto(row);
    }

    private ProfileDto dto(PersonRow row) {
        var result = new ProfileDto();
        var user = row.getUserId();
        var person = row.getId();
        result.setId(person.toString());
        result.setUsername(mapper.username(user));
        result.setDisplayName(row.getName());
        result.setGender(row.getGender());
        result.setBirthDate(row.getBirthDate() == null ? null : row.getBirthDate().toString());
        result.setVersion(row.getVersion().toString());
        var preference = mapper.preference(user, person);
        result.setPreferences(preference == null ? null : PreferenceParameters.values(preference));
        var current = mapper.currentMeasurement(user, person);
        if (current != null) {
            result.setCurrentMeasurementId(current.getId().toString());
            result.setCurrentMeasurement(measurementDto(current));
        }
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ProfileDto saveForm(Long user, Long person, Map<String, Object> body) {
        requireCompleteFields(
                body,
                Set.of(
                        "version",
                        "displayName",
                        "gender",
                        "birthDate",
                        "measurements",
                        "preferences"));
        var sizes = completeObject(body.get("measurements"), ProfileParameters.MEASUREMENTS);
        var preferenceFields = new HashSet<>(PreferenceParameters.ARRAYS);
        preferenceFields.addAll(PreferenceParameters.TEXTS);
        var preferenceBody = completeObject(body.get("preferences"), preferenceFields);
        var normalizedPreferences = PreferenceParameters.patch(preferenceBody);
        PreferenceParameters.validateMerged(normalizedPreferences);

        var name = PersonParameters.name(body.get("displayName"));
        var gender = ProfileParameters.gender(body.get("gender"), false);
        var birthday = ProfileParameters.birthDate(body.get("birthDate"), clock);
        var values = measurementValues(user, person, sizes);
        var preferenceRow = PreferenceParameters.row(user, normalizedPreferences);
        preferenceRow.setPersonId(person);

        var profile = edit(user, person, body);
        profile.setName(name);
        profile.setGender(gender);
        profile.setBirthDate(birthday);
        saveCurrent(values);
        int changed =
                mapper.preference(user, person) == null
                        ? mapper.createPreference(preferenceRow)
                        : mapper.updatePreference(preferenceRow);
        if (changed != 1) throw conflict();
        return save(profile);
    }

    private static void requireCompleteFields(Map<String, Object> body, Set<String> fields) {
        if (body == null || !body.keySet().equals(fields)) throw ProfileParameters.invalid();
    }

    private static Map<String, Object> completeObject(Object value, Set<String> fields) {
        if (!(value instanceof Map<?, ?> source) || !source.keySet().equals(fields))
            throw ProfileParameters.invalid();
        var result = new LinkedHashMap<String, Object>();
        for (String field : fields) result.put(field, source.get(field));
        return result;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageDto<MeasurementDto> measurements(
            Long user, Long person, String pageValue, String sizeValue) {
        int page = RecordParameters.page(pageValue, 1, Integer.MAX_VALUE),
                size = RecordParameters.page(sizeValue, 20, 100);
        persons.requireActive(user, person);
        return new PageDto<>(
                mapper.measurements(user, person, size, ((long) page - 1) * size).stream()
                        .map(PersonProfileService::measurementDto)
                        .toList(),
                page,
                size,
                mapper.measurementCount(user, person));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public MeasurementSaveDto createMeasurement(Long user, Long person, Map<String, Object> body) {
        var profile = measurementEdit(user, person, body);
        var row = measurementValues(user, person, body);
        row.setRecordKind("HISTORY");
        if (mapper.createMeasurement(row) != 1) throw conflict();
        Long historyId = row.getId();
        saveCurrent(row);
        var result = new MeasurementSaveDto();
        result.setProfile(save(profile));
        result.setMeasurement(measurementDto(requireHistory(user, person, historyId)));
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ProfileDto saveCurrentMeasurement(Long user, Long person, Map<String, Object> body) {
        var profile = measurementEdit(user, person, body);
        var current = mapper.currentMeasurement(user, person);
        var values =
                current == null
                        ? measurementValues(user, person, body)
                        : applyMeasurements(current, body);
        persistCurrent(values);
        return save(profile);
    }

    private PersonRow measurementEdit(Long user, Long person, Map<String, Object> body) {
        var allowed = new HashSet<>(ProfileParameters.MEASUREMENTS);
        allowed.add("version");
        allowed.add("gender");
        ProfileParameters.fields(body, allowed);
        String gender = ProfileParameters.gender(body.get("gender"), true);
        var profile = edit(user, person, body);
        profile.setGender(gender);
        return profile;
    }

    private MeasurementRow measurementValues(Long user, Long person, Map<String, Object> body) {
        var row = new MeasurementRow();
        row.setUserId(user);
        row.setPersonId(person);
        return applyMeasurements(row, body);
    }

    private static MeasurementRow applyMeasurements(MeasurementRow row, Map<String, Object> body) {
        if (body.containsKey("height"))
            row.setHeight(ProfileParameters.measurement(body.get("height")));
        if (body.containsKey("weight"))
            row.setWeight(ProfileParameters.measurement(body.get("weight")));
        if (body.containsKey("neck")) row.setNeck(ProfileParameters.measurement(body.get("neck")));
        if (body.containsKey("chest"))
            row.setChest(ProfileParameters.measurement(body.get("chest")));
        if (body.containsKey("underbust"))
            row.setUnderbust(ProfileParameters.measurement(body.get("underbust")));
        if (body.containsKey("waist"))
            row.setWaist(ProfileParameters.measurement(body.get("waist")));
        if (body.containsKey("abdomen"))
            row.setAbdomen(ProfileParameters.measurement(body.get("abdomen")));
        if (body.containsKey("hip")) row.setHip(ProfileParameters.measurement(body.get("hip")));
        if (body.containsKey("shoulder"))
            row.setShoulder(ProfileParameters.measurement(body.get("shoulder")));
        if (body.containsKey("backWidth"))
            row.setBackWidth(ProfileParameters.measurement(body.get("backWidth")));
        if (body.containsKey("armLength"))
            row.setArmLength(ProfileParameters.measurement(body.get("armLength")));
        if (body.containsKey("upperArm"))
            row.setUpperArm(ProfileParameters.measurement(body.get("upperArm")));
        if (body.containsKey("forearm"))
            row.setForearm(ProfileParameters.measurement(body.get("forearm")));
        if (body.containsKey("wrist"))
            row.setWrist(ProfileParameters.measurement(body.get("wrist")));
        if (body.containsKey("frontWaistLength"))
            row.setFrontWaistLength(ProfileParameters.measurement(body.get("frontWaistLength")));
        if (body.containsKey("backWaistLength"))
            row.setBackWaistLength(ProfileParameters.measurement(body.get("backWaistLength")));
        if (body.containsKey("inseam"))
            row.setInseam(ProfileParameters.measurement(body.get("inseam")));
        if (body.containsKey("outseam"))
            row.setOutseam(ProfileParameters.measurement(body.get("outseam")));
        if (body.containsKey("thigh"))
            row.setThigh(ProfileParameters.measurement(body.get("thigh")));
        if (body.containsKey("knee")) row.setKnee(ProfileParameters.measurement(body.get("knee")));
        if (body.containsKey("calf")) row.setCalf(ProfileParameters.measurement(body.get("calf")));
        if (body.containsKey("ankle"))
            row.setAnkle(ProfileParameters.measurement(body.get("ankle")));
        if (body.containsKey("head")) row.setHead(ProfileParameters.measurement(body.get("head")));
        if (body.containsKey("leftFootLength"))
            row.setLeftFootLength(ProfileParameters.measurement(body.get("leftFootLength")));
        if (body.containsKey("rightFootLength"))
            row.setRightFootLength(ProfileParameters.measurement(body.get("rightFootLength")));
        if (body.containsKey("leftFootWidth"))
            row.setLeftFootWidth(ProfileParameters.measurement(body.get("leftFootWidth")));
        if (body.containsKey("rightFootWidth"))
            row.setRightFootWidth(ProfileParameters.measurement(body.get("rightFootWidth")));
        return row;
    }

    // 同一账号和人物已锁定，历史快照只复制尺寸，当前记录始终使用独立 ID。
    private void saveCurrent(MeasurementRow values) {
        var current = mapper.currentMeasurement(values.getUserId(), values.getPersonId());
        values.setId(current == null ? null : current.getId());
        persistCurrent(values);
    }

    private void persistCurrent(MeasurementRow values) {
        values.setRecordKind("CURRENT");
        int changed =
                values.getId() == null
                        ? mapper.createMeasurement(values)
                        : mapper.updateCurrentMeasurement(values);
        if (changed != 1) throw conflict();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ProfileDto currentMeasurement(Long user, Long person, Map<String, Object> body) {
        ProfileParameters.fields(body, Set.of("version", "measurementId"));
        if (!body.containsKey("measurementId")) throw ProfileParameters.invalid();
        var profile = edit(user, person, body);
        Long id =
                body.get("measurementId") == null
                        ? null
                        : ProfileParameters.id(body.get("measurementId"));
        if (id == null) {
            mapper.clearCurrentMeasurement(user, person);
        } else {
            saveCurrent(requireHistory(user, person, id));
        }
        return save(profile);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteMeasurement(
            Long user, Long person, String idValue, Map<String, Object> body) {
        ProfileParameters.fields(body, Set.of("version"));
        Long id = RecordParameters.id(idValue);
        var profile = edit(user, person, body);
        if (mapper.deleteMeasurement(user, person, id) != 1) throw missingHistory();
        if (people.bumpVersion(user, person, profile.getVersion()) != 1) throw conflict();
    }

    private MeasurementRow requireHistory(Long user, Long person, Long id) {
        var history = mapper.history(user, person, id);
        if (history == null) throw missingHistory();
        return history;
    }

    private static ApiException missingHistory() {
        return new ApiException(404, "MEASUREMENT_NOT_FOUND", "尺寸历史不存在");
    }

    private static MeasurementDto measurementDto(MeasurementRow row) {
        var dto = new MeasurementDto();
        dto.setId(row.getId().toString());
        dto.setCreatedAt(utc(row.getCreatedAt()));
        dto.setUpdatedAt(utc(row.getUpdatedAt()));
        dto.setCurrent("CURRENT".equals(row.getRecordKind()));
        dto.setHeight(row.getHeight());
        dto.setWeight(row.getWeight());
        dto.setNeck(row.getNeck());
        dto.setChest(row.getChest());
        dto.setUnderbust(row.getUnderbust());
        dto.setWaist(row.getWaist());
        dto.setAbdomen(row.getAbdomen());
        dto.setHip(row.getHip());
        dto.setShoulder(row.getShoulder());
        dto.setBackWidth(row.getBackWidth());
        dto.setArmLength(row.getArmLength());
        dto.setUpperArm(row.getUpperArm());
        dto.setForearm(row.getForearm());
        dto.setWrist(row.getWrist());
        dto.setFrontWaistLength(row.getFrontWaistLength());
        dto.setBackWaistLength(row.getBackWaistLength());
        dto.setInseam(row.getInseam());
        dto.setOutseam(row.getOutseam());
        dto.setThigh(row.getThigh());
        dto.setKnee(row.getKnee());
        dto.setCalf(row.getCalf());
        dto.setAnkle(row.getAnkle());
        dto.setHead(row.getHead());
        dto.setLeftFootLength(row.getLeftFootLength());
        dto.setRightFootLength(row.getRightFootLength());
        dto.setLeftFootWidth(row.getLeftFootWidth());
        dto.setRightFootWidth(row.getRightFootWidth());
        return dto;
    }

    private static String utc(LocalDateTime date) {
        return date.toInstant(ZoneOffset.UTC).toString();
    }

    private static ApiException conflict() {
        return new ApiException(409, "VERSION_CONFLICT", "个人资料已更新或版本已达上限，请刷新比较后重试");
    }
}
