package cc.riskswap.lookmate.dao.mapper;

import cc.riskswap.lookmate.common.model.dto.FavoriteDto;
import cc.riskswap.lookmate.dao.entity.CollectionRow;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface RecordsMapper {

    String VISIBLE =
            """
            FROM design_favorite f
            LEFT JOIN design_shot t ON f.target_type='SHOT' AND t.user_id=f.user_id AND t.id=f.target_id
            JOIN design_group g ON g.user_id=f.user_id AND g.id=IF(f.target_type='GROUP',f.target_id,t.group_id)
            WHERE f.user_id=#{userId} AND g.hidden_at IS NULL
            AND EXISTS (SELECT 1 FROM design_shot s
                        WHERE s.user_id=g.user_id AND s.group_id=g.id
                        AND (f.target_type='GROUP' OR s.id=t.id)
                        AND s.deleted_at IS NULL AND s.status='SUCCEEDED' AND s.output_file_id IS NOT NULL)
            """;
    String FAVORITES =
            VISIBLE
                    + """
            <if test='collectionId != null'> AND EXISTS (SELECT 1 FROM favorite_folder_item i
                WHERE i.design_favorite_id=f.id AND i.user_id=#{userId} AND i.favorite_folder_id=#{collectionId})</if>
            """;

    @Select(
            """
            <script>
            SELECT CAST(f.id AS CHAR) id,f.target_type,CAST(f.target_id AS CHAR) target_id,
                   CAST(g.id AS CHAR) group_id,CAST(t.id AS CHAR) shot_id,
                   DATE_FORMAT(f.created_at,'%Y-%m-%dT%H:%i:%s.%fZ') created_at
            """
                    + FAVORITES
                    + " ORDER BY f.created_at DESC, f.id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<FavoriteDto> favorites(Long userId, Long collectionId, int size, long offset);

    @Select("<script>SELECT COUNT(*) " + FAVORITES + "</script>")
    long favoriteCount(Long userId, Long collectionId);

    @Select("SELECT f.id " + VISIBLE + " AND f.id=#{id}")
    Long favorite(Long userId, Long id);

    @Select(
            """
            <script>
            SELECT CAST(f.id AS CHAR) favorite_id, CAST(s.id AS CHAR) shot_id, s.position, CAST(s.output_file_id AS CHAR) output_file_id
            FROM design_favorite f
            JOIN design_shot s ON s.user_id=f.user_id AND
                 ((f.target_type='GROUP' AND f.target_id=s.group_id) OR (f.target_type='SHOT' AND f.target_id=s.id))
            WHERE f.user_id=#{userId} AND f.id IN
            <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>
            AND s.deleted_at IS NULL AND s.status='SUCCEEDED' AND s.output_file_id IS NOT NULL
            ORDER BY f.id,s.position
            </script>
            """)
    List<FavoriteDto.Shot> shots(Long userId, List<Long> ids);

    @Select(
            """
            <script>SELECT i.design_favorite_id AS favorite_id, c.id AS collection_id FROM favorite_folder_item i
            JOIN favorite_folder c ON c.id = i.favorite_folder_id AND c.user_id = i.user_id
            WHERE i.user_id = #{userId} AND i.design_favorite_id IN
            <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>
            ORDER BY c.id</script>
            """)
    List<cc.riskswap.lookmate.dao.entity.MembershipRow> memberships(Long userId, List<Long> ids);

    @Select(
            "SELECT id, name, version, created_at, updated_at FROM favorite_folder WHERE user_id = #{userId} ORDER BY created_at DESC, id DESC LIMIT #{size} OFFSET #{offset}")
    List<CollectionRow> collections(Long userId, int size, long offset);

    @Select("SELECT COUNT(*) FROM favorite_folder WHERE user_id = #{userId}")
    long collectionCount(Long userId);

    @Select("SELECT id FROM `user` WHERE id = #{userId} FOR UPDATE")
    Long lockUser(Long userId);

    @Select(
            "SELECT id, name, version, created_at, updated_at FROM favorite_folder WHERE user_id = #{userId} AND id = #{id}")
    CollectionRow collection(Long userId, Long id);

    @Select(
            "SELECT id FROM favorite_folder WHERE user_id = #{userId} AND name = #{name} AND id != #{excludedId}")
    Long duplicateName(Long userId, String name, Long excludedId);

    @Insert(
            "INSERT INTO favorite_folder (user_id,name,version,created_at,updated_at) VALUES (#{userId},#{row.name},0,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))")
    @Options(useGeneratedKeys = true, keyProperty = "row.id")
    int createCollection(Long userId, CollectionRow row);

    @Update(
            "UPDATE favorite_folder SET name = #{name}, version = version + 1, updated_at = UTC_TIMESTAMP(3) WHERE user_id = #{userId} AND id = #{id} AND version = #{version}")
    int renameCollection(Long userId, Long id, String name, Long version);

    @Delete(
            "DELETE FROM favorite_folder_item WHERE user_id = #{userId} AND favorite_folder_id = #{id}")
    int deleteCollectionItems(Long userId, Long id);

    @Delete("DELETE FROM favorite_folder WHERE user_id = #{userId} AND id = #{id}")
    int deleteCollection(Long userId, Long id);

    @Select(
            "SELECT id FROM design_favorite WHERE user_id=#{userId} AND target_type=#{type} AND target_id=#{id}")
    Long favoriteId(Long userId, String type, Long id);

    @Insert(
            "INSERT INTO design_favorite(user_id,target_type,target_id,created_at,updated_at) VALUES(#{userId},#{type},#{id},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))")
    void createFavorite(Long userId, String type, Long id);

    @Delete(
            "DELETE FROM favorite_folder_item WHERE user_id = #{userId} AND design_favorite_id = #{id}")
    int deleteFavoriteItems(Long userId, Long id);

    @Delete("DELETE FROM design_favorite WHERE user_id = #{userId} AND id = #{id}")
    int deleteFavorite(Long userId, Long id);

    @Select(
            "SELECT id FROM favorite_folder_item WHERE user_id = #{userId} AND favorite_folder_id = #{collectionId} AND design_favorite_id = #{favoriteId}")
    Long membership(Long userId, Long collectionId, Long favoriteId);

    @Insert(
            "INSERT INTO favorite_folder_item (user_id,favorite_folder_id,design_favorite_id,created_at,updated_at) VALUES (#{userId},#{collectionId},#{favoriteId},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))")
    int addItem(Long userId, Long collectionId, Long favoriteId);

    @Delete(
            "DELETE FROM favorite_folder_item WHERE user_id = #{userId} AND favorite_folder_id = #{collectionId} AND design_favorite_id = #{favoriteId}")
    int removeItem(Long userId, Long collectionId, Long favoriteId);
}
