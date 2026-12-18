package cc.riskswap.lookmate.recommend.dao.mapper;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface RankMapper {
    record Owner(long userId, long personId) {}

    record Profile(long userId, long personId, String channels, long revision, long batch) {
        public Owner owner() {
            return new Owner(userId, personId);
        }
    }

    record Use(String kind, String key) {}

    record Rank(long materialId, int position, boolean featured) {}

    String ACTIVE =
            """
        FROM person_preference f
        JOIN person p ON p.user_id=f.user_id AND p.id=f.person_id AND p.status='ACTIVE'
        JOIN `user` u ON u.id=f.user_id AND u.status='ACTIVE'
        """;

    @Select(
            """
        SELECT f.user_id,f.person_id,f.followed_channels,f.rank_revision,f.rank_batch
        """
                    + ACTIVE
                    + """
        WHERE f.rank_due_at<=UTC_TIMESTAMP(3)
        ORDER BY f.rank_due_at,f.id LIMIT #{limit}
        """)
    List<Profile> due(int limit);

    // Old releases are queued in small batches, never mixed with the current material ids.
    @Select(
            """
        SELECT f.user_id,f.person_id
        """
                    + ACTIVE
                    + """
        WHERE f.rank_release IS NOT NULL AND f.rank_release<>#{release} AND f.rank_due_at IS NULL
        ORDER BY f.id LIMIT #{limit}
        """)
    List<Owner> outdated(String release, int limit);

    @Select("SELECT id FROM `user` WHERE id=#{userId} FOR UPDATE")
    Long lockUser(Owner owner);

    @Select("SELECT status FROM person WHERE user_id=#{userId} AND id=#{personId} FOR UPDATE")
    String lockPerson(Owner owner);

    @Select(
            """
        SELECT user_id,person_id,followed_channels,rank_revision,rank_batch
        FROM person_preference WHERE user_id=#{userId} AND person_id=#{personId} FOR UPDATE
        """)
    Profile lockProfile(Owner owner);

    @Select(
            """
        SELECT m.kind,m.catalog_key FROM person_material_use h
        JOIN catalog_material m ON h.material_id=m.id
        WHERE h.user_id=#{owner.userId} AND h.person_id=#{owner.personId}
          AND h.created_at>=DATE_SUB(UTC_TIMESTAMP(3),INTERVAL #{days} DAY)
        GROUP BY m.kind,m.catalog_key ORDER BY MAX(h.created_at) DESC,MAX(h.id) DESC
        """)
    List<Use> history(Owner owner, int days);

    @Insert(
            """
        <script>
        INSERT INTO person_material_rank
        (user_id,person_id,batch_no,material_id,person_rank,featured,created_at,updated_at)
        VALUES
        <foreach collection="rows" item="r" separator=",">
          (#{owner.userId},#{owner.personId},#{batch},#{r.materialId},#{r.position},#{r.featured},
           UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
        </foreach>
        </script>
        """)
    int insert(Owner owner, long batch, List<Rank> rows);

    @Update(
            """
        UPDATE person_material_rank
        SET expires_at=DATE_ADD(UTC_TIMESTAMP(3),INTERVAL #{minutes} MINUTE),updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{owner.userId} AND person_id=#{owner.personId} AND batch_no=#{batch}
          AND expires_at IS NULL
        """)
    int retire(Owner owner, long batch, int minutes);

    @Update(
            """
        UPDATE person_preference SET rank_batch=rank_batch+1,rank_release=#{release},
            rank_due_at=NULL,updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{input.userId} AND person_id=#{input.personId}
          AND rank_revision=#{input.revision} AND rank_batch=#{input.batch}
        """)
    int publish(Profile input, String release);

    @Update(
            """
        UPDATE person_preference SET rank_due_at=DATE_ADD(UTC_TIMESTAMP(3), INTERVAL #{seconds} SECOND),
            updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{input.userId} AND person_id=#{input.personId}
          AND rank_revision=#{input.revision} AND rank_batch=#{input.batch}
        """)
    int retry(Profile input, int seconds);

    @Update(
            """
        UPDATE person_preference SET rank_revision=rank_revision+1,rank_due_at=UTC_TIMESTAMP(3),updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{owner.userId} AND person_id=#{owner.personId}
          AND rank_due_at IS NULL AND rank_release<>#{release}
        """)
    int queueRelease(Owner owner, String release);

    @Select(
            """
        SELECT DISTINCT user_id,person_id FROM person_material_use
        WHERE created_at<DATE_SUB(UTC_TIMESTAMP(3), INTERVAL #{days} DAY) LIMIT #{limit}
        """)
    List<Owner> expiredHistory(int days, int limit);

    @Delete(
            """
        DELETE FROM person_material_use WHERE user_id=#{owner.userId} AND person_id=#{owner.personId}
        AND created_at<DATE_SUB(UTC_TIMESTAMP(3), INTERVAL #{days} DAY)
        """)
    int deleteHistory(Owner owner, int days);

    @Update(
            """
        UPDATE person_preference SET rank_revision=rank_revision+1,rank_due_at=UTC_TIMESTAMP(3),updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{userId} AND person_id=#{personId}
        """)
    int queue(Owner owner);

    @Select(
            """
        SELECT DISTINCT user_id,person_id FROM person_material_rank
        WHERE expires_at<=UTC_TIMESTAMP(3) LIMIT #{limit}
        """)
    List<Owner> expiredRanks(int limit);

    @Delete(
            """
        DELETE FROM person_material_rank
        WHERE user_id=#{userId} AND person_id=#{personId} AND expires_at<=UTC_TIMESTAMP(3)
        """)
    int deleteRanks(Owner owner);
}
