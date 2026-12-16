package cc.riskswap.lookmate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.filter.AuthGuardFilter;
import cc.riskswap.lookmate.common.model.dto.AccountDto;
import cc.riskswap.lookmate.common.model.dto.StudioRecordDto;
import cc.riskswap.lookmate.dao.mapper.DesignLifecycleMapper;
import cc.riskswap.lookmate.service.DesignLifecycleService;
import cc.riskswap.lookmate.service.RecordsService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@EnabledIfEnvironmentVariable(named = "LOOKMATE_INTEGRATION", matches = "true")
@SpringBootTest
class DesignLifecycleIntegrationTest {
    private static final Long USER = -822L;
    private static final Long OTHER = -823L;
    private static final long G = 9007199254800000L;
    private static final String ID = "" + G;

    @Autowired DesignLifecycleService lifecycle;
    @Autowired RecordsService favorites;
    @Autowired JdbcTemplate jdbc;
    @Autowired WebApplicationContext context;
    @MockitoSpyBean DesignLifecycleMapper mapper;

    @BeforeEach
    void init() {
        clean();
        for (Long id : List.of(USER, OTHER))
            jdbc.update(
                    "INSERT INTO `user`(id,username,password_hash,created_at,updated_at) VALUES(?,?,'test',NOW(),NOW())",
                    id,
                    "cleanup_" + (-id));
        jdbc.update(
                "INSERT INTO design_series(id,user_id,cover_shot_id,created_at,updated_at) VALUES(?,?,?,NOW(),NOW())",
                G,
                USER,
                G);
    }

    @AfterEach
    void clean() {
        reset(mapper);
        for (String table :
                List.of(
                        "design_group",
                        "design_series",
                        "design_shot",
                        "design_favorite",
                        "favorite_folder_item",
                        "favorite_folder",
                        "file_reference",
                        "file_asset",
                        "outfit",
                        "model_call"))
            jdbc.update("DELETE FROM " + table + " WHERE user_id=?", USER);
        jdbc.update("DELETE FROM `user` WHERE id IN (?,?)", USER, OTHER);
    }

    private void group(long id, String status, String... shots) {
        jdbc.update(
                """
            INSERT INTO design_group(id,user_id,kind,origin,client_request_id,request_hash,shot_count,status,
             input_snapshot,config_snapshot,series_id,created_at,updated_at)
            VALUES(?,?,'STUDIO','FREE',UUID(),UNHEX(SHA2(UUID(),256)),?,?,JSON_OBJECT(),JSON_OBJECT(),?,NOW(),NOW())
            """,
                id,
                USER,
                shots.length,
                status,
                G);
        for (int n = 0; n < shots.length; n++) {
            boolean success = "SUCCEEDED".equals(shots[n]);
            long shot = id + n;
            jdbc.update(
                    """
                INSERT INTO design_shot(id,user_id,group_id,position,status,output_file_id,created_at,updated_at)
                VALUES(?,?,?,?,?,?,NOW(),NOW())
                """,
                    shot,
                    USER,
                    id,
                    n + 1,
                    shots[n],
                    success ? shot : null);
            if (success) {
                jdbc.update(
                        """
                    INSERT INTO file_asset(id,user_id,scope,bucket,storage_key,status,created_at,updated_at)
                    VALUES(?,?,'OUTPUT','test',UUID(),'READY',NOW(),NOW())
                    """,
                        shot,
                        USER);
                ref(shot, "DESIGN_SHOT", shot);
            }
        }
    }

    private void ref(long asset, String type, long owner) {
        jdbc.update(
                """
            INSERT INTO file_reference(user_id,file_id,owner_type,owner_id,role,position,created_at,updated_at)
            VALUES(?,?,?,?,'OUTPUT',1,NOW(),NOW())
            """,
                USER,
                asset,
                type,
                owner);
    }

