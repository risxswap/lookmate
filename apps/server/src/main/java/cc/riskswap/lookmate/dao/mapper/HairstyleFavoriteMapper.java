package cc.riskswap.lookmate.dao.mapper;

import cc.riskswap.lookmate.dao.entity.HairstyleFavoriteRow;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface HairstyleFavoriteMapper {
    String FILTER =
            """
        FROM catalog_favorite WHERE kind = 'HAIR' AND user_id = #{userId} AND (
        <choose><when test='matchingIds.size() > 0'>catalog_key IN
          <foreach collection='matchingIds' item='style' open='(' separator=',' close=')'>#{style}</foreach>
        </when><otherwise>1 = 0</otherwise></choose>
        OR (
        <choose><when test='activeIds.size() > 0'>catalog_key NOT IN
          <foreach collection='activeIds' item='style' open='(' separator=',' close=')'>#{style}</foreach>
        </when><otherwise>1 = 1</otherwise></choose>
        <if test='length != null'>AND FIND_IN_SET(JSON_UNQUOTE(JSON_EXTRACT(display_snapshot, '$.length')), #{length}) > 0</if>
        <if test='bangs != null'>AND FIND_IN_SET(JSON_UNQUOTE(JSON_EXTRACT(display_snapshot, '$.bangs')), #{bangs}) > 0</if>
        <if test='texture != null'>AND FIND_IN_SET(JSON_UNQUOTE(JSON_EXTRACT(display_snapshot, '$.texture')), #{texture}) > 0</if>
        ))
        """;

    @Select(
            "<script>SELECT id, catalog_key AS hairstyle_id, display_snapshot, created_at "
                    + FILTER
                    + " ORDER BY created_at DESC, id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<HairstyleFavoriteRow> page(
            Long userId,
            List<String> activeIds,
            List<String> matchingIds,
            String length,
            String bangs,
            String texture,
            int size,
            long offset);

    @Select("<script>SELECT COUNT(*) " + FILTER + "</script>")
    long count(
            Long userId,
            List<String> activeIds,
            List<String> matchingIds,
            String length,
            String bangs,
            String texture);

    @Select(
            """
            SELECT id, catalog_key AS hairstyle_id, display_snapshot, created_at
            FROM catalog_favorite
            WHERE user_id = #{userId} AND kind = 'HAIR' AND catalog_key = #{styleId}
            """)
    HairstyleFavoriteRow find(Long userId, String styleId);

    @Select(
            """
            <script>
            SELECT id, catalog_key AS hairstyle_id, created_at
            FROM catalog_favorite
            WHERE user_id = #{userId} AND kind = 'HAIR' AND catalog_key IN
            <foreach collection='ids' item='style' open='(' separator=',' close=')'>#{style}</foreach>
            </script>
            """)
    List<HairstyleFavoriteRow> findPage(Long userId, List<String> ids);

    @Select("SELECT id FROM `user` WHERE id=#{userId} FOR UPDATE")
    Long lockUser(Long userId);

    @Insert(
            """
            INSERT INTO catalog_favorite(user_id,kind,catalog_key,display_snapshot,created_at,updated_at)
            VALUES(#{userId},'HAIR',#{styleId},#{snapshot},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """)
    int insert(Long userId, String styleId, String snapshot);

    @Delete(
            """
            DELETE FROM catalog_favorite
            WHERE user_id = #{userId} AND kind = 'HAIR' AND catalog_key = #{styleId}
            """)
    int delete(Long userId, String styleId);
}
