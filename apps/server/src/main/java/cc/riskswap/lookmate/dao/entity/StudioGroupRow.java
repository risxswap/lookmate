package cc.riskswap.lookmate.dao.entity;

import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class StudioGroupRow {
    private Long id;
    private Long sourceShotId;
    private Long sourceGroupId;
    private Long seriesId;
    private Long userId;
    private String clientRequestId;
    private byte[] requestHash;
    private String kind;
    private String origin;
    private String status;
    private int shotCount;
    private String variation;
    private String inputSnapshot;
    private String configSnapshot;
    private LocalDateTime hiddenAt;
}
