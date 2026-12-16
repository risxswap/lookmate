package cc.riskswap.lookmate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.dto.WorkspaceGroupDto;
import cc.riskswap.lookmate.service.WorkspaceService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@EnabledIfEnvironmentVariable(named = "LOOKMATE_INTEGRATION", matches = "true")
@SpringBootTest
@Transactional
class WorkspaceIntegrationTest {
    private static final long OWNER = -701L;
    private static final long OTHER = -702L;
    private static final long BASE = 9007199254741000L;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private WorkspaceService workspace;
    @Autowired
    private org.mybatis.spring.SqlSessionTemplate sqlSession;

    @org.junit.jupiter.api.BeforeEach
    void createOwner() {
        jdbc.update(
                "INSERT INTO `user`(id,created_at,updated_at) VALUES (?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                OWNER);
        DefaultPersonFixture.create(jdbc, OWNER);
    }

    @Test
    void explicitArchivedOrForeignPersonNeverFallsBackToDefault() {
        for (var id : List.of(addPerson(OWNER, "ARCHIVED"), addPerson(OTHER, "ACTIVE"))) {
            assertThatThrownBy(() -> workspace.workspace(OWNER, id))
                    .isInstanceOfSatisfying(
                            ApiException.class,
                            error -> {
                                assertThat(error.getStatus()).isEqualTo(404);
                                assertThat(error.getCode()).isEqualTo("PERSON_NOT_FOUND");
                            });
        }
    }

    @Test
    void activeGroupIsAccountWideButRecentWorksRequireCurrentParticipantAndVisibleShot() {
        var person = addPerson(OWNER, "ACTIVE");
        jdbc.update(
                """
                INSERT INTO design_group (id,user_id,client_request_id,request_hash,kind,origin,status,
                shot_count,input_snapshot,config_snapshot,created_at,updated_at)
                VALUES (?,?,UUID(),UNHEX(SHA2('abc',256)),'STUDIO','FREE','GENERATING',
                2,'{}','{}',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """,
                BASE,
                OWNER);
        jdbc.update("UPDATE `user` SET active_group_id=? WHERE id=?", BASE, OWNER);
        jdbc.update(
                """
                INSERT INTO design_participant(user_id,group_id,person_id,role_key,position,
                person_snapshot,styling_snapshot,created_at,updated_at)
                VALUES (?,?,?,'a',1,'{"name":"家人"}','{}',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """,
                OWNER,
                BASE,
                person);
        jdbc.update(
                """
                INSERT INTO design_shot(user_id,group_id,position,status,output_file_id,created_at,updated_at)
                VALUES (?,?,1,'SUCCEEDED',?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """,
                OWNER,
                BASE,
                BASE + 10);
        var home = workspace.workspace(OWNER, null);
        assertThat(home.getActiveGroup().getGroupId()).isEqualTo(Long.toString(BASE));
        assertThat(home.getRecentGroups()).isEmpty();
        assertThat(home.getActiveGroup().getParticipantNames()).containsExactly("家人");
        var selected = workspace.workspace(OWNER, person);
        assertThat(selected.getActiveGroup().getGroupId()).isEqualTo(Long.toString(BASE));
        assertThat(selected.getDefaultPersonId()).isEqualTo(home.getCurrentPerson().getId());
        assertThat(selected.getCurrentPerson().getId()).isEqualTo(person);
        assertThat(selected.getCurrentPerson().getIsDefault()).isFalse();
        assertThat(selected.getRecentGroups())
                .singleElement()
                .satisfies(
                        group -> {
                            assertThat(group.getGroupId()).isEqualTo(Long.toString(BASE));
                            assertThat(group.getCoverFileId()).isEqualTo(Long.toString(BASE + 10));
                        });
        jdbc.update("UPDATE design_shot SET deleted_at=UTC_TIMESTAMP(3) WHERE group_id=?", BASE);
        sqlSession.clearCache();
        assertThat(workspace.workspace(OWNER, person).getRecentGroups()).isEmpty();
    }

    private String addPerson(long userId, String status) {
        jdbc.update(
                """
                INSERT INTO person(user_id,client_request_id,create_hash,name,status,created_at,updated_at)
                VALUES (?,UUID(),UNHEX(SHA2('other',256)),'家人',?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """,
                userId,
                status);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", String.class);
    }

    @Test
    void emptyAccountHasNoTask() {
        var result = workspace.workspace(OWNER, null);
        assertThat(result.getActiveGroup()).isNull();
        assertThat(result.getRecentGroups()).isEmpty();
    }

    @Test
    void filtersStatesOwnershipAndHiddenRowsWithStableLimits() {
        var person = workspace.workspace(OWNER, null).getDefaultPersonId();
        for (int i = 0; i < 11; i++) {
            long group = BASE + i;
            long user = i == 9 ? OTHER : OWNER;
            jdbc.update(
                    """
                INSERT INTO design_group(id,user_id,client_request_id,request_hash,kind,origin,status,
                shot_count,input_snapshot,config_snapshot,created_at,updated_at,hidden_at)
                VALUES(?,?,UUID(),UNHEX(SHA2('test',256)),'STUDIO','FREE','SUCCEEDED',
                1,'{}','{}','2025-01-01',NOW(3),IF(?,NOW(3),NULL))
                """,
                    group,
                    user,
                    i == 8);
            jdbc.update(
                    """
                INSERT INTO design_participant(user_id,group_id,person_id,role_key,position,
                person_snapshot,styling_snapshot,created_at,updated_at)
                VALUES(?,?,?,'p1',1,'{}','{}',NOW(3),NOW(3))
                """,
                    user,
                    group,
                    person);
            jdbc.update(
                    """
                INSERT INTO design_shot(user_id,group_id,position,status,output_file_id,created_at,updated_at)
                VALUES(?,?,1,?,?,NOW(3),NOW(3))
                """,
                    user,
                    group,
                    i == 10 ? "FAILED" : "SUCCEEDED",
                    i == 10 ? null : group);
        }
        jdbc.update("UPDATE user SET active_group_id=? WHERE id=?", BASE + 8, OWNER);
        sqlSession.clearCache();
        var result = workspace.workspace(OWNER, null);
        assertThat(result.getActiveGroup()).isNull();
        assertThat(result.getRecentGroups())
                .extracting(WorkspaceGroupDto::getGroupId)
                .containsExactly(
                        "" + (BASE + 7),
                        "" + (BASE + 6),
                        "" + (BASE + 5),
                        "" + (BASE + 4),
                        "" + (BASE + 3),
                        "" + (BASE + 2));
        jdbc.update("UPDATE design_group SET created_at='2027-01-01' WHERE id=?", BASE);
        sqlSession.clearCache();
        assertThat(workspace.workspace(OWNER, null).getRecentGroups().getFirst().getGroupId())
                .isEqualTo("" + BASE);
    }
}
