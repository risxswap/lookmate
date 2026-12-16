package cc.riskswap.lookmate.dao.mapper;

import cc.riskswap.lookmate.dao.entity.StudioGroupRow;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface StudioSeriesMapper {
    record Source(Long seriesId, Long outputFileId, String inputSnapshot, String shotPlan) {}

    record Cover(
            String coverShotId, String version, String groupId, String outputFileId, int position) {
        public Shot shot() {
            return new Shot(groupId, coverShotId, outputFileId, position);
        }
    }

    record Shot(String groupId, String shotId, String outputFileId, int position) {}

    String VISIBLE =
            """
        FROM design_group g JOIN design_shot s ON s.user_id=g.user_id AND s.group_id=g.id
        WHERE g.user_id=#{user} AND g.hidden_at IS NULL AND s.deleted_at IS NULL
        AND s.status='SUCCEEDED' AND s.output_file_id IS NOT NULL
        """;
    String SERIES = VISIBLE + " AND g.series_id=#{series}";

    @Select(
            "SELECT g.series_id,s.output_file_id,g.input_snapshot,s.shot_plan "
                    + VISIBLE
                    + " AND g.id=#{groupId} AND s.id=#{shotId}")
    Source source(Long user, Long groupId, Long shotId);

    @Insert(
            """
        INSERT INTO design_series(user_id,created_at,updated_at)
        VALUES(#{userId},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
        """)
    @Options(useGeneratedKeys = true, keyProperty = "seriesId")
    void create(StudioGroupRow group);

    @Select("SELECT COUNT(*) " + SERIES)
    long count(Long user, Long series);

    @Select(
            "SELECT CAST(g.id AS CHAR),CAST(s.id AS CHAR),CAST(s.output_file_id AS CHAR),s.position "
                    + SERIES
                    + " ORDER BY s.created_at DESC,s.id DESC LIMIT #{size} OFFSET #{offset}")
    List<Shot> shots(Long user, Long series, int size, long offset);

    @Select(
            "SELECT CAST(s.id AS CHAR),CAST(d.version AS CHAR),CAST(g.id AS CHAR),CAST(s.output_file_id AS CHAR),s.position "
                    + "FROM design_series d JOIN design_group g ON g.series_id=d.id AND g.user_id=d.user_id "
                    + "JOIN design_shot s ON s.user_id=g.user_id AND s.group_id=g.id WHERE d.id=#{series} AND d.user_id=#{user} "
                    + "AND g.hidden_at IS NULL AND s.deleted_at IS NULL AND s.status='SUCCEEDED' AND s.output_file_id IS NOT NULL "
                    + "ORDER BY (s.id=d.cover_shot_id) DESC,s.created_at,s.id LIMIT 1")
    Cover cover(Long user, Long series);

    @Select("SELECT EXISTS(SELECT 1 " + SERIES + " AND s.id=#{shot})")
    boolean contains(Long user, Long series, Long shot);

    @Update(
            """
        UPDATE design_series SET cover_shot_id=#{shot},version=version+1,updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{user} AND id=#{series} AND version=#{version}
        """)
    int change(Long user, Long series, Long shot, long version);
}
