package cc.riskswap.lookmate.dao.mapper;

import cc.riskswap.lookmate.dao.entity.PersonPhotoRow;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface PersonPhotoMapper {
    @Select(
            """
            SELECT id,user_id,person_id,file_id,angle,position
            FROM person_photo WHERE user_id=#{userId} AND person_id=#{personId}
            ORDER BY angle,position
            """)
    List<PersonPhotoRow> list(Long userId, Long personId);

    @Insert(
            """
            INSERT INTO person_photo(user_id,person_id,file_id,angle,position,created_at,updated_at)
            VALUES(#{userId},#{personId},#{fileId},#{angle},#{position},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insert(PersonPhotoRow row);

    @Delete(
            """
            DELETE FROM person_photo WHERE user_id=#{userId} AND person_id=#{personId} AND id=#{id}
            """)
    int delete(PersonPhotoRow row);
}
