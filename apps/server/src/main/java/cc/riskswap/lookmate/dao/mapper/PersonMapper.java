package cc.riskswap.lookmate.dao.mapper;

import cc.riskswap.lookmate.dao.entity.PersonRow;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface PersonMapper {
    @Insert(
            """
            INSERT INTO person(user_id,client_request_id,create_hash,name,relationship,created_at,updated_at)
            VALUES(#{userId},#{clientRequestId},#{createHash},#{name},#{relationship},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(PersonRow person);

    @Select("SELECT * FROM person WHERE user_id=#{userId} AND id=#{personId}")
    PersonRow find(Long userId, Long personId);

    @Select(
            """
            SELECT p.* FROM person p JOIN `user` u ON u.id=p.user_id AND u.default_person_id=p.id
            WHERE u.id=#{userId} AND p.status='ACTIVE'
            """)
    PersonRow findDefault(Long userId);

    @Select("SELECT * FROM person WHERE user_id=#{userId} AND id=#{personId} FOR UPDATE")
    PersonRow lock(Long userId, Long personId);

    @Select("SELECT * FROM person WHERE user_id=#{userId} AND client_request_id=#{key}")
    PersonRow byRequest(Long userId, String key);

    @Select("SELECT COUNT(*) FROM person WHERE user_id=#{userId} AND status=#{status}")
    long count(Long userId, String status);

    @Select(
            """
            SELECT * FROM person WHERE user_id=#{userId} AND status=#{status}
            ORDER BY created_at DESC,id DESC LIMIT #{size} OFFSET #{offset}
            """)
    List<PersonRow> list(Long userId, String status, int size, long offset);

    @Select(
            """
            SELECT EXISTS(SELECT 1 FROM design_participant p
              LEFT JOIN design_group g ON g.id=p.group_id AND g.user_id=p.user_id
              WHERE p.user_id=#{userId} AND p.person_id=#{personId}
              AND (p.group_id=#{groupId} OR g.status='WAITING'))
            """)
    boolean participates(Long userId, Long groupId, Long personId);

    @Update(
            """
            UPDATE person SET name=#{name},relationship=#{relationship},gender=#{gender},
              birth_date=#{birthDate},status=#{status},photo_consent_at=#{photoConsentAt},
              version=version+1,updated_at=UTC_TIMESTAMP(3)
            WHERE user_id=#{userId} AND id=#{id} AND version=#{version}
            """)
    int update(PersonRow person);

    @Update(
            """
            UPDATE person SET version=version+1,updated_at=UTC_TIMESTAMP(3)
            WHERE user_id=#{userId} AND id=#{personId} AND version=#{version} AND status='ACTIVE'
            """)
    int bumpVersion(Long userId, Long personId, Long version);
}