    private long count(String table) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE user_id=?", Long.class, USER);
    }

    private void denied(Runnable action, String code) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(
                        ApiException.class, e -> assertThat(e.getCode()).isEqualTo(code));
    }

    @Test
    void removesShotMembershipOnlyAndKeepsFailedShotForRetry() {
        group(G, "PARTIAL", "SUCCEEDED", "SUCCEEDED", "FAILED");
        favorites.setFavorite(USER, ID, null, true);
        favorites.setFavorite(USER, ID, ID, true);
        var folder = favorites.createCollection(USER, "我的收藏");
        var rows = favorites.favorites(USER, null, null, null).getItems();
        for (var f : rows) favorites.membership(USER, folder.getId(), f.getId(), true);
        assertThat(rows.getLast().getShots()).hasSize(2);
        denied(() -> lifecycle.removeShot(USER, ID, "" + (G + 2)), "ACTION_NOT_ALLOWED");
        var dto = (StudioRecordDto) lifecycle.removeShot(USER, ID, ID);
        assertThat(dto.getShots()).hasSize(2);
        assertThat(count("favorite_folder_item")).isOne();
        var page = favorites.favorites(USER, null, null, folder.getId());
        assertThat(page.getItems()).hasSize(1);
        assertThat(page.getItems().getFirst().getOutputFileId()).isEqualTo("" + (G + 1));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT cover_shot_id FROM design_series WHERE id=?",
                                Long.class,
                                G))
                .isEqualTo(G + 1);
        denied(() -> lifecycle.removeShot(USER, ID, ID), "SHOT_NOT_FOUND");
        lifecycle.removeShot(USER, ID, "" + (G + 1));
        assertThat(count("design_favorite")).isZero();
        assertThat(count("favorite_folder_item")).isZero();
        assertThat(count("design_group")).isOne();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT cover_shot_id FROM design_series WHERE id=?",
                                Long.class,
                                G))
                .isNull();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM file_asset WHERE user_id=? AND cleanup_after IS NOT NULL",
                                Integer.class,
                                USER))
                .isEqualTo(2);
    }

    @Test
    void deletionRollsBackAndRetainsIndependentReferences() {
        group(G, "SUCCEEDED", "SUCCEEDED");
        group(G + 1, "SUCCEEDED", "SUCCEEDED");
        ref(G, "DESIGN_GROUP", G + 1);
        jdbc.update(
                "UPDATE design_group SET source_group_id=?,source_shot_id=? WHERE id=?",
                G,
                G,
                G + 1);
        jdbc.update(
                "INSERT INTO outfit(user_id,person_id,source_design_id,source_shot_id,source_output_file_id,name,created_at,updated_at) VALUES(?,1,?,?,?,'look',NOW(),NOW())",
                USER,
                G,
                G,
                G);
        favorites.setFavorite(USER, ID, ID, true);
        doThrow(new IllegalStateException("fail after clearing references"))
                .when(mapper)
                .removeGroup(USER, G);
        assertThatThrownBy(() -> lifecycle.remove(USER, ID))
                .isInstanceOf(IllegalStateException.class);
        assertThat(count("design_favorite")).isOne();
        assertThat(count("file_reference")).isEqualTo(3);
        reset(mapper);
        assertThat(lifecycle.removeShot(USER, ID, ID)).isEqualTo(Map.of("groupDeleted", true));
        assertThat(count("file_reference")).isEqualTo(2);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT source_shot_id FROM design_group WHERE id=?",
                                Long.class,
                                G + 1))
                .isNull();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT source_design_id FROM outfit WHERE user_id=?",
                                Long.class,
                                USER))
                .isNull();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT source_output_file_id FROM outfit WHERE user_id=?",
                                Long.class,
                                USER))
                .isEqualTo(G);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT cover_shot_id FROM design_series WHERE id=?",
                                Long.class,
                                G))
                .isEqualTo(G + 1);
        lifecycle.remove(USER, "" + (G + 1));
        assertThat(count("design_series")).isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT cleanup_after FROM file_asset WHERE id=?",
                                java.sql.Timestamp.class,
                                G))
                .isNull();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT cleanup_after FROM file_asset WHERE id=?",
                                java.sql.Timestamp.class,
                                G + 1))
                .isNotNull();
    }

    @Test
    void hidesOnlyUnknownWithoutSuccessAndRechecksBeforeSevenDayPurge() {
        group(G, "UNKNOWN", "SUCCEEDED", "SUCCEEDED", "SUCCEEDED", "UNKNOWN");
        favorites.setFavorite(USER, ID, null, true);
        favorites.setFavorite(USER, ID, ID, true);
        denied(() -> lifecycle.hide(USER, ID), "ACTION_NOT_ALLOWED");
        denied(() -> lifecycle.remove(USER, ID), "ACTION_NOT_ALLOWED");
        denied(() -> lifecycle.removeShot(USER, ID, ID), "ACTION_NOT_ALLOWED");
        group(G + 10, "UNKNOWN", "UNKNOWN");
        String other = "" + (G + 10);
        lifecycle.hide(USER, other);
        var deadline =
                jdbc.queryForObject(
                        "SELECT purge_after FROM design_group WHERE id=?",
                        java.sql.Timestamp.class,
                        G + 10);
        lifecycle.hide(USER, other);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT purge_after FROM design_group WHERE id=?",
                                java.sql.Timestamp.class,
                                G + 10))
                .isEqualTo(deadline);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT TIMESTAMPDIFF(DAY,hidden_at,purge_after) FROM design_group WHERE id=?",
                                Integer.class,
                                G + 10))
                .isEqualTo(7);
        lifecycle.cleanup();
        assertThat(count("design_group")).isEqualTo(2);
        jdbc.update(
                "UPDATE design_group SET purge_after=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE user_id=?",
                USER);
        lifecycle.cleanup();
        assertThat(count("design_group")).isOne();
        assertThat(count("design_shot")).isEqualTo(4);
        assertThat(count("design_favorite")).isEqualTo(2);
    }

    @Test
    void protectsForeignAndRunningActions() throws Exception {
        group(G, "RUNNING", "SUCCEEDED", "READY");
        denied(() -> lifecycle.remove(OTHER, ID), "DESIGN_NOT_FOUND");
        denied(() -> lifecycle.remove(USER, ID), "ACTION_NOT_ALLOWED");
        denied(() -> lifecycle.removeShot(USER, ID, ID), "ACTION_NOT_ALLOWED");
        var mvc = MockMvcBuilders.webAppContextSetup(context).build();
        var account = new AccountDto(USER.toString(), "test", null);
        mvc.perform(delete("/api/designs/" + ID).requestAttr(AuthGuardFilter.ACCOUNT, account))
                .andExpect(status().isConflict());
        mvc.perform(
                        post("/api/designs/" + ID + "/hide")
                                .requestAttr(AuthGuardFilter.ACCOUNT, account))
                .andExpect(status().isConflict());
        assertThat(count("design_group")).isOne();
    }

    @Test
    void cleanupRechecksSuccessDetectedAfterCandidateWasRead() {
        group(G, "UNKNOWN", "UNKNOWN");
        lifecycle.hide(USER, ID);
        jdbc.update(
                "UPDATE design_group SET purge_after=UTC_TIMESTAMP(3)-INTERVAL 1 DAY WHERE id=?",
                G);
        var candidates = mapper.purgeCandidates();
        assertThat(candidates).isNotEmpty();
        doReturn(candidates).when(mapper).purgeCandidates();
        jdbc.update("UPDATE design_shot SET status='SUCCEEDED',output_file_id=? WHERE id=?", G, G);
        lifecycle.cleanup();
        assertThat(count("design_group")).isOne();
        assertThat(count("design_shot")).isOne();
    }

    @Test
    void terminalGroupsOnlyReleaseTheirOwnFilesAndCalls() {
        group(G, "SUCCEEDED", "SUCCEEDED", "SUCCEEDED");
        group(G + 2, "FAILED", "FAILED");
        ref(G, "DESIGN_GROUP", G + 2);
        for (long id : List.of(G, G + 2)) {
            jdbc.update(
                    """
                INSERT INTO model_call(user_id,group_id,stage,provider,model,status,state,attempt_token,created_at,updated_at)
                VALUES(?,?,'PLAN','fixture','test','SUCCEEDED','SUCCEEDED',UUID(),NOW(),NOW())
                """,
                    USER,
                    id);
        }
        lifecycle.remove(USER, ID);
        assertThat(count("model_call")).isOne();
        assertThat(count("file_reference")).isOne();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT cleanup_after FROM file_asset WHERE id=?",
                                java.sql.Timestamp.class,
                                G))
                .isNull();
        lifecycle.remove(USER, "" + (G + 2));
        assertThat(count("model_call")).isZero();
        assertThat(count("file_reference")).isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT cleanup_after FROM file_asset WHERE id=?",
                                java.sql.Timestamp.class,
                                G))
                .isNotNull();
    }
}
