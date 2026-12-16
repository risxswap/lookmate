package cc.riskswap.lookmate.dao.mapper;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface DesignLifecycleMapper {
    record Group(
            Long id, Long userId, String status, Long seriesId, boolean hidden, boolean expired) {}

    String GROUP =
            """
        SELECT id,user_id,status,series_id,hidden_at IS NOT NULL AS hidden,
            COALESCE(purge_after<=UTC_TIMESTAMP(3),FALSE) AS expired FROM design_group
        """;

    @Select(GROUP + " WHERE user_id=#{user} AND id=#{group} FOR UPDATE")
    Group lock(Long user, Long group);

    @Select(
            GROUP
                    + """
        WHERE hidden_at IS NOT NULL AND purge_after<=UTC_TIMESTAMP(3) AND status='UNKNOWN'
        ORDER BY purge_after,id LIMIT 32
        """)
    List<Group> purgeCandidates();

    @Select(
            """
        SELECT EXISTS(SELECT 1 FROM design_shot WHERE user_id=#{user}
           AND group_id=#{group} AND id=#{shot} AND deleted_at IS NULL)
        """)
    boolean hasShot(Long user, Long group, Long shot);

    @Select(
            """
        SELECT EXISTS(SELECT 1 FROM design_shot WHERE user_id=#{user} AND group_id=#{group}
           AND (#{shot} IS NULL OR id=#{shot}) AND deleted_at IS NULL
           AND status='SUCCEEDED' AND output_file_id IS NOT NULL)
        """)
    boolean hasOutput(Long user, Long group, Long shot);

    @Update(
            """
        UPDATE design_group SET hidden_at=UTC_TIMESTAMP(3), purge_after=DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 7 DAY),
            updated_at=UTC_TIMESTAMP(3)
        WHERE id=#{group} AND user_id=#{user} AND status='UNKNOWN' AND hidden_at IS NULL
        """)
    void hide(Long user, Long group);

    @Select(
            """
        SELECT COUNT(*) FROM design_shot WHERE user_id=#{user} AND group_id=#{group}
            AND deleted_at IS NULL
        """)
    int remaining(Long user, Long group);

    @Update(
            """
        UPDATE design_shot SET deleted_at=UTC_TIMESTAMP(3),output_file_id=NULL,updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{user} AND group_id=#{group} AND id=#{shot} AND deleted_at IS NULL AND status='SUCCEEDED'
        """)
    int removeShot(Long user, Long group, Long shot);

    // A whole-group purge includes already hidden shots. Removing one shot leaves the group
    // favorite intact while another image is visible.
    String SHOTS =
            """
        SELECT id FROM design_shot WHERE user_id=#{user} AND group_id=#{group}
            AND (#{shot} IS NULL OR id=#{shot})
        """;
    String FAVORITES =
            """
        FROM design_favorite f WHERE f.user_id=#{user}
            AND ((#{removeGroup} AND f.target_type='GROUP' AND f.target_id=#{group})
              OR (f.target_type='SHOT' AND f.target_id IN (
        """
                    + SHOTS
                    + ")))";

    @Delete(
            "DELETE FROM favorite_folder_item WHERE user_id=#{user} AND design_favorite_id IN (SELECT f.id "
                    + FAVORITES
                    + ")")
    void folderItems(Long user, Long group, Long shot, boolean removeGroup);

    @Delete("DELETE f " + FAVORITES)
    void favorites(Long user, Long group, Long shot, boolean removeGroup);

    String REFERENCES =
            """
        FROM file_reference WHERE user_id=#{user}
            AND ((#{shot} IS NULL AND owner_type='DESIGN_GROUP' AND owner_id=#{group})
              OR (owner_type='DESIGN_SHOT' AND owner_id IN (
        """
                    + SHOTS
                    + ")))";

    @Select("SELECT DISTINCT file_id " + REFERENCES + " ORDER BY file_id")
    List<Long> assets(Long user, Long group, Long shot);

    @Delete("DELETE " + REFERENCES)
    void references(Long user, Long group, Long shot);

    // Navigation is optional. Derived works keep their own snapshots and image references.
    @Update(
            """
        UPDATE design_group SET source_group_id=NULL,source_shot_id=NULL,updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{user} AND source_group_id=#{group} AND (#{shot} IS NULL OR source_shot_id=#{shot})
        """)
    void detachGroups(Long user, Long group, Long shot);

    @Update(
            """
        UPDATE design_shot derived JOIN design_shot source ON source.id=derived.source_shot_id
        SET derived.source_shot_id=NULL,derived.updated_at=UTC_TIMESTAMP(3)
        WHERE derived.user_id=#{user} AND source.user_id=#{user} AND source.group_id=#{group}
            AND (#{shot} IS NULL OR source.id=#{shot})
        """)
    void detachShots(Long user, Long group, Long shot);

    @Update(
            """
        UPDATE outfit SET source_design_id=NULL,source_shot_id=NULL,updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{user} AND source_design_id=#{group} AND (#{shot} IS NULL OR source_shot_id=#{shot})
        """)
    void detachOutfits(Long user, Long group, Long shot);

    @Delete("DELETE FROM model_call WHERE user_id=#{user} AND group_id=#{group}")
    void calls(Long user, Long group);

    @Delete("DELETE FROM design_participant WHERE user_id=#{user} AND group_id=#{group}")
    void participants(Long user, Long group);

    @Delete("DELETE FROM design_shot WHERE user_id=#{user} AND group_id=#{group}")
    void shots(Long user, Long group);

    @Delete("DELETE FROM design_group WHERE user_id=#{user} AND id=#{group}")
    void removeGroup(Long user, Long group);

    @Select(
            """
        SELECT s.id FROM design_group g JOIN design_shot s ON s.group_id=g.id AND s.user_id=g.user_id
        WHERE g.user_id=#{user} AND g.series_id=#{series} AND g.hidden_at IS NULL AND s.deleted_at IS NULL
            AND s.status='SUCCEEDED' AND s.output_file_id IS NOT NULL
        AND (s.group_id!=#{group} OR (#{shot} IS NOT NULL AND s.id!=#{shot}))
        ORDER BY s.created_at,s.id LIMIT 1
        """)
    Long firstVisible(Long user, Long series, Long group, Long shot);

    @Update(
            """
        UPDATE design_series SET cover_shot_id=IF(cover_shot_id IN (
        """
                    + SHOTS
                    + """
        ),#{replacement},cover_shot_id),version=version+1,updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{user} AND id=#{series}
        """)
    void adjustSeries(Long user, Long series, Long group, Long shot, Long replacement);

    @Delete(
            """
        DELETE FROM design_series WHERE user_id=#{user} AND id=#{series}
            AND NOT EXISTS(SELECT 1 FROM design_group WHERE user_id=#{user} AND series_id=#{series})
        """)
    void removeEmptySeries(Long user, Long series);
}
