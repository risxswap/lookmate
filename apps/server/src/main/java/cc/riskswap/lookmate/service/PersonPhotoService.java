package cc.riskswap.lookmate.service;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.dto.PersonPhotosDto;
import cc.riskswap.lookmate.common.model.param.PersonParameters;
import cc.riskswap.lookmate.common.model.param.ProfileParameters;
import cc.riskswap.lookmate.common.model.param.StrictRequestBody;
import cc.riskswap.lookmate.dao.entity.PersonPhotoRow;
import cc.riskswap.lookmate.dao.entity.PersonRow;
import cc.riskswap.lookmate.dao.mapper.FileMapper;
import cc.riskswap.lookmate.dao.mapper.PersonMapper;
import cc.riskswap.lookmate.dao.mapper.PersonPhotoMapper;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PersonPhotoService {
    private static final String PERSON_PHOTO = "PERSON_PHOTO";
    private static final Set<String> ANGLES =
            Set.of("PORTRAIT", "LEFT_FACE", "RIGHT_FACE", "FULL_BODY", "SIDE_BODY", "SUPPLEMENT");
    private final PersonService people;
    private final PersonMapper persons;
    private final PersonPhotoMapper photos;
    private final FileMapper files;
    private final FileReferenceService references;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PersonPhotosDto list(Long userId, Long personId) {
        return PersonPhotosDto.from(
                people.requireActive(userId, personId), photos.list(userId, personId));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PersonPhotosDto save(Long userId, Long personId, String body) {
        var fields =
                StrictRequestBody.parse(
                        body, "version", "angle", "position", "fileId", "replacePhotoId");
        var version = PersonParameters.version(fields.get("version"));
        var fileId = ProfileParameters.id(fields.get("fileId"));
        var replaceId =
                fields.containsKey("replacePhotoId")
                        ? ProfileParameters.id(fields.get("replacePhotoId"))
                        : null;
        if (!(fields.get("angle") instanceof String angle)
                || !ANGLES.contains(angle)
                || !(fields.get("position") instanceof Integer position)
                || position < 1
                || position > ("SUPPLEMENT".equals(angle) ? 5 : 1))
            throw new ApiException(400, "INVALID_ARGUMENT", "照片角度或位置不正确");

        var person = people.lockActive(userId, personId, version);
        if (person.getPhotoConsentAt() == null)
            throw new ApiException(409, "PHOTO_CONSENT_REQUIRED", "请先确认照片使用授权");

        var existing = photos.list(userId, personId);
        var previous = replaceId == null ? null : require(existing, replaceId);
        if (previous != null
                && (!angle.equals(previous.getAngle()) || position != previous.getPosition()))
            throw conflict();
        for (var photo : existing) {
            if (photo.getFileId().equals(fileId)
                    || (previous == null
                            && angle.equals(photo.getAngle())
                            && position == photo.getPosition())) throw conflict();
        }
        if (previous != null) {
            // All affected files must be locked in ascending order before releasing the old slot.
            files.lock(userId, Math.min(previous.getFileId(), fileId));
            files.lock(userId, Math.max(previous.getFileId(), fileId));
            remove(previous);
        } else {
            files.lock(userId, fileId);
        }
        var row = new PersonPhotoRow();
        row.setUserId(userId);
        row.setPersonId(personId);
        row.setFileId(fileId);
        row.setAngle(angle);
        row.setPosition(position);
        photos.insert(row);
        references.retain(
                userId, fileId, PERSON_PHOTO, personId, PERSON_PHOTO, row.getId(), angle, position);
        return changed(person);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PersonPhotosDto delete(Long userId, Long personId, Long photoId, Long version) {
        var person = people.lockActive(userId, personId, version);
        var row = require(photos.list(userId, personId), photoId);
        files.lock(userId, row.getFileId());
        remove(row);
        return changed(person);
    }

    private void remove(PersonPhotoRow row) {
        if (photos.delete(row) != 1) throw conflict();
        references.unlink(
                row.getUserId(),
                row.getFileId(),
                PERSON_PHOTO,
                row.getId(),
                row.getAngle(),
                row.getPosition());
    }

    private PersonPhotosDto changed(PersonRow person) {
        if (persons.bumpVersion(person.getUserId(), person.getId(), person.getVersion()) != 1)
            throw new ApiException(409, "VERSION_CONFLICT", "人物资料已更新，请刷新后重试");
        person.setVersion(person.getVersion() + 1);
        return PersonPhotosDto.from(person, photos.list(person.getUserId(), person.getId()));
    }

    private static PersonPhotoRow require(List<PersonPhotoRow> rows, Long id) {
        return rows.stream()
                .filter(row -> id.equals(row.getId()))
                .findFirst()
                .orElseThrow(() -> new ApiException(404, "PERSON_PHOTO_NOT_FOUND", "人物照片不存在"));
    }

    private static ApiException conflict() {
        return new ApiException(409, "PHOTO_SLOT_CONFLICT", "照片已使用或位置已变更，请刷新后重试");
    }
}
