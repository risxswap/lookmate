package cc.riskswap.lookmate.dao.mapper;

import cc.riskswap.lookmate.dao.entity.StudioGroupRow;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface StudioActionMapper {
    @Select(
            "SELECT id FROM design_group WHERE user_id=#{user} AND id=#{id} AND hidden_at IS NULL FOR UPDATE")
    Long lock(Long user, Long id);

    @Update(
            """
        UPDATE design_group SET status='RUNNING',resume_request_id=#{key},resume_hash=#{hash},updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{user} AND id=#{id} AND status='AWAITING_RESUME' AND resume_request_id IS NULL
          AND plan_snapshot IS NOT NULL AND hidden_at IS NULL
        """)
    int resume(Long user, Long id, String key, byte[] hash);

    @Insert(
            """
        INSERT INTO design_group(user_id,client_request_id,request_hash,kind,origin,series_id,
           source_group_id,status,shot_count,variation,input_snapshot,plan_snapshot,
           config_snapshot,created_at,updated_at)
        SELECT user_id,#{target.clientRequestId},#{target.requestHash},kind,'RETRY',series_id,id,
           #{target.status},#{target.shotCount},IF(#{target.shotCount} > 1,variation,NULL),
           input_snapshot,IF(#{full},NULL,plan_snapshot),config_snapshot,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)
        FROM design_group WHERE user_id=#{target.userId} AND id=#{source} AND hidden_at IS NULL
        """)
    @Options(useGeneratedKeys = true, keyProperty = "target.id")
    int copyGroup(Long source, StudioGroupRow target, boolean full);

    @Insert(
            """
        INSERT INTO design_participant(user_id,group_id,person_id,role_key,position,person_snapshot,
          styling_snapshot,plan_snapshot,created_at,updated_at)
        SELECT user_id,#{target},person_id,role_key,position,person_snapshot,
          styling_snapshot,IF(#{full},NULL,plan_snapshot),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)
        FROM design_participant WHERE user_id=#{user} AND group_id=#{source}
        """)
    int copyPeople(Long user, Long source, Long target, boolean full);

    @Insert(
            """
        INSERT INTO design_shot(user_id,group_id,position,status,source_shot_id,shot_plan,created_at,updated_at)
        SELECT user_id,#{target},#{position},'READY',id,shot_plan,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)
        FROM design_shot WHERE user_id=#{user} AND group_id=#{source} AND id=#{shot}
          AND deleted_at IS NULL AND status='FAILED' AND shot_plan IS NOT NULL
        """)
    int copyShot(Long user, Long source, Long target, Long shot, int position);

    record InputFile(Long fileId, String scope, Long personId, String role, int position) {}

    @Select(
            """
        SELECT r.file_id, f.scope, f.person_id, r.role,r.position
        FROM file_reference r LEFT JOIN file_asset f ON f.id=r.file_id AND f.user_id=r.user_id
        WHERE r.user_id=#{user} AND r.owner_type='DESIGN_GROUP' AND r.owner_id=#{source}
        ORDER BY r.file_id
        """)
    List<InputFile> inputs(Long user, Long source);
}
