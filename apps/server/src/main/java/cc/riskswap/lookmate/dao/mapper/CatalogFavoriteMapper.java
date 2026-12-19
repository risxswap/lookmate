package cc.riskswap.lookmate.dao.mapper;

import cc.riskswap.lookmate.dao.entity.CatalogFavoriteRow;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface CatalogFavoriteMapper {
    record Filter(
            Long userId,
            String kind,
            String category,
            List<Integer> participants,
            String style,
            List<String> active,
            List<String> matching) {}

    // Active keys use the current manifest. Only retired items match against saved metadata.
    String FILTER =
            """
        FROM catalog_favorite WHERE user_id=#{filter.userId} AND kind=#{filter.kind}
        <if test='filter.category != null or !filter.participants.isEmpty() or filter.style != null'>
        AND (
          <if test='!filter.matching.isEmpty()'>
            catalog_key IN
            <foreach collection='filter.matching' item='key' open='(' separator=',' close=')'>#{key}</foreach>
            OR
          </if>
          (1=1
          <if test='!filter.active.isEmpty()'>
            AND catalog_key NOT IN
            <foreach collection='filter.active' item='key' open='(' separator=',' close=')'>#{key}</foreach>
          </if>
          <if test='filter.category != null'>
            AND FIND_IN_SET(JSON_UNQUOTE(JSON_EXTRACT(display_snapshot,'$.category')), #{filter.category}) > 0
          </if>
          <if test='!filter.participants.isEmpty()'>
            AND JSON_OVERLAPS(JSON_EXTRACT(display_snapshot,'$.participants'),JSON_ARRAY(
              <foreach collection="filter.participants" item="v" separator=",">#{v}</foreach>))
          </if>
          <if test='filter.style != null'>
            AND <foreach collection='filter.style.split(",")' item="v" open="(" separator=" OR " close=")">
              FIND_IN_SET(#{v}, JSON_UNQUOTE(JSON_EXTRACT(display_snapshot,'$.presets.styles'))) > 0
            </foreach>
          </if>
          )
        )
        </if>
        """;

    @Select("<script>SELECT COUNT(*) " + FILTER + "</script>")
    long count(@Param("filter") Filter filter);

    @Select(
            "<script>SELECT catalog_key, display_snapshot, created_at "
                    + FILTER
                    + " ORDER BY created_at DESC, id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<CatalogFavoriteRow> page(Filter filter, int size, long offset);

    @Select(
            """
        <script>SELECT catalog_key, created_at FROM catalog_favorite
        WHERE user_id=#{userId} AND kind=#{kind} AND catalog_key IN
        <foreach collection='keys' item='key' open='(' separator=',' close=')'>#{key}</foreach>
        </script>
        """)
    List<CatalogFavoriteRow> findPage(Long userId, String kind, List<String> keys);

    @Select(
            """
        SELECT catalog_key, display_snapshot, created_at FROM catalog_favorite
        WHERE user_id=#{userId} AND kind=#{kind} AND catalog_key=#{key}
        """)
    CatalogFavoriteRow find(Long userId, String kind, String key);

    @Insert(
            """
        INSERT INTO catalog_favorite(user_id,kind,catalog_key,display_snapshot,created_at,updated_at)
        VALUES(#{userId},#{kind},#{key},#{snapshot},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
        """)
    int insert(Long userId, String kind, String key, String snapshot);

    @Delete(
            "DELETE FROM catalog_favorite WHERE user_id=#{userId} AND kind=#{kind} AND catalog_key=#{key}")
    int delete(Long userId, String kind, String key);
}
