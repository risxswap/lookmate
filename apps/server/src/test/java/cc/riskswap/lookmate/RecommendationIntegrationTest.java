package cc.riskswap.lookmate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cc.riskswap.lookmate.common.model.dto.AccountDto;
import cc.riskswap.lookmate.common.model.param.*;
import cc.riskswap.lookmate.dao.mapper.RecommendationMapper;
import cc.riskswap.lookmate.integration.storage.ObjectStorage;
import cc.riskswap.lookmate.scheduler.*;
import cc.riskswap.lookmate.service.MiniappSessionService;
import cc.riskswap.lookmate.service.PersonProfileService;
import cc.riskswap.lookmate.service.RecommendationService;
import java.util.*;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@EnabledIfEnvironmentVariable(named = "LOOKMATE_INTEGRATION", matches = "true")
@SpringBootTest(properties = "lookmate.recommend.release=it-personal")
@MockitoBean(types = {AssetScheduler.class, RecognitionScheduler.class, GenerationScheduler.class})
class RecommendationIntegrationTest {
    private static final long USER = -30731, OTHER = -30732;
    @Autowired WebApplicationContext context;
    @Autowired PersonProfileService profiles;
    @Autowired JdbcTemplate db;
    @Autowired RecommendationService recommendations;
    @MockitoSpyBean RecommendationMapper mapper;
    @MockitoBean MiniappSessionService sessions;
    @MockitoBean ObjectStorage storage;
    private MockMvc mvc;
    private Long person;
    private String preferences, uses;

    @BeforeEach
    void setup() {
        clean();
        mvc =
                MockMvcBuilders.webAppContextSetup(context)
                        .addFilters(context.getBean(FilterChainProxy.class))
                        .build();
        for (long user : new long[] {USER, OTHER}) {
            db.update(
                    "INSERT INTO user(id,username,password_hash,created_at,updated_at) VALUES(?,?,'TEST',NOW(3),NOW(3))",
                    user,
                    "recs_" + -user);
            when(sessions.validate("session-" + user))
                    .thenReturn(new AccountDto(Long.toString(user), null, null));
        }
        DefaultPersonFixture.create(db, USER);
        person =
                db.queryForObject(
                        "SELECT default_person_id FROM user WHERE id=?", Long.class, USER);
        preferences = "/api/people/" + person + "/recommendation";
        uses = "/api/people/" + person + "/material-uses";
        material("HAIR", "uniform-buzz", "v2", "SHORT", "[1]", 1);
        material("OUTFIT", "minimal-gray-layers", "v1", "COMMUTE", "[1]", 1);
        material("TEMPLATE", "SUNSET_PAIR", "v1", "COUPLE", "[2]", 1);
        material("POSE", "STAND", "v3", "STANDING", "[1]", 1);
        material("POSE", "RIDGE_PAIR", "v3", "HIKING", "[2]", 0);
        material("SCENE", "CAFE", "v2", "DINING", "[1,2,3,4]", 1);
        material("SCENE", "WUGONG", "v2", "LANDMARK", "[1,2,3,4]", 1);
        material("SCENE", "STREET", "v2", "STREET_PHOTO", "[1,2,3,4]", 0);
    }

    private void material(
            String kind,
            String key,
            String version,
            String category,
            String participants,
            int featured) {
        db.update(
                """
        INSERT INTO catalog_material(release_key,kind,catalog_key,catalog_version,category,participants,
            channels,styles,default_order,bangs,texture,occasions,scene_tiers,featured,created_at,updated_at)
        VALUES('it-personal',?,?,?,?,?,'["HIKING"]','["MINIMAL"]',1,'NONE','STRAIGHT','["DAILY","COMMUTE"]',
            '{"_default":2,"WUGONG":0}',?,NOW(3),NOW(3))
        """,
                kind,
                key,
                version,
                category,
                participants,
                featured);
    }

    @AfterEach
    void clean() {
        for (String table :
                List.of(
                        "person_material_rank",
                        "person_material_use",
                        "person_preference",
                        "catalog_favorite",
                        "person")) {
            db.update("DELETE FROM " + table + " WHERE user_id IN (?,?)", USER, OTHER);
        }
        db.update("DELETE FROM user WHERE id IN (?,?)", USER, OTHER);
        db.update("DELETE FROM catalog_material WHERE release_key='it-personal'");
    }

    private ResultActions as(long user, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(
                request.header(MiniappSessionService.HEADER, "session-" + user)
                        .contentType("application/json"));
    }

    private String url(String kind) {
        return "/api/catalogs/" + kind + "?scope=recommended&personId=" + person;
    }

    private ResultActions follow() throws Exception {
        return as(
                USER,
                put(preferences)
                        .content(
                                """
        {"channels":["HIKING","SPORT"],"version":"0"}
        """));
    }

