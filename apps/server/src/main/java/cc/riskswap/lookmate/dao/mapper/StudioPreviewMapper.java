package cc.riskswap.lookmate.dao.mapper;

import cc.riskswap.lookmate.dao.entity.*;
import java.util.*;
import org.apache.ibatis.annotations.*;

@Mapper
public interface StudioPreviewMapper {
    String DRESS =
            """
            SELECT f.*, UTC_TIMESTAMP(3) db_now, d.id dress_id, d.version dress_version,
                   d.name dress_name, d.color, d.image_revision, c.code category_code
            FROM dress d
            JOIN person p ON p.user_id=d.user_id AND p.id=d.person_id AND p.status='ACTIVE'
            JOIN dress_category c ON c.id=d.category_id
            JOIN dress_image i ON i.user_id=d.user_id AND i.person_id=d.person_id AND i.dress_id=d.id AND i.sort_order=0
            JOIN file_asset f ON f.user_id=i.user_id AND f.person_id=i.person_id AND f.id=i.asset_id AND f.scope='DRESS'
            WHERE d.user_id=#{user}
            """;

    @Select(
            "<script>"
                    + DRESS
                    + """
            AND d.id IN
            <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>
            </script>
            """)
    List<StudioDressRow> requested(Long user, List<Long> ids);

    @Select(
            DRESS
                    + " AND d.person_id=#{person} ORDER BY d.created_at DESC,d.id DESC LIMIT #{limit}")
    List<StudioDressRow> candidates(Long user, Long person, int limit);

    @Select(
            """
            <script>
            SELECT *,UTC_TIMESTAMP(3) db_now FROM file_asset
            WHERE user_id=#{user} AND id IN
            <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>
            </script>
            """)
    List<FileAssetRow> files(Long user, Collection<Long> ids);
}
