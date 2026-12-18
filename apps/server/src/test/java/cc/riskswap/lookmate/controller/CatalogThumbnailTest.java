package cc.riskswap.lookmate.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cc.riskswap.lookmate.common.filter.AuthGuardFilter;
import cc.riskswap.lookmate.common.model.dto.AccountDto;
import cc.riskswap.lookmate.config.AssetProperties;
import cc.riskswap.lookmate.dao.entity.CatalogFavoriteRow;
import cc.riskswap.lookmate.dao.mapper.*;
import cc.riskswap.lookmate.integration.storage.QiniuObjectStorage;
import cc.riskswap.lookmate.service.*;
import com.qiniu.util.Auth;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

class CatalogThumbnailTest {
    @Test
    void listEndpointsIncludeSignedThumbnailWithoutChangingTheDetailOrCachedImage()
            throws Exception {
        var properties = new AssetProperties();
        properties.setAccessKey("test-access");
        properties.setSecretKey("test-secret");
        properties.setBucket("private-bucket");
        properties.setDownloadDomain("https://private.example");
        properties.setUploadUrl("https://upload.example");
        var hair = new HairstyleCatalogService();
        var outfits = new OutfitInspirationCatalogService();
        var studio = new StudioCatalogService("v1", "v2", "v3");
        var assets =
                new PlatformCatalogAssetService(
                        hair, outfits, studio, new QiniuObjectStorage(properties), properties);
        var manager = mock(PlatformTransactionManager.class);
        var savedHair =
                new HairstyleFavoriteService(hair, mock(HairstyleFavoriteMapper.class), manager);
        var savedOutfits =
                new OutfitInspirationFavoriteService(
                        outfits, mock(OutfitInspirationFavoriteMapper.class), manager);
        var json = new JsonMapper();
        var favorites = mock(CatalogFavoriteMapper.class);
        var catalogs =
                new CatalogService(
                        savedHair,
                        savedOutfits,
                        studio,
                        assets,
                        favorites,
                        mock(UserMapper.class),
                        json,
                        manager);
        var mvc =
                MockMvcBuilders.standaloneSetup(
                                new HairstyleController(hair, savedHair, assets),
                                new OutfitInspirationController(outfits, savedOutfits, assets),
                                new CatalogController(
                                        catalogs, mock(RecommendedCatalogService.class)),
                                new CatalogFavoriteController(catalogs))
                        .build();
        var account = new AccountDto("7", "user", null);
        for (String path :
                List.of(
                        "hairstyles",
                        "outfit-inspirations",
                        "catalogs/HAIR",
                        "catalogs/OUTFIT",
                        "catalogs/SCENE",
                        "catalogs/POSE",
                        "catalogs/TEMPLATE")) {
            var result =
                    mvc.perform(
                                    get("/api/" + path)
                                            .param("pageSize", "1")
                                            .requestAttr(AuthGuardFilter.ACCOUNT, account))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.data.items[0].thumbnail.url").isString())
                            .andReturn();
            var page = json.readTree(result.getResponse().getContentAsByteArray()).get("data");
            assertThat(page.get("items").size()).isOne();
            assertThat(page.get("total").longValue()).isGreaterThan(1);
            var row = page.get("items").get(0);
            var cover = row.has("images") ? row.get("images").get(0) : row.get("image");
            String source = cover.get("url").asString();
            assertThat(source).startsWith("/api/").doesNotContain("?");
            var thumb = row.get("thumbnail");
            String url = thumb.get("url").asString();
            assertThat(url)
                    .startsWith("https://private.example/platform-catalog/")
                    .contains(
                            source.substring(source.lastIndexOf('/'))
                                    + "?imageView2/2/w/480/h/640/q/80/format/webp&e=");
            int expiry = url.indexOf("&e=");
            long deadline = Long.parseLong(url.substring(expiry + 3, url.indexOf("&token=")));
            String expected =
                    Auth.create("test-access", "test-secret")
                            .privateDownloadUrlWithDeadline(url.substring(0, expiry), deadline);
            assertThat(url).isEqualTo(expected);
            assertThat(Instant.parse(thumb.get("expiresAt").asString())).isAfter(Instant.now());
            String key = row.has("key") ? row.get("key").asString() : row.get("id").asString();
            mvc.perform(
                            get("/api/" + path + "/" + key)
                                    .requestAttr(AuthGuardFilter.ACCOUNT, account))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.thumbnail").doesNotExist());
        }

        var favorite = new CatalogFavoriteRow();
        favorite.setCatalogKey("CAFE");
        favorite.setCreatedAt(LocalDateTime.of(2026, 12, 17, 0, 0));
        when(favorites.page(any(), eq(20), eq(0L))).thenReturn(List.of(favorite));
        when(favorites.count(any())).thenReturn(1L);
        mvc.perform(
                        get("/api/catalog-favorites")
                                .param("kind", "SCENE")
                                .requestAttr(AuthGuardFilter.ACCOUNT, account))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].favorited").value(true))
                .andExpect(jsonPath("$.data.items[0].thumbnail.url").isString());
    }
}
