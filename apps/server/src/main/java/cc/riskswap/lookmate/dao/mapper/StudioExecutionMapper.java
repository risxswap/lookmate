package cc.riskswap.lookmate.dao.mapper;

import cc.riskswap.lookmate.dao.entity.FileAssetRow;
import cc.riskswap.lookmate.dao.entity.StudioExecutionRow;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface StudioExecutionMapper {
    String COLUMNS =
            """
            SELECT g.id AS group_id,g.user_id,g.kind,g.status,g.shot_count,g.attempt_token,
                   g.lease_until<=UTC_TIMESTAMP(3) AS expired,
                   ((s.next_check_at IS NULL OR s.next_check_at<=UTC_TIMESTAMP(3))
                   AND COALESCE(s.outcome->>'$.code','') <> 'SAVE_REVIEW_REQUIRED') AS due,
                   s.id AS shot_id,s.status AS shot_status
            """;

    // One candidate per group. A delayed save does not block another ready shot.
    @Select(
            COLUMNS
                    + """
            FROM design_group g
            LEFT JOIN design_shot s ON g.status='RUNNING' AND s.id=(
                SELECT candidate.id FROM design_shot candidate
                WHERE candidate.group_id=g.id AND candidate.user_id=g.user_id
                AND candidate.status IN ('SAVING','READY') AND candidate.deleted_at IS NULL
                AND COALESCE(candidate.outcome->>'$.code','') <> 'SAVE_REVIEW_REQUIRED'
                AND (candidate.next_check_at IS NULL OR candidate.next_check_at<=UTC_TIMESTAMP(3))
                ORDER BY (candidate.status='SAVING') DESC, candidate.position LIMIT 1)
            WHERE g.status IN ('QUEUED','RUNNING') AND g.attempt_token IS NULL
            AND (g.next_check_at IS NULL OR g.next_check_at<=UTC_TIMESTAMP(3))
            AND g.hidden_at IS NULL AND (g.status='QUEUED' OR s.id IS NOT NULL)
            ORDER BY COALESCE(s.status='SAVING',0) DESC, (g.status='RUNNING') DESC, g.updated_at, g.id
            LIMIT 32
            """)
    List<StudioExecutionRow> pending();

    @Select(
            COLUMNS
                    + """
            FROM design_group g
            LEFT JOIN design_shot s ON s.group_id=g.id AND s.user_id=g.user_id AND s.attempt_token=g.attempt_token
            WHERE g.status IN ('PLANNING','RUNNING') AND g.lease_until<=UTC_TIMESTAMP(3)
            AND g.hidden_at IS NULL AND (g.status='PLANNING' OR s.id IS NOT NULL)
            ORDER BY g.lease_until LIMIT 32
            """)
    List<StudioExecutionRow> expired();

    @Select(
            COLUMNS
                    + """
            ,COALESCE(s.outcome->>'$.saveFailures',0) AS save_failures,g.input_snapshot,g.config_snapshot,s.shot_plan AS plan_snapshot,c.attempt_token AS image_token
            FROM design_group g
            LEFT JOIN design_shot s ON s.group_id=g.id AND s.user_id=g.user_id AND s.id=#{shotId}
            LEFT JOIN model_call c ON c.id=s.current_call_id AND c.shot_id=s.id AND c.group_id=g.id AND c.user_id=g.user_id
            WHERE g.id=#{groupId} AND g.user_id=#{userId} AND g.hidden_at IS NULL
            AND (#{shotId} IS NULL OR (s.id IS NOT NULL AND s.deleted_at IS NULL)) FOR UPDATE
            """)
    StudioExecutionRow lock(StudioExecutionRow row);

    @Select("SELECT count(*) FROM design_group WHERE status IN ('PLANNING','RUNNING')")
    int active();

    @Update(
            """
            UPDATE design_group SET status=#{status},attempt_token=#{token},
            lease_until=DATE_ADD(UTC_TIMESTAMP(3),INTERVAL #{seconds} SECOND), next_check_at=NULL,
            updated_at=UTC_TIMESTAMP(3) WHERE id=#{groupId} AND attempt_token IS NULL
            """)
    int claim(Long groupId, String status, String token, int seconds);

    @Update(
            """
            UPDATE design_shot SET status=#{status},attempt_token=#{token},next_check_at=NULL,lease_until=DATE_ADD(UTC_TIMESTAMP(3),INTERVAL #{seconds} SECOND),
            updated_at=UTC_TIMESTAMP(3) WHERE id=#{shotId} AND attempt_token IS NULL
            """)
    int claimShot(Long shotId, String status, String token, int seconds);

    @Update(
            """
            UPDATE design_group g LEFT JOIN design_shot s ON s.group_id=g.id AND s.attempt_token=g.attempt_token
            SET g.lease_until=DATE_ADD(UTC_TIMESTAMP(3),INTERVAL #{seconds} SECOND),
                s.lease_until=DATE_ADD(UTC_TIMESTAMP(3),INTERVAL #{seconds} SECOND)
            WHERE g.id=#{groupId} AND g.attempt_token=#{token} AND g.lease_until>UTC_TIMESTAMP(3)
            """)
    void renew(Long groupId, String token, int seconds);

    @Insert(
            """
            INSERT INTO model_call(user_id,group_id,shot_id,stage,attempt_token,state,status,provider,model,started_at,created_at,updated_at)
            VALUES(#{row.userId},#{row.groupId},#{shot},#{stage},#{row.attemptToken},'SENT','SENT',#{provider},#{model},
            UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """)
    void call(StudioExecutionRow row, Long shot, String stage, String provider, String model);

    @Update(
            """
            UPDATE design_group SET current_call_id=(SELECT id FROM model_call WHERE attempt_token=#{attemptToken}) WHERE id=#{groupId} AND attempt_token=#{attemptToken}
            """)
    int planSent(StudioExecutionRow row);

    @Update(
            """
            UPDATE design_shot SET current_call_id=(SELECT id FROM model_call WHERE attempt_token=#{attemptToken}) WHERE id=#{shotId} AND attempt_token=#{attemptToken}
            """)
    int imageSent(StudioExecutionRow row);

    @Select(
            "SELECT EXISTS(SELECT 1 FROM model_call WHERE attempt_token=#{token} AND status='SENT')")
    boolean sent(String token);

    @Update(
            """
            UPDATE model_call SET status=#{status},state=#{status},error_code=#{code},updated_at=UTC_TIMESTAMP(3),finished_at=UTC_TIMESTAMP(3)
            WHERE attempt_token=#{token} AND status='SENT'
            """)
    int finishCall(String token, String status, String code);

    @Update(
            """
            UPDATE design_group SET status=#{status}, plan_snapshot=COALESCE(#{plan},plan_snapshot),outcome=#{outcome},
            attempt_token=NULL,lease_until=NULL,next_check_at=NULL,
            updated_at=UTC_TIMESTAMP(3) WHERE id=#{row.groupId} AND attempt_token=#{row.attemptToken}
            """)
    int advance(StudioExecutionRow row, String status, String plan, String outcome);

    @Update(
            """
            UPDATE design_participant SET plan_snapshot=#{plan},updated_at=UTC_TIMESTAMP(3)
            WHERE group_id=#{groupId} AND user_id=#{userId} AND role_key=#{roleKey}
            """)
    int participantPlan(Long groupId, Long userId, String roleKey, String plan);

    @Update(
            """
            UPDATE design_shot SET status='READY',shot_plan=#{plan},outcome=NULL,updated_at=UTC_TIMESTAMP(3)
            WHERE group_id=#{row.groupId} AND user_id=#{row.userId} AND position=#{position}
            AND status='WAITING_PLAN' AND deleted_at IS NULL AND attempt_token IS NULL
            """)
    int prepareShot(StudioExecutionRow row, int position, String plan);

    @Update(
            """
            UPDATE design_shot SET status='SKIPPED',outcome=#{outcome},updated_at=UTC_TIMESTAMP(3)
            WHERE group_id=#{row.groupId} AND user_id=#{row.userId} AND status='WAITING_PLAN'
            """)
    int skipShots(StudioExecutionRow row, String outcome);

    @Select(
            """
            SELECT status FROM design_shot WHERE group_id=#{groupId} AND user_id=#{userId}
            ORDER BY position FOR UPDATE
            """)
    List<String> shotStates(StudioExecutionRow row);

    @Update(
            """
            UPDATE design_shot SET status=#{status},outcome=#{outcome},output_file_id=#{file},
            next_check_at=IF(#{delay}>0,DATE_ADD(UTC_TIMESTAMP(3),INTERVAL #{delay} SECOND),NULL),
            attempt_token=NULL,lease_until=NULL,updated_at=UTC_TIMESTAMP(3)
            WHERE id=#{row.shotId} AND group_id=#{row.groupId} AND user_id=#{row.userId}
            AND attempt_token=#{row.attemptToken}
            """)
    int advanceShot(StudioExecutionRow row, String status, String outcome, Long file, int delay);

    @Update(
            """
            UPDATE design_group g JOIN model_call c ON c.id=g.current_call_id AND c.group_id=g.id AND c.user_id=g.user_id
            SET g.status=#{status},g.plan_snapshot=#{plan},g.outcome=NULL,g.updated_at=UTC_TIMESTAMP(3),
                c.status='SUCCEEDED',c.state='SUCCEEDED',c.error_code=NULL,c.updated_at=UTC_TIMESTAMP(3),c.finished_at=UTC_TIMESTAMP(3)
            WHERE g.id=#{row.groupId} AND g.user_id=#{row.userId} AND g.hidden_at IS NULL
            AND g.status='UNKNOWN' AND g.attempt_token IS NULL AND g.plan_snapshot IS NULL
            AND c.stage='PLAN' AND c.status='UNKNOWN' AND c.attempt_token=#{row.attemptToken}
            """)
    int acceptLatePlan(StudioExecutionRow row, String status, String plan);

    @Select(
            """
            SELECT s.user_id,s.group_id,s.id AS shot_id,c.attempt_token AS image_token
            FROM design_shot s JOIN design_group g ON s.group_id=g.id AND g.user_id=s.user_id
            JOIN model_call c ON c.id=s.current_call_id AND c.shot_id=s.id AND c.group_id=g.id AND c.user_id=s.user_id
            WHERE s.status='UNKNOWN' AND g.status IN ('UNKNOWN','RUNNING') AND g.hidden_at IS NULL
            AND c.status='UNKNOWN' AND c.stage='IMAGE'
            AND (s.next_check_at IS NULL OR s.next_check_at<=UTC_TIMESTAMP(3))
            ORDER BY s.next_check_at,s.id LIMIT 32
            """)
    List<StudioExecutionRow> unknownImages();

    @Update(
            """
            UPDATE design_shot SET next_check_at=DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 60 SECOND)
            WHERE id=#{shotId} AND group_id=#{groupId} AND status='UNKNOWN'
            """)
    void postponeCheck(StudioExecutionRow row);

    @Update(
            """
            UPDATE design_group g JOIN design_shot s ON s.group_id=g.id AND s.user_id=g.user_id
            JOIN model_call c ON c.id=s.current_call_id AND c.shot_id=s.id AND c.group_id=g.id AND c.user_id=s.user_id
            SET g.status='RUNNING',g.outcome=NULL,g.updated_at=UTC_TIMESTAMP(3),
                s.status='SAVING',s.outcome=NULL,s.next_check_at=NULL,s.updated_at=UTC_TIMESTAMP(3),
                c.status='SUCCEEDED',c.state='SUCCEEDED',c.error_code=NULL,c.updated_at=UTC_TIMESTAMP(3),c.finished_at=UTC_TIMESTAMP(3)
            WHERE g.id=#{groupId} AND g.user_id=#{userId} AND g.hidden_at IS NULL
            AND g.status IN ('UNKNOWN','RUNNING') AND s.id=#{shotId} AND s.status='UNKNOWN'
            AND s.deleted_at IS NULL AND s.attempt_token IS NULL
            AND c.stage='IMAGE' AND c.status='UNKNOWN' AND c.attempt_token=#{imageToken}
            """)
    void acceptLateImage(StudioExecutionRow row);

    @Update(
            "UPDATE user SET active_group_id=NULL,updated_at=UTC_TIMESTAMP(3) WHERE id=#{userId} AND active_group_id=#{groupId}")
    int release(StudioExecutionRow row);

    @Insert(
            """
            INSERT INTO file_asset(user_id,bucket,storage_key,mime_type,size_bytes,width,height,scope,status,created_at,updated_at)
            VALUES(#{userId},#{bucket},#{storageKey},#{mimeType},#{sizeBytes},#{width},#{height},'OUTPUT','READY',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void output(FileAssetRow file);
}
