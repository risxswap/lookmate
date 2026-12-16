package cc.riskswap.lookmate.dao.entity;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class StudioDressRow extends FileAssetRow {
    private Long dressId;
    private Long dressVersion;
    private Long imageRevision;
    private String categoryCode;
    private String dressName;
    private String color;
}
