package cc.riskswap.lookmate.recommend.dao.mapper;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface CatalogMapper {
    record Row(
            long id,
            String kind,
            String key,
            String version,
            String category,
            int defaultOrder,
            String participants,
            String styles,
            String channels,
            String bangs,
            String texture,
            String occasions,
            String tiers,
            boolean featured) {}

    @Insert(
            """
        <script>
        INSERT INTO catalog_material (release_key,kind,catalog_key,catalog_version,category,default_order,
             participants,styles,channels,bangs,texture,occasions,scene_tiers,featured,created_at,updated_at)
        VALUES
        <foreach collection="rows" item="r" separator=",">
        (#{release},#{r.kind},#{r.key},#{r.version},#{r.category},#{r.defaultOrder},
          #{r.participants},#{r.styles},#{r.channels},#{r.bangs},#{r.texture},#{r.occasions},
          #{r.tiers},#{r.featured},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
        </foreach>
        </script>
        """)
    int insert(String release, List<Row> rows);

    @Select(
            """
        SELECT id,kind,catalog_key,catalog_version,category,default_order,participants,styles,
            channels,bangs,texture,occasions,scene_tiers,featured
        FROM catalog_material WHERE release_key=#{release} ORDER BY kind,default_order,catalog_key
        """)
    List<Row> find(String release);
}
