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
            List<Integer> participants,
            String scenePath,
            List<String> channel,
            List<String> category,
            List<String> occasion,
            List<String> style,
            List<String> bangs,
            List<String> texture,
            boolean featured,
            boolean favoritesOnly) {}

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
            <if test="f.favoritesOnly">
              AND EXISTS(SELECT 1 FROM catalog_favorite c
                         WHERE c.user_id=#{f.user} AND c.kind=m.kind AND c.catalog_key=m.catalog_key)
            </if>
            <if test="!f.participants.isEmpty()">
              AND JSON_OVERLAPS(m.participants,JSON_ARRAY(
                <foreach collection="f.participants" item="v" separator=",">#{v}</foreach>))
            </if>
            <if test="!f.channel.isEmpty() or !f.category.isEmpty()">
              AND (
                <if test="!f.channel.isEmpty()">
                  JSON_OVERLAPS(m.channels,JSON_ARRAY(
                    <foreach collection="f.channel" item="v" separator=",">#{v}</foreach>))
                </if>
                <if test="!f.channel.isEmpty() and !f.category.isEmpty()">
                  <choose><when test="f.kind == 'SCENE'">OR</when><otherwise>AND</otherwise></choose>
                </if>
                <if test="!f.category.isEmpty()">
                  m.category IN
                  <foreach collection="f.category" item="v" open="(" separator="," close=")">#{v}</foreach>
                </if>
              )
            </if>
            <if test="!f.occasion.isEmpty()">
              AND JSON_OVERLAPS(m.occasions,JSON_ARRAY(
                <foreach collection="f.occasion" item="v" separator=",">#{v}</foreach>))
            </if>
            <if test="!f.style.isEmpty()">
              AND JSON_OVERLAPS(m.styles,JSON_ARRAY(
                <foreach collection="f.style" item="v" separator=",">#{v}</foreach>))
            </if>
            <if test="!f.bangs.isEmpty()">
              AND m.bangs IN <foreach collection="f.bangs" item="v" open="(" separator="," close=")">#{v}</foreach>
            </if>
            <if test="!f.texture.isEmpty()">
              AND m.texture IN <foreach collection="f.texture" item="v" open="(" separator="," close=")">#{v}</foreach>
            </if>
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
