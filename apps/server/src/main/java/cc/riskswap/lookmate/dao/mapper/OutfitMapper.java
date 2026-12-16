package cc.riskswap.lookmate.dao.mapper;

import cc.riskswap.lookmate.dao.entity.*;
import java.util.*;
import org.apache.ibatis.annotations.*;

@Mapper
public interface OutfitMapper {
    @Select("SELECT * FROM outfit WHERE user_id=#{user} AND person_id=#{person} AND id=#{id}")
    OutfitRow get(Long user, Long person, Long id);

    String FILTER =
            """
            FROM outfit o WHERE o.user_id=#{user} AND o.person_id=#{person}
            <if test='groupId != null'>
                AND EXISTS (SELECT 1 FROM outfit_group_member m
                    WHERE m.user_id=o.user_id AND m.person_id=o.person_id
                      AND m.outfit_id=o.id AND m.group_id=#{groupId})
            </if>
            <if test='scene != null'>
                AND EXISTS (SELECT 1 FROM outfit_scene s
                    WHERE s.user_id=o.user_id AND s.person_id=o.person_id
                      AND s.outfit_id=o.id AND s.name=#{scene})
            </if>
            """;

    @Select(
            "<script>SELECT o.* "
                    + FILTER
                    + " ORDER BY o.pinned DESC,o.created_at DESC,o.id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<OutfitRow> list(
            Long user, Long person, Long groupId, String scene, int limit, long offset);

    @Select("<script>SELECT COUNT(*) " + FILTER + "</script>")
    long count(Long user, Long person, Long groupId, String scene);

