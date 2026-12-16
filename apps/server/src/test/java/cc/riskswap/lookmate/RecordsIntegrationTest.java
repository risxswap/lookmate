package cc.riskswap.lookmate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.filter.AuthGuardFilter;
import cc.riskswap.lookmate.common.model.dto.AccountDto;
import cc.riskswap.lookmate.dao.mapper.RecordsMapper;
import cc.riskswap.lookmate.service.RecordsService;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@EnabledIfEnvironmentVariable(named = "LOOKMATE_INTEGRATION", matches = "true")
@SpringBootTest
class RecordsIntegrationTest {
    private static final long USER = -801;
    private static final long OTHER = -802;
    private static final long BASE = 9007199254750000L;
    @Autowired
    private RecordsService service;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private org.springframework.web.context.WebApplicationContext webContext;
    @MockitoSpyBean
    private RecordsMapper mapper;

    @BeforeEach
    void setup() {
        clean();
        for (long user : new long[] {USER, OTHER})
            jdbc.update(
                    """
                INSERT INTO `user` (id,username,password_hash,created_at,updated_at)
                VALUES (?,?,'TEST_ONLY',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """,
                    user,
                    "records_test_" + -user);
    }

    @AfterEach
    void clean() {
        reset(mapper);
        for (String table :
                List.of(
                        "favorite_folder_item",
                        "favorite_folder",
                        "design_favorite",
                        "design_shot",
                        "design_group"))
            jdbc.update("DELETE FROM " + table + " WHERE user_id IN (?,?)", USER, OTHER);
        jdbc.update("DELETE FROM `user` WHERE id IN (?,?)", USER, OTHER);
    }

    @Test
    void favoriteMembershipLifecyclePreservesOtherFoldersAndResults() {
        task(BASE, USER, "SUCCEEDED", false);
        var favorite = favorite();
        var again = favorite();
        assertThat(again.getId()).isEqualTo(favorite.getId());
        assertThat(again.getCreatedAt()).isEqualTo(favorite.getCreatedAt());
        var a = service.createCollection(USER, "A");
        var b = service.createCollection(USER, "B");
        service.membership(USER, a.getId(), favorite.getId(), true);
        service.membership(USER, a.getId(), favorite.getId(), true);
        service.membership(USER, b.getId(), favorite.getId(), true);
        assertThat(
                        service.favorites(USER, null, null, a.getId())
                                .getItems()
                                .getFirst()
                                .getCollectionIds())
                .containsExactlyInAnyOrder(a.getId(), b.getId());
        service.membership(USER, a.getId(), favorite.getId(), false);
        assertThat(service.favorites(USER, null, null, a.getId()).getTotal()).isZero();
        service.membership(USER, a.getId(), favorite.getId(), true);
        service.deleteCollection(USER, a.getId());
        assertThat(service.favorites(USER, null, null, b.getId()).getTotal()).isEqualTo(1);
        assertThat(
                        service.favorites(USER, null, null, null)
                                .getItems()
                                .getFirst()
                                .getCollectionIds())
                .containsExactly(b.getId());
        service.setFavorite(USER, "" + BASE, null, false);
        service.setFavorite(USER, "" + BASE, null, false);
        assertThat(service.favorites(USER, null, null, b.getId()).getTotal()).isZero();
        assertThat(count("favorite_folder_item")).isZero();
        assertThat(count("design_group")).isEqualTo(1);
    }

