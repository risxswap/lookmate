package cc.riskswap.lookmate.service;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.dto.PersonDto;
import cc.riskswap.lookmate.common.model.dto.WorkspaceDto;
import cc.riskswap.lookmate.common.model.param.RecordParameters;
import cc.riskswap.lookmate.dao.mapper.PersonMapper;
import cc.riskswap.lookmate.dao.mapper.WorkspaceMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class WorkspaceService {
    private final PersonMapper people;
    private final WorkspaceMapper groups;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public WorkspaceDto workspace(Long userId, String personId) {
        Long selected = personId == null ? null : RecordParameters.id(personId);
        var primary = people.findDefault(userId);
        if (primary == null) throw new ApiException(409, "DEFAULT_PERSON_UNAVAILABLE", "默认人物不可用");
        var current =
                selected == null || selected.equals(primary.getId())
                        ? primary
                        : people.find(userId, selected);
        if (current == null || !"ACTIVE".equals(current.getStatus()))
            throw new ApiException(404, "PERSON_NOT_FOUND", "人物不存在或已归档");
        var workspace = new WorkspaceDto();
        workspace.setDefaultPersonId(primary.getId().toString());
        workspace.setCurrentPerson(PersonDto.from(current, primary.getId()));
        workspace.setActiveGroup(groups.activeGroup(userId));
        workspace.setRecentGroups(groups.recentGroups(userId, current.getId()));
        return workspace;
    }
}