    @Test
    void checksIdentityStrictInputAndWritesWithoutChangingTheProfile() throws Exception {
        mvc.perform(get(preferences)).andExpect(status().isUnauthorized());
        as(OTHER, get(preferences)).andExpect(status().isNotFound());
        as(OTHER, get(url("HAIR"))).andExpect(status().isNotFound());
        as(OTHER, delete(uses)).andExpect(status().isNotFound());
        as(USER, get(preferences)).andExpect(jsonPath("$.data.channels").isEmpty());
        for (String input :
                List.of(
                        """
        {"channels":["HIKING","HIKING"],"version":"0"}
        """,
                        """
        {"channels":["UNKNOWN"],"version":"0"}
        """,
                        """
        {"channels":[],"version":"0","userId":"1"}
        """,
                        """
        {"channels":[],"channels":[],"version":"0"}
        """))
            as(USER, put(preferences).content(input)).andExpect(status().isBadRequest());
        follow().andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value("1"));
        follow().andExpect(jsonPath("$.data.version").value("1"));
        as(
                        USER,
                        put(preferences)
                                .content(
                                        """
        {"channels":[],"version":"0"}
        """))
                .andExpect(status().isConflict());
        assertThat(profiles.get(USER, person).getPreferences()).isNull();
        Map<String, Object> prefs = new LinkedHashMap<>(), sizes = new LinkedHashMap<>();
        for (var field : ProfileParameters.MEASUREMENTS) sizes.put(field, null);
        for (var field : PreferenceParameters.ARRAYS) prefs.put(field, List.of());
        for (var field : PreferenceParameters.TEXTS) prefs.put(field, null);
        prefs.put("outfitNote", "通勤");
        var saved =
                profiles.saveForm(
                        USER,
                        person,
                        Map.of(
                                "version",
                                "0",
                                "displayName",
                                "测试",
                                "birthDate",
                                "1998-05-01",
                                "gender",
                                "MALE",
                                "preferences",
                                prefs,
                                "measurements",
                                sizes));
        assertThat(saved.getPreferences()).containsEntry("outfitNote", "通勤");
        as(USER, get(preferences)).andExpect(jsonPath("$.data.channels[1]").value("SPORT"));
        as(
                        USER,
                        put(preferences)
                                .content(
                                        """
        {"channels":[],"version":"1"}
        """))
                .andExpect(jsonPath("$.data.version").value("2"));
        assertThat(profiles.get(USER, person).getPreferences()).containsEntry("outfitNote", "通勤");
        db.update("UPDATE person SET status='ARCHIVED' WHERE id=?", person);
        as(USER, get(url("SCENE"))).andExpect(status().isNotFound());
        follow().andExpect(status().isNotFound());
    }

    @Test
    void restoringAnArchivedPersonSchedulesTheirPreviousInterests() throws Exception {
        follow().andExpect(status().isOk());
        db.update("UPDATE person SET status='ARCHIVED' WHERE id=?", person);
        db.update("UPDATE person_preference SET rank_due_at=NULL WHERE person_id=?", person);
        as(
                        USER,
                        post("/api/people/" + person + "/restore")
                                .content(
                                        """
        {"version":"0"}
        """))
                .andExpect(status().isOk());
        as(USER, get(preferences)).andExpect(jsonPath("$.data.channels[0]").value("HIKING"));
        assertThat(
                        db.queryForObject(
                                "SELECT rank_revision FROM person_preference WHERE person_id=? AND rank_due_at<=UTC_TIMESTAMP(3)",
                                Integer.class,
                                person))
                .isEqualTo(2);
    }

    @Test
    void featuredAndExplicitScopesKeepAllFiveCatalogShapes() throws Exception {
        as(USER, get(url("SCENE")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.batch").value("0"));
        as(USER, get(url("SCENE") + "&channel=HIKING"))
                .andExpect(jsonPath("$.data.total").value(3));
        as(USER, get(url("SCENE") + "&channel=SPORT")).andExpect(jsonPath("$.data.total").value(0));
        as(USER, get(url("POSE") + "&participants=2")).andExpect(jsonPath("$.data.total").value(0));
        as(USER, get(url("POSE") + "&participants=2&sceneKey=WUGONG"))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].recommended").value(true))
                .andExpect(jsonPath("$.data.items[0].key").value("RIDGE_PAIR"));
        as(USER, get(url("HAIR") + "&bangs=NONE&texture=STRAIGHT&length=SHORT"))
                .andExpect(jsonPath("$.data.items[0].images.length()").value(3))
                .andExpect(jsonPath("$.data.items[0].key").value("uniform-buzz"));
        as(USER, get(url("OUTFIT") + "&occasion=DAILY&style=MINIMAL"))
                .andExpect(jsonPath("$.data.items[0].image.url").isString())
                .andExpect(jsonPath("$.data.items[0].image.file").doesNotExist());
        as(USER, get(url("TEMPLATE") + "&participants=2"))
                .andExpect(jsonPath("$.data.items[0].roles.length()").value(2));
        as(USER, get(url("TEMPLATE") + "&participants=4"))
                .andExpect(jsonPath("$.data.total").value(0));
        as(USER, get(url("HAIR") + "&participants=2")).andExpect(status().isBadRequest());
        as(USER, get(url("POSE") + "&sceneKey=INVALID")).andExpect(status().isBadRequest());
        as(USER, get(url("SCENE") + "&page=2")).andExpect(status().isBadRequest());
        db.update("DELETE FROM catalog_material WHERE release_key='it-personal' AND kind='HAIR'");
        as(USER, get(url("HAIR")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("CATALOG_NOT_READY"));
    }

    @Test
    void multiChoiceUsesCompleteMatchesAndChecksEachCode() throws Exception {
        as(USER, get(url("POSE") + "&range=all&participants=2"))
                .andExpect(jsonPath("$.data.total").value(1));
        db.update(
                "UPDATE catalog_material SET styles=JSON_ARRAY('RELAXED','CINEMATIC') WHERE release_key='it-personal' AND kind='POSE'");
        as(
                        USER,
                        get(
                                url("POSE")
                                        + "&range=all&participants=1,2&category=HIKING,STANDING&style=RELAXED,CINEMATIC&sceneKey=WUGONG"))
                .andExpect(jsonPath("$.data.total").value(2));
        as(
                        USER,
                        get(
                                url("POSE")
                                        + "&range=all&participants=2,3&style=RELAXED,HK&category=STANDING,MOVING"))
                .andExpect(jsonPath("$.data.total").value(0));
        as(
                        USER,
                        get(
                                url("HAIR")
                                        + "&range=all&channel=STREET,HIKING&length=LONG,SHORT&bangs=LIGHT,NONE&texture=WAVY,STRAIGHT"))
                .andExpect(jsonPath("$.data.total").value(1));
        as(USER, get(url("HAIR") + "&range=all&channel=STREET,TRAVEL&length=LONG,SHORT"))
                .andExpect(jsonPath("$.data.total").value(0));
        as(USER, get(url("OUTFIT") + "&range=all&occasion=DAILY,COMMUTE&style=RETRO,MINIMAL"))
                .andExpect(jsonPath("$.data.total").value(1));
        as(USER, get(url("TEMPLATE") + "&range=all&participants=1,2&category=COUPLE,FAMILY"))
                .andExpect(jsonPath("$.data.total").value(1));
        for (String invalid :
                List.of(
                        "range=other",
                        "channel=STREET,UNKNOWN",
                        "channel=HIKING,",
                        "participants=1,5",
                        "participants=1,,2",
                        "category=LANDMARK,!",
                        "style=RELAXED,UNKNOWN"))
            as(USER, get(url("POSE") + "&" + invalid)).andExpect(status().isBadRequest());
    }

    @Test
    void scenesMergeChannelsWithCategoriesBeforePagingAndKeepFavoritesPrivate() throws Exception {
        db.update(
                "UPDATE catalog_material SET channels=JSON_ARRAY('STREET','TRAVEL') WHERE release_key='it-personal' AND kind='SCENE' AND catalog_key='STREET'");
        String filters =
                url("SCENE")
                        + "&channel=STREET,TRAVEL&category=DINING,STREET_PHOTO&participants=1,2&pageSize=1";
        as(USER, get(filters + "&range=all"))
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items[0].key").value("CAFE"));
        as(USER, get(filters + "&range=all&page=2&release=it-personal&batch=0"))
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items[0].key").value("STREET"));
        as(OTHER, put("/api/catalog-favorites/SCENE/CAFE")).andExpect(status().isCreated());
        as(USER, put("/api/catalog-favorites/SCENE/STREET")).andExpect(status().isCreated());
        as(USER, get(filters + "&range=favorites"))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].key").value("STREET"))
                .andExpect(jsonPath("$.data.items[0].favorited").value(true));
        as(OTHER, get(filters + "&range=favorites")).andExpect(status().isNotFound());
    }

    @Test
    void oldBatchPersistsUntilExpiryAndClearPreservesFollows() throws Exception {
        follow().andExpect(status().isOk());
        db.update(
                "UPDATE person_preference SET rank_batch=1,rank_release='it-personal' WHERE person_id=?",
                person);
        db.update(
                """
        INSERT INTO person_material_rank(user_id,person_id,batch_no,material_id,person_rank,featured,created_at,updated_at)
        SELECT ?,?,1,id,IF(catalog_key='WUGONG',1,2),catalog_key!='STREET',NOW(3),NOW(3)
        FROM catalog_material WHERE release_key='it-personal' AND kind='SCENE'
        """,
                USER,
                person);
        String first = url("SCENE") + "&pageSize=1";
        as(USER, get(first))
                .andExpect(jsonPath("$.data.items[0].key").value("WUGONG"))
                .andExpect(jsonPath("$.data.batch").value("1"));
        String second = first + "&release=it-personal&batch=1&page=2";
        db.update("UPDATE person_preference SET rank_batch=2 WHERE person_id=?", person);
        db.update(
                "UPDATE person_material_rank SET expires_at=DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 30 MINUTE) WHERE person_id=?",
                person);
        as(USER, get(second)).andExpect(jsonPath("$.data.items[0].key").value("CAFE"));
        db.update(
                "UPDATE person_material_rank SET expires_at=UTC_TIMESTAMP(3) WHERE person_id=?",
                person);
        as(USER, get(second))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RECOMMENDATION_EXPIRED"));
        as(USER, delete(uses)).andExpect(status().isOk());
        as(USER, get(preferences)).andExpect(jsonPath("$.data.channels[0]").value("HIKING"));
        as(USER, get(first)).andExpect(jsonPath("$.data.batch").value("0"));
    }

    private static final String USE_HAIR =
            """
        {"eventId":"33cccccc-aaaa-1111-9999-ffffffffffff","items":[
        {"kind":"HAIR","key":"uniform-buzz","version":"v2"}]}
        """;

    @Test
    void concurrentUsesOnlyRegisterOnce() throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Void> request =
                    () -> {
                        barrier.await(5, TimeUnit.SECONDS);
                        recommendations.recordUse(USER, person, USE_HAIR);
                        return null;
                    };
            var first = pool.submit(request);
            var second = pool.submit(request);
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        }
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM person_material_use WHERE person_id=?",
                                Integer.class,
                                person))
                .isEqualTo(1);
        assertThat(
                        db.queryForObject(
                                "SELECT rank_revision FROM person_preference WHERE person_id=?",
                                Integer.class,
                                person))
                .isEqualTo(1);
    }

    @Test
    void schedulingFailureRollsBackUsesAndNewPreference() {
        doThrow(new IllegalStateException("test schedule rollback"))
                .when(mapper)
                .schedule(eq(USER), eq(person), anyInt());
        assertThatThrownBy(() -> recommendations.recordUse(USER, person, USE_HAIR))
                .hasMessage("test schedule rollback");
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM person_material_use WHERE person_id=?",
                                Integer.class,
                                person))
                .isZero();
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM person_preference WHERE person_id=?",
                                Integer.class,
                                person))
                .isZero();
    }

    @Test
    void explicitUseIsIdempotentAcrossReleases() throws Exception {
        String event =
                """
            {"eventId":"33cccccc-aaaa-1111-9999-ffffffffffff","items":[
            {"kind":"HAIR","key":"uniform-buzz","version":"v2"},
            {"kind":"OUTFIT","key":"minimal-gray-layers","version":"v1"},
            {"kind":"TEMPLATE","key":"SUNSET_PAIR","version":"v1"},
            {"kind":"SCENE","key":"WUGONG","version":"v2"},
            {"kind":"POSE","key":"RIDGE_PAIR","version":"v3"}]}
            """;
        as(OTHER, post(uses).content(event)).andExpect(status().isNotFound());
        as(USER, post(uses).content(event.replace("WUGONG", "BAD")))
                .andExpect(status().isConflict());
        as(USER, post(uses).content(event.replace("HAIR", "POSE")))
                .andExpect(status().isBadRequest());
        as(USER, post(uses).content(event)).andExpect(status().isOk());
        db.update(
                "UPDATE catalog_material SET release_key='it-personal-old' WHERE release_key='it-personal'");
        try {
            as(USER, post(uses).content(event)).andExpect(status().isOk());
            as(USER, post(uses).content(event.replace("WUGONG", "CAFE")))
                    .andExpect(status().isConflict());
            assertThat(
                            db.queryForObject(
                                    "SELECT COUNT(*) FROM person_material_use WHERE person_id=?",
                                    Integer.class,
                                    person))
                    .isEqualTo(5);
            assertThat(
                            db.queryForObject(
                                    "SELECT rank_revision FROM person_preference WHERE person_id=?",
                                    Integer.class,
                                    person))
                    .isEqualTo(1);
            as(USER, delete(uses)).andExpect(status().isOk());
            assertThat(
                            db.queryForObject(
                                    "SELECT COUNT(*) FROM person_material_use WHERE person_id=?",
                                    Integer.class,
                                    person))
                    .isZero();
        } finally {
            db.update("DELETE FROM catalog_material WHERE release_key='it-personal-old'");
        }
    }
}
