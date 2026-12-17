package cc.riskswap.lookmate.common.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class StudioRecordDto {
    private String groupId;
    private String kind;
    private String status;
    private String createdAt;
    private String variation;
    private String seriesId;
    private String sourceGroupId;
    private String sourceShotId;
    private Integer sourcePosition;
    private Integer sourceRoundNumber;
    private Integer roundNumber;
    private Integer waitingCount;
    private String requirements;
    @JsonIgnore
    private boolean active;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private List<Setting> settings;

    public record Setting(String label, String value) {}

    private boolean favorited;
    @JsonIgnore
    private boolean planned;
    @JsonIgnore
    private boolean unavailableParticipants;
    @JsonIgnore
    private boolean retried;

    private int total;
    private int succeeded;
    private int failed;
    private int unknown;
    private String code;
    private String summary;
    private final List<Participant> participants = new ArrayList<>();
    private final List<Shot> shots = new ArrayList<>();
    private List<String> actions = List.of();

    @Getter
    @Setter
    public static class Participant {
        @JsonIgnore
        private String groupId;
        private String personId;
        private String name;
        private String roleKey;

        @JsonIgnore
        private String styling;

        @JsonInclude(JsonInclude.Include.NON_NULL)
        private List<RealItem> realItems;

        @JsonInclude(JsonInclude.Include.NON_NULL)
        private List<String> virtualClothing;
    }

    public record RealItem(String dressId, String ownerPersonId, String name) {}

    @Getter
    @Setter
    public static class Shot {
        @JsonIgnore
        private String groupId;
        private String shotId;
        private int position;
        private String status;
        private String outputFileId;
        private String code;
        private String sourceShotId;
        private boolean favorited;
        private List<String> actions = List.of();
        @JsonIgnore
        private boolean planned;
        @JsonIgnore
        private boolean retried;
    }
}
