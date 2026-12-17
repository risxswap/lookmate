package cc.riskswap.lookmate.dao.mapper;

import cc.riskswap.lookmate.dao.entity.StudioGroupRow;
import org.apache.ibatis.annotations.*;

@Mapper
public interface StudioSubmissionMapper {
    @Select(
            """
        SELECT id, IF(client_request_id=#{key}, request_hash, resume_hash) AS request_hash,
               status,hidden_at FROM design_group
        WHERE user_id=#{userId} AND (client_request_id=#{key} OR resume_request_id=#{key})
        """)
    StudioGroupRow byKey(Long userId, String key);

    @Select(
            "SELECT COUNT(*) FROM design_group WHERE status IN ('WAITING','QUEUED','PLANNING','RUNNING','CANCELLING')")
    long pending();

    @Select(
            """
        SELECT COUNT(*) FROM design_group g JOIN design_shot s ON s.group_id=g.id
        WHERE g.status IN ('WAITING','QUEUED','PLANNING','RUNNING','CANCELLING')
        AND s.status IN ('WAITING_PLAN','READY','GENERATING','SAVING')
        """)
    long pendingShots();

    @Insert(
            """
        INSERT INTO design_group(user_id,client_request_id,request_hash,kind,origin,status,
            shot_count,variation,source_shot_id,source_group_id,series_id,input_snapshot,config_snapshot,created_at,updated_at)
        VALUES(#{userId},#{clientRequestId},#{requestHash},#{kind},#{origin},#{status},
            #{shotCount},#{variation},#{sourceShotId},#{sourceGroupId},#{seriesId},#{inputSnapshot},#{configSnapshot},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
        """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insert(StudioGroupRow group);

    @Insert(
            """
        INSERT INTO design_participant(user_id,group_id,person_id,role_key,position,
            person_snapshot,styling_snapshot,created_at,updated_at)
        VALUES(#{userId},#{groupId},#{personId},#{roleKey},#{position},#{person},#{styling},
            UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
        """)
    void participant(
            Long userId,
            Long groupId,
            Long personId,
            String roleKey,
            int position,
            String person,
            String styling);

    @Insert(
            """
        INSERT INTO design_shot(user_id,group_id,position,status,created_at,updated_at)
        VALUES(#{userId},#{groupId},#{position},'WAITING_PLAN',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
        """)
    void shot(Long userId, Long groupId, int position);

    @Update(
            """
        UPDATE `user` SET active_group_id=#{groupId},updated_at=UTC_TIMESTAMP(3)
        WHERE id=#{userId} AND active_group_id IS NULL
        """)
    int activate(Long userId, Long groupId);
}
