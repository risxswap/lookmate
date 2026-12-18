package cc.riskswap.lookmate.dao.mapper;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface RecommendedCatalogMapper {
    record Filter(
            Long user,
            Long person,
            long batch,
            String release,
            String kind,
            Integer participants,
            String scenePath,
            String channel,
            String category,
            String occasion,
            String style,
            String bangs,
            String texture,
            boolean featured) {}

    record Item(String catalogKey, String catalogVersion, Integer tier) {}

    @Select(
            "SELECT EXISTS(SELECT 1 FROM catalog_material WHERE release_key=#{release} AND kind=#{kind})")
    boolean published(String release, String kind);

    @Select(
            """
            SELECT EXISTS(
                SELECT 1 FROM person_material_rank r JOIN catalog_material m ON r.material_id=m.id
                WHERE r.user_id=#{user} AND r.person_id=#{person} AND r.batch_no=#{batch}
                AND (r.expires_at IS NULL OR r.expires_at > UTC_TIMESTAMP(3))
                AND m.release_key=#{release})
            """)
    boolean validBatch(Long user, Long person, long batch, String release);

    String TIER =
            """
            COALESCE(CAST(JSON_EXTRACT(m.scene_tiers,#{f.scenePath}) AS UNSIGNED),
                     CAST(JSON_EXTRACT(m.scene_tiers,'$._default') AS UNSIGNED))
            """;
    String FILTER =
            """
            FROM catalog_material m
            <if test="f.batch gt 0">
              LEFT JOIN person_material_rank r ON r.user_id=#{f.user} AND r.person_id=#{f.person}
              AND r.batch_no=#{f.batch} AND r.material_id=m.id
            </if>
            WHERE m.release_key=#{f.release} AND m.kind=#{f.kind}
            <if test="f.participants != null">
              AND JSON_CONTAINS(m.participants,JSON_ARRAY(#{f.participants}))
            </if>
            <if test="f.channel != null">AND JSON_CONTAINS(m.channels,JSON_ARRAY(#{f.channel}))</if>
            <if test="f.category != null">AND m.category=#{f.category}</if>
            <if test="f.occasion != null">AND JSON_CONTAINS(m.occasions,JSON_ARRAY(#{f.occasion}))</if>
            <if test="f.style != null">AND JSON_CONTAINS(m.styles,JSON_ARRAY(#{f.style}))</if>
            <if test="f.bangs != null">AND m.bangs=#{f.bangs}</if>
            <if test="f.texture != null">AND m.texture=#{f.texture}</if>
            <if test="f.featured">
                AND (<choose>
                      <when test="f.batch gt 0">COALESCE(r.featured,m.featured)=1</when>
                      <otherwise>m.featured=1</otherwise>
                  </choose>
                  <if test="f.scenePath != null"> OR
            """
                    + TIER
                    + "=0</if>)</if> ";

    @Select("<script>SELECT COUNT(*) " + FILTER + "</script>")
    long count(@Param("f") Filter filter);

    @Select(
            """
            <script>SELECT m.catalog_key,m.catalog_version,
            <choose><when test="f.scenePath != null">
            """
                    + TIER
                    + "</when><otherwise>NULL</otherwise></choose> AS tier "
                    + FILTER
                    + """
            ORDER BY tier,
              <if test="f.batch gt 0">COALESCE(r.person_rank,2147483647),</if>
              m.default_order,m.catalog_key
            LIMIT #{size} OFFSET #{offset}</script>
            """)
    List<Item> page(Filter f, int size, long offset);
}