    @Insert(
            "INSERT INTO outfit(user_id,person_id,name,note,pinned,source_design_id,source_shot_id,source_output_file_id,created_at,updated_at) VALUES(#{userId},#{personId},#{name},#{note},#{pinned},#{sourceDesignId},#{sourceShotId},#{sourceOutputFileId},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(OutfitRow row);

    @Update(
            "UPDATE outfit SET name=#{name},note=#{note},pinned=#{pinned},version=version+1,revision=#{revision},updated_at=UTC_TIMESTAMP(3) WHERE user_id=#{userId} AND person_id=#{personId} AND id=#{id} AND version=#{version}")
    int update(OutfitRow row);

    @Delete("DELETE FROM outfit WHERE user_id=#{user} AND person_id=#{person} AND id=#{id}")
    int delete(Long user, Long person, Long id);

    @Select(
            """
            <script>
            SELECT i.*, (d.id IS NULL) missing FROM outfit_item i
            LEFT JOIN dress d ON d.id=i.dress_id AND d.user_id=i.user_id AND d.person_id=COALESCE(CAST(i.snapshot->>'$.ownerPersonId' AS SIGNED),i.person_id)
            WHERE i.user_id=#{user} AND i.person_id=#{person} AND i.outfit_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            ORDER BY i.outfit_id,i.position,i.id
            </script>
            """)
    List<OutfitItemRow> items(Long user, Long person, List<Long> ids);

    @Insert(
            "INSERT INTO outfit_item(user_id,person_id,outfit_id,dress_id,position,snapshot,created_at,updated_at) VALUES(#{userId},#{personId},#{outfitId},#{dressId},#{position},#{snapshot},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))")
    int insertItem(OutfitItemRow item);

    @Delete(
            "DELETE FROM outfit_item WHERE user_id=#{user} AND person_id=#{person} AND outfit_id=#{id}")
    int deleteItems(Long user, Long person, Long id);

    @Select(
            "SELECT asset_id FROM outfit_item_asset WHERE user_id=#{user} AND outfit_id=#{id} ORDER BY asset_id")
    List<Long> assets(Long user, Long id);

    @Insert(
            "INSERT INTO outfit_item_asset(user_id,outfit_id,asset_id,created_at,updated_at) VALUES(#{user},#{id},#{asset},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))")
    int asset(Long user, Long id, Long asset);

    @Delete("DELETE FROM outfit_item_asset WHERE user_id=#{user} AND outfit_id=#{id}")
    int deleteAssets(Long user, Long id);

    @Select("SELECT * FROM outfit_group WHERE user_id=#{user} AND person_id=#{person} AND id=#{id}")
    OutfitGroupRow group(Long user, Long person, Long id);

    @Select(
            "SELECT * FROM outfit_group WHERE user_id=#{user} AND person_id=#{person} ORDER BY created_at DESC,id DESC LIMIT #{limit} OFFSET #{offset}")
    List<OutfitGroupRow> groups(Long user, Long person, int limit, long offset);

    @Select("SELECT COUNT(*) FROM outfit_group WHERE user_id=#{user} AND person_id=#{person}")
    long groupCount(Long user, Long person);

    @Select(
            """
            <script>
            SELECT m.outfit_id,g.* FROM outfit_group g JOIN outfit_group_member m
            ON m.group_id=g.id AND m.user_id=g.user_id AND m.person_id=g.person_id
            WHERE m.user_id=#{user} AND m.person_id=#{person} AND m.outfit_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            ORDER BY m.outfit_id,g.created_at DESC,g.id DESC
            </script>
            """)
    List<OutfitGroupRow> memberships(Long user, Long person, List<Long> ids);

    @Insert(
            "INSERT INTO outfit_group(user_id,person_id,name,created_at,updated_at) VALUES(#{userId},#{personId},#{name},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertGroup(OutfitGroupRow row);

    @Update(
            "UPDATE outfit_group SET name=#{name},version=version+1,updated_at=UTC_TIMESTAMP(3) WHERE user_id=#{userId} AND person_id=#{personId} AND id=#{id} AND version=#{version}")
    int updateGroup(OutfitGroupRow row);

    @Insert(
            "INSERT INTO outfit_group_member(user_id,person_id,outfit_id,group_id,created_at,updated_at) VALUES(#{user},#{person},#{id},#{group},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))")
    int member(Long user, Long person, Long id, Long group);

    @Delete(
            "DELETE FROM outfit_group_member WHERE user_id=#{user} AND person_id=#{person} AND outfit_id=#{id}")
    int deleteMembers(Long user, Long person, Long id);

    @Select(
            "SELECT o.* FROM outfit o JOIN outfit_group_member m ON m.outfit_id=o.id AND m.user_id=o.user_id AND m.person_id=o.person_id WHERE m.user_id=#{user} AND m.person_id=#{person} AND m.group_id=#{id} ORDER BY o.id")
    List<OutfitRow> groupOutfits(Long user, Long person, Long id);

    @Delete(
            "DELETE FROM outfit_group_member WHERE user_id=#{user} AND person_id=#{person} AND group_id=#{id}")
    int unlinkGroup(Long user, Long person, Long id);

    @Delete("DELETE FROM outfit_group WHERE user_id=#{user} AND person_id=#{person} AND id=#{id}")
    int deleteGroup(Long user, Long person, Long id);

    record Source(Long outputFileId, String roleKey, String stylingSnapshot, String shotPlan) {}

    @Select(
            """
            SELECT s.output_file_id,p.role_key,p.styling_snapshot,s.shot_plan
            FROM design_group g
            JOIN design_participant p ON p.user_id=g.user_id AND p.group_id=g.id
            JOIN design_shot s ON s.user_id=g.user_id AND s.group_id=g.id
            WHERE g.user_id=#{user} AND g.id=#{groupId} AND p.person_id=#{person}
              AND g.hidden_at IS NULL AND s.id=#{shot} AND s.deleted_at IS NULL
              AND s.status='SUCCEEDED' AND s.output_file_id IS NOT NULL AND s.shot_plan IS NOT NULL
            """)
    Source source(Long user, Long person, Long groupId, Long shot);

    @Select(
            """
            <script>
            SELECT outfit_id,name FROM outfit_scene WHERE user_id=#{user} AND person_id=#{person} AND outfit_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            ORDER BY outfit_id,id
            </script>
            """)
    List<OutfitSceneRow> scenes(Long user, Long person, List<Long> ids);

    @Delete(
            "DELETE FROM outfit_scene WHERE user_id=#{user} AND person_id=#{person} AND outfit_id=#{id}")
    int deleteScenes(Long user, Long person, Long id);

    @Insert(
            "INSERT INTO outfit_scene(user_id,person_id,outfit_id,name,created_at,updated_at) VALUES(#{user},#{person},#{id},#{name},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))")
    int scene(Long user, Long person, Long id, String name);

    @Insert(
            "INSERT INTO outfit_scene_option(user_id,person_id,name,created_at,updated_at) VALUES(#{user},#{person},#{name},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)) ON DUPLICATE KEY UPDATE name=VALUES(name)")
    int rememberScene(Long user, Long person, String name);

    @Select(
            "SELECT name FROM outfit_scene_option WHERE user_id=#{user} AND person_id=#{person} ORDER BY created_at DESC,id DESC LIMIT #{limit} OFFSET #{offset}")
    List<String> sceneOptions(Long user, Long person, int limit, long offset);

    @Select(
            "SELECT COUNT(*) FROM outfit_scene_option WHERE user_id=#{user} AND person_id=#{person}")
    long sceneOptionCount(Long user, Long person);
}
