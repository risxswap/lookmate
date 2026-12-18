package cc.riskswap.lookmate.dao.mapper;

import cc.riskswap.lookmate.common.model.param.RecommendationParameters.Material;
import java.util.*;
import org.apache.ibatis.annotations.*;

@Mapper
public interface RecommendationMapper {
    record Profile(
            String followedChannels, Long channelVersion, Long rankBatch, String rankRelease) {}

    record Reference(Long id, String kind, String catalogKey, String catalogVersion) {}

    @Select(
            """
            SELECT followed_channels,channel_version,rank_batch,rank_release
            FROM person_preference WHERE user_id=#{user} AND person_id=#{person}
            """)
    Profile preference(Long user, Long person);

    @Insert(
            """
            INSERT INTO person_preference(user_id,person_id,profile_saved,created_at,updated_at)
            VALUES(#{user},#{person},0,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """)
    void create(Long user, Long person);

    @Update(
            """
            UPDATE person_preference
            SET followed_channels=#{channels}, channel_version=channel_version+1,
                rank_revision=rank_revision+1, rank_due_at=UTC_TIMESTAMP(3), updated_at=UTC_TIMESTAMP(3)
            WHERE user_id=#{user} AND person_id=#{person}
            """)
    void follow(Long user, Long person, String channels);

    @Select(
            """
            SELECT m.kind,m.catalog_key,m.catalog_version
            FROM person_material_use u JOIN catalog_material m ON m.id=u.material_id
            WHERE u.user_id=#{user} AND u.person_id=#{person} AND u.event_id=#{event}
            """)
    Set<Material> prior(Long user, Long person, String event);

    @Select(
            """
            <script>SELECT id,kind,catalog_key,catalog_version FROM catalog_material
            WHERE release_key=#{release} AND (kind,catalog_key,catalog_version) IN
            <foreach collection="items" item="ref" open="(" separator="," close=")">
              (#{ref.kind},#{ref.key},#{ref.version})
            </foreach>
            </script>
            """)
    List<Reference> materials(String release, Set<Material> items);

    @Insert(
            """
            <script>INSERT INTO person_material_use(user_id,person_id,event_id,material_id,created_at,updated_at)
            VALUES <foreach collection="materials" item="m" separator=",">
              (#{user},#{person},#{event},#{m.id},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            </foreach>
            </script>
            """)
    void recordUse(Long user, Long person, String event, List<Reference> materials);

    @Update(
            """
            UPDATE person_preference SET rank_revision=rank_revision+1,
              rank_due_at=LEAST(COALESCE(rank_due_at,'9999-12-31 23:59:59'),
                    TIMESTAMPADD(SECOND,#{delaySeconds},UTC_TIMESTAMP(3))),
              updated_at=UTC_TIMESTAMP(3)
            WHERE user_id=#{user} AND person_id=#{person}
            """)
    void schedule(Long user, Long person, int delaySeconds);

    @Update(
            """
            UPDATE person_preference SET rank_revision=rank_revision+1,
                rank_due_at=UTC_TIMESTAMP(3),updated_at=UTC_TIMESTAMP(3)
            WHERE user_id=#{user} AND person_id=#{person} AND rank_revision>0
            """)
    void scheduleRestored(Long user, Long person);

    @Delete("DELETE FROM person_material_use WHERE user_id=#{user} AND person_id=#{person}")
    void clearUses(Long user, Long person);

    @Delete("DELETE FROM person_material_rank WHERE user_id=#{user} AND person_id=#{person}")
    void clearRanks(Long user, Long person);

    @Update(
            """
            UPDATE person_preference SET rank_release=NULL, rank_revision=rank_revision+1,
                rank_due_at=UTC_TIMESTAMP(3), updated_at=UTC_TIMESTAMP(3)
            WHERE user_id=#{user} AND person_id=#{person}
            """)
    void invalidate(Long user, Long person);
}
