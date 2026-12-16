package cc.riskswap.lookmate.common.model.dto;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class WorkspaceGroupDto {
    private String groupId;
    private String kind;
    private String status;
    private String createdAt;
    private String coverFileId;
    private java.util.List<String> participantNames;
}