    @Test
    void separatesTargetsAndFiltersUnavailableShots() throws Exception {
        task(BASE, USER, "SUCCEEDED", false);
        task(BASE + 1, USER, "SUCCEEDED", false);
        task(BASE + 2, OTHER, "SUCCEEDED", false);
        task(BASE + 3, USER, "FAILED", false);
        task(BASE + 4, USER, "SUCCEEDED", true);
        service.setFavorite(USER, "" + BASE, null, true);
        service.setFavorite(USER, "" + BASE, "" + BASE, true);
        service.setFavorite(USER, "" + BASE, "" + BASE, true);
        var first = service.favorites(USER, "1", "1", null);
        assertThat(first.getTotal()).isEqualTo(2);
        assertThat(first.getItems().getFirst().getTargetType()).isEqualTo("SHOT");
        assertThat(first.getItems().getFirst().getShots()).hasSize(1);
        assertThat(service.favorites(USER, "2", "1", null).getItems().getFirst().getTargetType())
                .isEqualTo("GROUP");
        assertThat(service.favorites(USER, "2147483647", "100", null).getItems()).isEmpty();
        assertThat(service.favorites(OTHER, null, null, null).getTotal()).isZero();
        error(() -> service.setFavorite(OTHER, "" + BASE, null, true), "DESIGN_NOT_FOUND");
        error(() -> service.setFavorite(USER, "" + BASE, "" + (BASE + 1), true), "SHOT_NOT_FOUND");
        error(() -> service.setFavorite(USER, "" + (BASE + 3), null, true), "ACTION_NOT_ALLOWED");
        error(() -> service.setFavorite(USER, "" + (BASE + 4), null, true), "DESIGN_NOT_FOUND");
        error(() -> service.favorites(USER, null, "101", null), "INVALID_REQUEST");
        for (String value : List.of("0", "1.5", "-1", "9223372036854775808", ""))
            error(() -> service.favorites(USER, value, null, null), "INVALID_REQUEST");
        var foreign = service.createCollection(OTHER, "private");
        error(() -> service.favorites(USER, null, null, foreign.getId()), "COLLECTION_NOT_FOUND");
        error(
                () ->
                        service.membership(
                                OTHER, foreign.getId(), first.getItems().getFirst().getId(), true),
                "FAVORITE_NOT_FOUND");
        var mvc = MockMvcBuilders.webAppContextSetup(webContext).build();
        var account = new AccountDto("" + USER, "records_test_801", null);
        mvc.perform(get("/api/favorites").requestAttr(AuthGuardFilter.ACCOUNT, account))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].groupId").value("" + BASE))
                .andExpect(jsonPath("$.data.items[0].outputFileId").value("" + BASE))
                .andExpect(jsonPath("$.data.items[0].shots[0].shotId").value("" + BASE))
                .andExpect(jsonPath("$.data.items[0].shots[0].favoriteId").doesNotExist());
        mvc.perform(
                        put("/api/designs/" + BASE + "/shots/" + BASE + "/favorite")
                                .requestAttr(AuthGuardFilter.ACCOUNT, account))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.favorited").value(true));
        service.setFavorite(USER, "" + BASE, "" + BASE, false);
        assertThat(service.favorites(USER, null, null, null).getItems().getFirst().getTargetType())
                .isEqualTo("GROUP");
        jdbc.update("UPDATE design_shot SET deleted_at=UTC_TIMESTAMP(3) WHERE id=?", BASE);
        assertThat(service.favorites(USER, null, null, null).getTotal()).isZero();
    }

    @Test
    void normalizesNamesValidatesCodePointsAndUsesVersionConflicts() {
        var a = service.createCollection(USER, "\u0085\u00a0 e\u0301\u3000");
        assertThat(a.getName()).isEqualTo("é");
        error(() -> service.createCollection(USER, "é"), "COLLECTION_NAME_EXISTS");
        service.createCollection(USER, "É");
        for (String bad : List.of("", " \u0085\u00a0", "字".repeat(65), "😀".repeat(65)))
            error(() -> service.createCollection(USER, bad), "VALIDATION_ERROR");
        service.createCollection(USER, "😀".repeat(64));
        error(() -> service.createCollection(USER, null), "VALIDATION_ERROR");
        var changed = service.renameCollection(USER, a.getId(), "new", a.getVersion());
        assertThat(changed.getVersion()).isEqualTo("1");
        error(
                () -> service.renameCollection(USER, a.getId(), "stale", a.getVersion()),
                "VERSION_CONFLICT");
        error(
                () -> service.renameCollection(USER, a.getId(), "bad", "9223372036854775808"),
                "VALIDATION_ERROR");
        assertThat(service.collections(USER, "1", "1").getTotal()).isEqualTo(3);
        assertThat(service.collections(USER, "2147483647", "100").getItems()).isEmpty();
    }

    @Test
    void concurrentFavoritesAndMembershipsHaveSingleRowsAndRenameHasOneWinner() throws Exception {
        task(BASE, USER, "SUCCEEDED", false);
        var results = concurrent(() -> favorite().getId());
        assertThat(results).containsOnly(results.getFirst());
        assertThat(count("design_favorite")).isEqualTo(1);
        var folder = service.createCollection(USER, "parallel");
        concurrent(
                () -> {
                    service.membership(USER, folder.getId(), results.getFirst(), true);
                    return "ok";
                });
        assertThat(count("favorite_folder_item")).isEqualTo(1);
        var renamed =
                concurrent(
                        () -> {
                            try {
                                service.renameCollection(USER, folder.getId(), "renamed", "0");
                                return "ok";
                            } catch (ApiException error) {
                                return error.getCode();
                            }
                        });
        assertThat(renamed.stream().filter("ok"::equals).count()).isEqualTo(1);
        assertThat(renamed.stream().filter("VERSION_CONFLICT"::equals).count()).isEqualTo(3);
    }

    @Test
    void failureBetweenMembershipAndFavoriteDeletionRollsBackCommittedDatabaseState() {
        task(BASE, USER, "SUCCEEDED", false);
        var favorite = favorite();
        var folder = service.createCollection(USER, "rollback");
        service.membership(USER, folder.getId(), favorite.getId(), true);
        doThrow(new IllegalStateException("injected after membership delete"))
                .when(mapper)
                .deleteFavorite(USER, Long.valueOf(favorite.getId()));
        assertThatThrownBy(() -> service.setFavorite(USER, "" + BASE, null, false))
                .isInstanceOf(IllegalStateException.class);
        // No surrounding test transaction: these are independent reads after the proxied service
        // rolled back.
        assertThat(count("favorite_folder_item")).isEqualTo(1);
        assertThat(count("design_favorite")).isEqualTo(1);
        assertThat(count("design_group")).isEqualTo(1);
    }

    @Test
    void mvcUsesStrictJsonAndRejectsBodiesOnBodylessWrites() throws Exception {
        var mvc =
                org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(
                                webContext)
                        .build();
        var account =
                new cc.riskswap.lookmate.common.model.dto.AccountDto(
                        Long.toString(USER), "records_test_801", null);
        for (String body :
                List.of(
                        "{}",
                        "{\"name\":null}",
                        "{\"name\":42}",
                        "{\"name\":true}",
                        "{\"name\":[]}",
                        "{\"name\":\"ok\",\"owner\":1}")) {
            mvc.perform(
                            org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                    .post("/api/collections")
                                    .requestAttr(
                                            cc.riskswap.lookmate.common.filter.AuthGuardFilter
                                                    .ACCOUNT,
                                            account)
                                    .requestAttr(
                                            cc.riskswap.lookmate.common.api.ApiErrors.REQUEST_ID,
                                            "records-http-test")
                                    .contentType("application/json")
                                    .content(body))
                    .andExpect(
                            org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                    .status()
                                    .isBadRequest())
                    .andExpect(
                            org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                    .jsonPath("$.code")
                                    .value("VALIDATION_ERROR"));
        }
        mvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(
                                        "/api/designs/1/favorite")
                                .requestAttr(
                                        cc.riskswap.lookmate.common.filter.AuthGuardFilter.ACCOUNT,
                                        account)
                                .requestAttr(
                                        cc.riskswap.lookmate.common.api.ApiErrors.REQUEST_ID,
                                        "records-http-test")
                                .contentType("application/json")
                                .content("{}"))
                .andExpect(
                        org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                                .isBadRequest());
        mvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                        "/api/designs?page=")
                                .requestAttr(
                                        cc.riskswap.lookmate.common.filter.AuthGuardFilter.ACCOUNT,
                                        account)
                                .requestAttr(
                                        cc.riskswap.lookmate.common.api.ApiErrors.REQUEST_ID,
                                        "records-http-test"))
                .andExpect(
                        org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                                .isBadRequest())
                .andExpect(
                        org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath(
                                        "$.code")
                                .value("INVALID_REQUEST"));
        assertThat(count("favorite_folder")).isZero();
    }

    private List<String> concurrent(java.util.concurrent.Callable<String> action) throws Exception {
        var start = new CountDownLatch(1);
        var ready = new CountDownLatch(4);
        try (var pool = Executors.newFixedThreadPool(4)) {
            var futures =
                    java.util.stream.IntStream.range(0, 4)
                            .mapToObj(
                                    i ->
                                            pool.submit(
                                                    () -> {
                                                        ready.countDown();
                                                        start.await();
                                                        return action.call();
                                                    }))
                            .toList();
            assertThat(ready.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            start.countDown();
            var values = new java.util.ArrayList<String>();
            for (var future : futures)
                values.add(future.get(15, java.util.concurrent.TimeUnit.SECONDS));
            return values;
        }
    }

    private long count(String table) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE user_id = ?", Long.class, USER);
    }

    private void error(Runnable action, String code) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(
                        ApiException.class, error -> assertThat(error.getCode()).isEqualTo(code));
    }

    private cc.riskswap.lookmate.common.model.dto.FavoriteDto favorite() {
        service.setFavorite(USER, "" + BASE, null, true);
        return service.favorites(USER, null, null, null).getItems().getFirst();
    }

    private void task(long id, long user, String status, boolean hidden) {
        jdbc.update(
                """
                INSERT INTO design_group(id,user_id,kind,origin,client_request_id,request_hash,shot_count,status,
                    input_snapshot,config_snapshot,hidden_at,created_at,updated_at)
                VALUES(?,?,'STUDIO','FREE',UUID(),UNHEX(SHA2(UUID(),256)),1,?,JSON_OBJECT(),JSON_OBJECT(),
                    IF(?,UTC_TIMESTAMP(3),NULL),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """,
                id,
                user,
                status,
                hidden);
        jdbc.update(
                """
                INSERT INTO design_shot(id,user_id,group_id,position,status,output_file_id,created_at,updated_at)
                VALUES(?,?,?,1,?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """,
                id,
                user,
                id,
                status,
                id);
    }
}
