package cc.riskswap.lookmate.dao.mapper;

import java.util.List;
import java.util.Set;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface StagingMapper {
    record Shot(Long id, Long groupId, String status, String attemptToken) {}

    @Select(
            """
        <script>
        SELECT id, group_id, status, attempt_token FROM design_shot
        WHERE id IN <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>
        </script>
        """)
    List<Shot> shots(@Param("ids") Set<Long> ids);
}
