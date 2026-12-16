package cc.riskswap.lookmate.dao.mapper;

import cc.riskswap.lookmate.common.model.dto.WorkspaceGroupDto;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface WorkspaceMapper {
    String GROUP_COLUMNS =
            """
            SELECT CAST(g.id AS CHAR) group_id, g.kind, g.status,
                   DATE_FORMAT(g.created_at,'%Y-%m-%dT%H:%i:%s.%fZ') created_at,
                   (SELECT CAST(s.output_file_id AS CHAR)
                    FROM design_shot s
                    WHERE s.group_id=g.id AND s.user_id=g.user_id
                      AND s.status='SUCCEEDED' AND s.deleted_at IS NULL
                    ORDER BY s.position LIMIT 1) cover_file_id
            FROM design_group g
            """;

    @Select(
            GROUP_COLUMNS
                    + """
            JOIN `user` u ON u.id=g.user_id AND u.active_group_id=g.id
            WHERE u.id=#{userId} AND g.hidden_at IS NULL
            """)
    WorkspaceGroupDto active(Long userId);

    @Select(
            """
        SELECT JSON_UNQUOTE(JSON_EXTRACT(person_snapshot,'$.name'))
        FROM design_participant WHERE user_id=#{userId} AND group_id=#{groupId} ORDER BY position
        """)
    List<String> participantNames(Long userId, Long groupId);

    default WorkspaceGroupDto activeGroup(Long userId) {
        var group = active(userId);
        if (group != null)
            group.setParticipantNames(participantNames(userId, Long.valueOf(group.getGroupId())));
        return group;
    }

    @Select(
            GROUP_COLUMNS
                    + """
            WHERE g.user_id=#{userId} AND g.hidden_at IS NULL
              AND EXISTS(SELECT 1 FROM design_participant p WHERE p.group_id=g.id
                         AND p.user_id=g.user_id AND p.person_id=#{personId})
              AND EXISTS(SELECT 1 FROM design_shot s WHERE s.group_id=g.id AND s.user_id=g.user_id
                         AND s.status='SUCCEEDED' AND s.deleted_at IS NULL)
            ORDER BY g.created_at DESC,g.id DESC LIMIT 6
            """)
    List<WorkspaceGroupDto> recentGroups(Long userId, Long personId);
}
