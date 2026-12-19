package cc.riskswap.lookmate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cc.riskswap.lookmate.common.model.dto.AccountDto;
import cc.riskswap.lookmate.integration.storage.ObjectStorage;
import cc.riskswap.lookmate.scheduler.*;
import cc.riskswap.lookmate.service.CatalogService;
import cc.riskswap.lookmate.service.MiniappSessionService;
import cc.riskswap.lookmate.service.StudioCatalogFixture;
import cc.riskswap.lookmate.service.StudioCatalogService;
import java.util.List;
import java.util.concurrent.Executors;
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
@SpringBootTest(
        properties = {
            "lookmate.hairstyles.current-version=v999",
            "lookmate.outfit-inspirations.current-version=v999"
        })
@MockitoBean(types = {AssetScheduler.class, RecognitionScheduler.class, GenerationScheduler.class})
class CatalogIntegrationTest {
    private static final long USER = -30681;
    private static final long OTHER = -30682;
    private static final String CAFE = "/api/catalog-favorites/SCENE/CAFE";
    @Autowired WebApplicationContext context;
    @Autowired CatalogService catalogs;
    @MockitoSpyBean StudioCatalogService studio;
    @Autowired JdbcTemplate db;
    @MockitoBean MiniappSessionService sessions;
    @MockitoBean ObjectStorage storage;
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        clean();
        mvc =
                MockMvcBuilders.webAppContextSetup(context)
                        .addFilters(context.getBean(FilterChainProxy.class))
                        .build();
        for (long id : new long[] {USER, OTHER}) {
            db.update(
                    "INSERT INTO user(id,username,password_hash,created_at,updated_at) VALUES(?,?,'TEST',NOW(3),NOW(3))",
                    id,
                    "catalog_" + -id);
            when(sessions.validate("session-" + id))
                    .thenReturn(new AccountDto(Long.toString(id), null, null));
        }
    }

    @AfterEach
    void clean() {
        db.update("DELETE FROM catalog_favorite WHERE user_id IN (?,?)", USER, OTHER);
        db.update("DELETE FROM user WHERE id IN (?,?)", USER, OTHER);
    }

    private ResultActions as(long id, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header(MiniappSessionService.HEADER, "session-" + id));
    }

    @Test
    void listsAndValidatesCurrentManifest() throws Exception {
        mvc.perform(get("/api/catalogs/SCENE")).andExpect(status().isUnauthorized());
        as(USER, get("/api/catalogs/SCENE/categories"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(14));
        as(USER, get("/api/catalogs/SCENE?category=HIKING&participants=4&page=2&pageSize=1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(2))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].category").value("HIKING"));
        as(USER, get("/api/catalogs/SCENE?category=LANDMARK"))
                .andExpect(jsonPath("$.data.total").value(18));
        as(USER, get("/api/catalogs/SCENE/WUGONG"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value("v2"))
                .andExpect(jsonPath("$.data.image.url").isString())
                .andExpect(jsonPath("$.data.presets.scene").isString())
                .andExpect(jsonPath("$.data.availability").value("AVAILABLE"));
        as(USER, get("/api/catalogs/POSE/STAND"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.roles[0].key").value("p1"))
                .andExpect(jsonPath("$.data.presets.pose").isString());
        as(USER, get("/api/catalogs/TEMPLATE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isArray());
        for (String path :
                List.of(
                        "catalogs/BAD",
                        "catalogs/POSE?participants=5",
                        "catalogs/SCENE?pageSize=101",
                        "catalogs/SCENE?scope=private",
                        "catalog-favorites",
                        "catalog-favorites?kind=BAD"))
            as(USER, get("/api/" + path)).andExpect(status().isBadRequest());
    }

    @Test
    void ordinaryAndFavoriteListsAcceptMultipleAttributesWithoutPublishedMaterial()
            throws Exception {
        as(USER, get("/api/catalogs/SCENE?category=LANDMARK,HIKING&participants=1,4&pageSize=1"))
                .andExpect(jsonPath("$.data.total").value(30))
                .andExpect(jsonPath("$.data.items.length()").value(1));
        as(USER, get("/api/catalogs/HAIR?length=SHORT,LONG&bangs=NONE,LIGHT&texture=STRAIGHT,WAVY"))
                .andExpect(jsonPath("$.data.items[0].key").value("test-0"));
        as(USER, put("/api/catalog-favorites/OUTFIT/test-0")).andExpect(status().isCreated());
        as(USER, get("/api/catalog-favorites?kind=OUTFIT&occasion=DAILY,DATE&style=MINIMAL,RETRO"))
                .andExpect(jsonPath("$.data.total").value(1));
        as(USER, get("/api/catalogs/HAIR?length=SHORT,UNKNOWN")).andExpect(status().isBadRequest());
    }

    @Test
    void textSceneIsSelectableAndFavoritableWithoutAnAssetUrl() throws Exception {
        StudioCatalogFixture.useTextScene(studio);
        as(USER, get("/api/catalogs/SCENE/TEXT_TEST"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.image").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.availability").value("AVAILABLE"));
        as(USER, put("/api/catalog-favorites/SCENE/TEXT_TEST")).andExpect(status().isCreated());
        as(USER, get("/api/catalog-favorites?kind=SCENE&category=COAST"))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].key").value("TEXT_TEST"))
                .andExpect(jsonPath("$.data.items[0].presets.scene").value("浪花打在礁石上"))
                .andExpect(
                        jsonPath("$.data.items[0].image").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.items[0].availability").value("AVAILABLE"));
    }

    @Test
    void posesAreFilteredBeforePagingAndRecommendationsDoNotReorderFavorites() throws Exception {
        String query =
                "/api/catalogs/POSE?participants=2&sceneKey=WUGONG&style=CINEMATIC&pageSize=1";
        mvc.perform(get(query)).andExpect(status().isUnauthorized());
        as(USER, get(query))
                .andExpect(jsonPath("$.data.items[0].key").value("RIDGE_PAIR"))
                .andExpect(jsonPath("$.data.items[0].version").value("v3"))
                .andExpect(jsonPath("$.data.items[0].recommended").value(true));
        as(USER, get(query + "&page=2"))
                .andExpect(jsonPath("$.data.items[0].key").value("PEAK_PAIR"));
        as(USER, get("/api/catalogs/POSE?style=RELAX")).andExpect(status().isBadRequest());
        as(USER, get("/api/catalog-favorites?kind=POSE&style=BAD"))
                .andExpect(status().isBadRequest());
        as(USER, get("/api/catalogs/POSE?sceneKey=UNKNOWN&participants=2"))
                .andExpect(
                        jsonPath("$.data.items[0].key")
                                .value(
                                        studio.list("POSE", null, 2, 1, 1)
                                                .getItems()
                                                .getFirst()
                                                .key()));
        for (var key : List.of("RIDGE_PAIR", "BACK_TO_BACK"))
            as(USER, put("/api/catalog-favorites/POSE/" + key)).andExpect(status().isCreated());
        String favorites = "/api/catalog-favorites?kind=POSE&sceneKey=WUGONG";
        as(USER, get(favorites))
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items[0].key").value("BACK_TO_BACK"))
                .andExpect(jsonPath("$.data.items[0].recommended").value(false))
                .andExpect(jsonPath("$.data.items[1].recommended").value(true));
        as(USER, get(favorites + "&style=CINEMATIC"))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].key").value("RIDGE_PAIR"));
        as(OTHER, get(favorites)).andExpect(jsonPath("$.data.total").value(0));
        db.update(
                "UPDATE catalog_favorite SET catalog_key='OLD',display_snapshot=JSON_SET(display_snapshot,'$.key','OLD') WHERE user_id=? AND kind='POSE' AND catalog_key='RIDGE_PAIR'",
                USER);
        as(USER, get(favorites + "&style=CINEMATIC,HK&participants=2,3&category=HIKING,MOVING"))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].availability").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.items[0].recommended").value(false));
    }

    @Test
    void textPoseIsAvailableAndCanBeSavedWithoutAnImage() throws Exception {
        StudioCatalogFixture.useTextPose(studio);
        as(USER, put("/api/catalog-favorites/POSE/TEXT_TEST")).andExpect(status().isCreated());
        as(USER, get("/api/catalogs/POSE?scope=favorites&style=RELAXED&sceneKey=WUGONG"))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(
                        jsonPath("$.data.items[0].image").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.items[0].presets.pose").value("左转回眸"))
                .andExpect(jsonPath("$.data.items[0].recommended").value(true))
                .andExpect(jsonPath("$.data.items[0].availability").value("AVAILABLE"));
        as(USER, get("/api/catalogs/POSE?scope=favorites&style=RELAXED&sceneKey=RIDGE_TRAIL"))
                .andExpect(jsonPath("$.data.items[0].recommended").value(false));
        verifyNoInteractions(storage);
    }

    @Test
    void templateFavoritesMatchOnlySupportedCounts() throws Exception {
        as(USER, put("/api/catalog-favorites/TEMPLATE/SUNSET_PAIR"))
                .andExpect(status().isCreated());
        as(USER, get("/api/catalog-favorites?kind=TEMPLATE&participants=2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].roles.length()").value(2))
                .andExpect(jsonPath("$.data.items[0].presets.light").isString())
                .andExpect(
                        jsonPath("$.data.items[0].image.url")
                                .value("/api/catalogs/TEMPLATE/assets/v1/SUNSET_PAIR.png"));
        as(USER, get("/api/catalog-favorites?kind=TEMPLATE&participants=1"))
                .andExpect(jsonPath("$.data.total").value(0));
    }

    @Test
    void signsCurrentImagesOnly() throws Exception {
        String path =
                "/api/catalogs/SCENE/assets/v2/"
                        + studio.detail("SCENE", "WUGONG").image().filename()
                        + "/access";
        as(USER, get("/api/catalogs/SCENE/assets/v1/CAFE.png/access"))
                .andExpect(status().isNotFound());
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        as(USER, get(path.replace("v2", "v1"))).andExpect(status().isNotFound());
        as(USER, get(path.replace("SCENE", "POSE"))).andExpect(status().isNotFound());
        as(USER, get(path + "?variant=ORIGINAL")).andExpect(status().isBadRequest());
        verifyNoInteractions(storage);
        when(storage.available()).thenReturn(true);
        when(storage.bucket()).thenReturn("private");
        when(storage.imageUrl(
                        eq("private"),
                        startsWith("platform-catalog/studio-catalog/v2/"),
                        anyLong(),
                        eq(1280),
                        eq(1280),
                        eq(85)))
                .thenReturn("https://image.invalid/display");
        as(USER, get(path + "?variant=DISPLAY"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.url").value("https://image.invalid/display"))
                .andExpect(jsonPath("$.data.expiresAt").exists());
    }

    @Test
    void concurrentFavoriteIsUniqueAndScopedByAccountAndKind() throws Exception {
        as(USER, put(CAFE).content("{}")).andExpect(status().isBadRequest());
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> catalogs.favorite(USER, "SCENE", "CAFE"));
            var two = pool.submit(() -> catalogs.favorite(USER, "SCENE", "CAFE"));
            assertThat(one.get().created()).isNotEqualTo(two.get().created());
            assertThat(one.get().data()).isEqualTo(two.get().data());
        }
        as(USER, put(CAFE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.favoritedAt").isString());
        as(USER, delete(CAFE).content("{}")).andExpect(status().isBadRequest());
        as(OTHER, delete(CAFE)).andExpect(status().isOk());
        as(OTHER, get("/api/catalog-favorites?kind=SCENE"))
                .andExpect(jsonPath("$.data.total").value(0));
        as(USER, get("/api/catalog-favorites?kind=POSE"))
                .andExpect(jsonPath("$.data.total").value(0));
        as(USER, get("/api/catalogs/SCENE/CAFE"))
                .andExpect(jsonPath("$.data.favorited").value(true));
        as(USER, get("/api/catalogs/SCENE?scope=favorites"))
                .andExpect(jsonPath("$.data.total").value(1));
    }

    @Test
    void retiredSnapshotIsPrivateAndCurrentMetadataWinsForActiveKeys() throws Exception {
        as(USER, put(CAFE)).andExpect(status().isCreated());
        db.update(
                """
            INSERT INTO catalog_favorite(user_id,kind,catalog_key,display_snapshot,created_at,updated_at)
            SELECT user_id,kind,'RETIRED',JSON_SET(display_snapshot,'$.key','RETIRED'),NOW(3),NOW(3)
            FROM catalog_favorite WHERE user_id=? AND kind='SCENE' AND catalog_key='CAFE'
            """,
                USER);
        db.update(
                "UPDATE catalog_favorite SET display_snapshot=JSON_SET(display_snapshot,'$.category','OLD') WHERE user_id=? AND kind='SCENE' AND catalog_key='CAFE'",
                USER);
        String page = "/api/catalog-favorites?kind=SCENE&category=DINING&participants=2&pageSize=1";
        as(USER, get(page))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items[0].availability").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.items[0].image").doesNotExist());
        as(USER, get(page + "&page=2"))
                .andExpect(jsonPath("$.data.items[0].availability").value("AVAILABLE"));
        as(USER, get("/api/catalog-favorites?kind=SCENE&category=OLD"))
                .andExpect(jsonPath("$.data.total").value(0));
        String detail = "/api/catalogs/SCENE/RETIRED";
        String change = "/api/catalog-favorites/SCENE/RETIRED";
        as(OTHER, get(detail)).andExpect(status().isNotFound());
        as(USER, get(detail))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.key").value("RETIRED"));
        as(USER, put(change)).andExpect(status().isNotFound());
        as(USER, delete(change)).andExpect(status().isOk());
        as(USER, delete(change)).andExpect(status().isOk());
        as(USER, get(detail)).andExpect(status().isNotFound());
    }

    @Test
    void hairAndOutfitShareProfessionalFavoritesAndFilters() throws Exception {
        as(USER, put("/api/hairstyles/test-0/favorite")).andExpect(status().isCreated());
        as(USER, get("/api/catalog-favorites?kind=HAIR&category=SHORT&bangs=NONE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].key").value("test-0"))
                .andExpect(jsonPath("$.data.items[0].images[0].angle").value("FRONT"));
        as(USER, put("/api/catalog-favorites/OUTFIT/test-0")).andExpect(status().isCreated());
        as(USER, get("/api/outfit-inspirations/test-0"))
                .andExpect(jsonPath("$.data.favorited").value(true));
        as(USER, get("/api/catalogs/OUTFIT?scope=favorites&style=MINIMAL&occasion=DAILY"))
                .andExpect(jsonPath("$.data.items[0].primaryOccasion").value("DAILY"));
        as(USER, delete("/api/catalog-favorites/HAIR/test-0")).andExpect(status().isOk());
        as(USER, get("/api/hairstyles/test-0"))
                .andExpect(jsonPath("$.data.favorited").value(false));
        as(USER, get("/api/outfit-inspirations/test-0"))
                .andExpect(jsonPath("$.data.favorited").value(true));
        assertThat(
                        db.queryForList(
                                "SELECT kind FROM catalog_favorite WHERE user_id=? AND catalog_key='test-0'",
                                String.class,
                                USER))
                .containsExactly("OUTFIT");
    }
}
