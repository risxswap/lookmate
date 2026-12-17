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
               JSON_UNQUOTE(g.input_snapshot->'$.input.requirements') requirements,
               (SELECT s.position FROM design_shot s WHERE s.id=g.source_shot_id
                   AND s.user_id=g.user_id AND s.group_id=g.source_group_id AND s.deleted_at IS NULL) source_position,
               EXISTS(SELECT 1 FROM user u WHERE u.id=g.user_id AND u.active_group_id=g.id) active,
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
        AND (g.status!='CANCELLED' OR EXISTS(SELECT 1 FROM design_shot s
             WHERE s.user_id=g.user_id AND s.group_id=g.id AND s.status='SUCCEEDED'
               AND s.output_file_id IS NOT NULL AND s.deleted_at IS NULL))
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

    @Select("SELECT COUNT(*) " + VISIBLE)
    long taskCount(Long userId);

    @Select("SELECT COUNT(*) " + VISIBLE + " AND g.status='WAITING'")
    int waiting(Long userId);

    @Select("SELECT g.input_snapshot " + VISIBLE + " AND g.id=#{groupId}")
    String settings(Long userId, Long groupId);

    @Select(
            COLUMNS
                    + VISIBLE
                    + """
            ORDER BY active DESC,(g.status='WAITING') DESC,
              IF(g.status='WAITING',g.created_at,NULL),IF(g.status='WAITING',g.id,NULL),
              g.created_at DESC,g.id DESC LIMIT #{size} OFFSET #{offset}
            """)
    List<StudioRecordDto> tasks(Long userId, int size, long offset);

    // Ascend only from requested groups, then visit their visible trees once. A hidden,
    // foreign or detached parent never bridges two visible branches.
    String TREES =
            """
            WITH RECURSIVE ancestors AS (
                SELECT id,source_group_id FROM design_group
                WHERE user_id=#{userId} AND hidden_at IS NULL AND id IN
                <foreach collection='groups' item='id' open='(' separator=',' close=')'>#{id}</foreach>
                UNION DISTINCT
                SELECT p.id,p.source_group_id FROM ancestors a
                JOIN design_group p ON p.id=a.source_group_id
                WHERE p.user_id=#{userId} AND p.hidden_at IS NULL
            ), rounds AS (
                SELECT a.id,a.id AS root FROM ancestors a
                WHERE NOT EXISTS(SELECT 1 FROM design_group p WHERE p.id=a.source_group_id
                  AND p.user_id=#{userId} AND p.hidden_at IS NULL)
                UNION ALL
                SELECT child.id,r.root FROM rounds r JOIN design_group child ON child.source_group_id=r.id
                WHERE child.user_id=#{userId} AND child.hidden_at IS NULL
            )
            """;

    @Select("<script>" + TREES + " SELECT COUNT(*) FROM rounds</script>")
    long roundCount(Long userId, List<Long> groups);

    @Select(
            "<script>"
                    + TREES
                    + COLUMNS
                    + VISIBLE
                    + """
            AND g.id IN (SELECT id FROM rounds)
            ORDER BY g.created_at DESC,g.id DESC LIMIT #{size} OFFSET #{offset}
            </script>
            """)
    List<StudioRecordDto> rounds(Long userId, List<Long> groups, int size, long offset);

    record Numbered(Long id, int ordinal, Integer sourceOrdinal) {}

    @Select(
            "<script>"
                    + TREES
                    + """
            , numbered AS (
                SELECT g.id,g.source_group_id,
                    ROW_NUMBER() OVER(PARTITION BY r.root ORDER BY g.created_at,g.id) ordinal
                FROM rounds r JOIN design_group g ON g.id=r.id
            )
            SELECT n.id,n.ordinal,p.ordinal AS source_ordinal FROM numbered n
            LEFT JOIN numbered p ON p.id=n.source_group_id
            WHERE n.id IN
            <foreach collection='groups' item='id' open='(' separator=',' close=')'>#{id}</foreach>
            </script>
            """)
    List<Numbered> numbers(Long userId, List<Long> groups);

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
