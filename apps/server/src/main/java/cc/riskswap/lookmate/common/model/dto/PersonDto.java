package cc.riskswap.lookmate.common.model.dto;

import cc.riskswap.lookmate.dao.entity.PersonRow;
import java.time.ZoneOffset;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class PersonDto {
    private String id;
    private String name;
    private String relationship;
    private String gender;
    private String birthDate;
    private String status;
    private String version;
    private Boolean isDefault;
    private String photoConsentAt;

    public static PersonDto from(PersonRow row, Long defaultPersonId) {
        var dto = new PersonDto();
        dto.setId(row.getId().toString());
        dto.setName(row.getName());
        dto.setRelationship(row.getRelationship());
        dto.setGender(row.getGender());
        dto.setBirthDate(row.getBirthDate() == null ? null : row.getBirthDate().toString());
        dto.setStatus(row.getStatus());
        dto.setVersion(row.getVersion().toString());
        dto.setIsDefault(row.getId().equals(defaultPersonId));
        if (row.getPhotoConsentAt() != null)
            dto.setPhotoConsentAt(row.getPhotoConsentAt().toInstant(ZoneOffset.UTC).toString());
        return dto;
    }
}
