package cc.riskswap.lookmate.common.model.dto;

import cc.riskswap.lookmate.dao.entity.PersonPhotoRow;
import cc.riskswap.lookmate.dao.entity.PersonRow;
import java.time.ZoneOffset;
import java.util.List;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public class PersonPhotosDto {
    private final String version;
    private final String photoConsentAt;
    private final List<Photo> photos;

    @Getter
    @RequiredArgsConstructor
    public static class Photo {
        private final String id;
        private final String fileId;
        private final String angle;
        private final int position;
    }

    public static PersonPhotosDto from(PersonRow person, List<PersonPhotoRow> rows) {
        var consent = person.getPhotoConsentAt();
        return new PersonPhotosDto(
                person.getVersion().toString(),
                consent == null ? null : consent.toInstant(ZoneOffset.UTC).toString(),
                rows.stream()
                        .map(
                                row ->
                                        new Photo(
                                                row.getId().toString(),
                                                row.getFileId().toString(),
                                                row.getAngle(),
                                                row.getPosition()))
                        .toList());
    }
}
