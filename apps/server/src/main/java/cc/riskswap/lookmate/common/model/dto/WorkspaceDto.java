package cc.riskswap.lookmate.common.model.dto;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class WorkspaceDto {
    private String defaultPersonId;
    private PersonDto currentPerson;
    private WorkspaceGroupDto activeGroup;
    private java.util.List<WorkspaceGroupDto> recentGroups;
}
