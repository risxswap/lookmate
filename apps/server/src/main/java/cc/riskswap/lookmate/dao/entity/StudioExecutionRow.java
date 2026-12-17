package cc.riskswap.lookmate.dao.entity;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class StudioExecutionRow {
    private Long userId;
    private Long groupId;
    private Long shotId;
    private int shotCount;
    private int saveFailures;
    private String kind;
    private String status;
    private String shotStatus;
    private String inputSnapshot;
    private String configSnapshot;
    private String planSnapshot;
    private String attemptToken;
    private String imageToken;
    private Boolean expired;
    private Boolean due;

    public boolean saving() {
        return "SAVING".equals(shotStatus);
    }

    public boolean evaluation() {
        return "OUTFIT_EVALUATION".equals(kind);
    }

    public boolean planning() {
        return "QUEUED".equals(status)
                || "PLANNING".equals(status)
                || (cancelling() && shotId == null);
    }

    public boolean cancelling() {
        return "CANCELLING".equals(status);
    }
}
