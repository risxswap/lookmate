package cc.riskswap.lookmate.dao.entity;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class PersonPhotoRow {
    private Long id;
    private Long userId;
    private Long personId;
    private Long fileId;
    private String angle;
    private int position;
}
