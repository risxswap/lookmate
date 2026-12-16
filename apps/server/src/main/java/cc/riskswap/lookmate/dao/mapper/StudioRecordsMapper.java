package cc.riskswap.lookmate.dao.mapper;

import cc.riskswap.lookmate.common.model.dto.StudioRecordDto;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface StudioRecordsMapper {
    String COLUMNS =
            """
        SELECT CAST(g.id AS CHAR) group_id,g.kind,g.status,g.shot_count total,g.variation,
               CAST(g.series_id AS CHAR) series_id, CAST(g.source_group_id AS CHAR) source_group_id,
               CAST(g.source_shot_id AS CHAR) source_shot_id,g.plan_snapshot IS NOT NULL planned,
               EXISTS(SELECT 1 FROM design_favorite f WHERE f.user_id=g.user_id
                    AND f.target_type='GROUP' AND f.target_id=g.id) favorited,
               EXISTS(SELECT 1 FROM design_participant p LEFT JOIN person a
                    ON a.user_id=p.user_id AND a.id=p.person_id AND a.status='ACTIVE'
                    WHERE p.group_id=g.id AND p.user_id=g.user_id AND a.id IS NULL) unavailable_participants,
               IF(g.status='FAILED' AND g.plan_snapshot IS NULL,
                    EXISTS(SELECT 1 FROM design_group child WHERE child.user_id=g.user_id
                        AND child.source_group_id=g.id AND child.origin='RETRY'),FALSE) retried,
               DATE_FORMAT(g.created_at,'%Y-%m-%dT%H:%i:%s.%fZ') created_at,
               JSON_UNQUOTE(JSON_EXTRACT(g.plan_snapshot,'$.summary')) summary,
               JSON_UNQUOTE(JSON_EXTRACT(g.outcome,'$.code')) code
        """;
    String VISIBLE = " FROM design_group g WHERE g.user_id=#{userId} AND g.hidden_at IS NULL ";
    String FILTER =
            VISIBLE
                    + """
        <if test='kind != null'> AND g.kind=#{kind} </if>
        <if test='personId != null'>
            AND EXISTS(SELECT 1 FROM design_participant p
                WHERE p.group_id=g.id AND p.user_id=g.user_id AND p.person_id=#{personId})
        </if>
        """;

    @Select(COLUMNS + VISIBLE + " AND g.id=#{groupId}")
    StudioRecordDto detail(Long userId, Long groupId);

    @Select("<script>SELECT COUNT(*) " + FILTER + "</script>")
    long count(Long userId, Long personId, String kind);

    @Select(
            "<script>"
                    + COLUMNS
                    + FILTER
                    + " ORDER BY g.created_at DESC,g.id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<StudioRecordDto> page(Long userId, Long personId, String kind, int size, long offset);

    String GROUPS =
            """
        WHERE user_id=#{userId} AND group_id IN
          <foreach collection='groups' item='id' open='(' separator=',' close=')'>#{id}</foreach>
        """;

    @Select(
            """
        <script>SELECT CAST(group_id AS CHAR) group_id,CAST(person_id AS CHAR) person_id,role_key,
               JSON_UNQUOTE(JSON_EXTRACT(person_snapshot,'$.name')) name
        <if test='detail'>
        ,IF(JSON_UNQUOTE(JSON_EXTRACT(plan_snapshot,'$.roleKey'))=role_key,
            JSON_OBJECT('items',JSON_EXTRACT(styling_snapshot,'$.items'),
                        'dressIds',JSON_EXTRACT(plan_snapshot,'$.dressIds'),
                        'virtualClothing',JSON_EXTRACT(plan_snapshot,'$.virtualClothing')),NULL) styling
        </if>
        FROM design_participant
        """
                    + GROUPS
                    + " ORDER BY group_id,position</script>")
    List<StudioRecordDto.Participant> participants(Long userId, List<Long> groups, boolean detail);

    @Select(
            """
        <script>SELECT CAST(group_id AS CHAR) group_id, CAST(id AS CHAR) shot_id,position,status,
               CAST(source_shot_id AS CHAR) source_shot_id,shot_plan IS NOT NULL planned,
               JSON_UNQUOTE(JSON_EXTRACT(outcome,'$.code')) code,
               EXISTS(SELECT 1 FROM design_favorite f WHERE f.user_id=s.user_id
                    AND f.target_type='SHOT' AND f.target_id=s.id) favorited,
               IF(s.status='FAILED',EXISTS(SELECT 1 FROM design_shot child
                    WHERE child.user_id=s.user_id AND child.source_shot_id=s.id),FALSE) retried,
               IF(status='SUCCEEDED',CAST(output_file_id AS CHAR),NULL) output_file_id
        FROM design_shot s
        """
                    + GROUPS
                    + " AND deleted_at IS NULL ORDER BY group_id,position</script>")
    List<StudioRecordDto.Shot> shots(Long userId, List<Long> groups);
}
