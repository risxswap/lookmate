package cc.riskswap.lookmate.common.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.ArrayList;
import java.util.List;
import lombok.*;

@Getter
@Setter
public class FavoriteDto {
    private String id;
    private String targetType;
    private String targetId;
    private String groupId;
    private String shotId;
    private String createdAt;
    private List<String> collectionIds = new ArrayList<>();
    private List<Shot> shots = new ArrayList<>();

    public String getOutputFileId() {
        return shots.isEmpty() ? null : shots.getFirst().outputFileId();
    }

    public record Shot(
            @JsonIgnore String favoriteId, String shotId, int position, String outputFileId) {}
}
