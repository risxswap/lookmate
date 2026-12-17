package cc.riskswap.lookmate.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.dto.PageDto;
import cc.riskswap.lookmate.config.AssetProperties;
import cc.riskswap.lookmate.integration.storage.ObjectStorage;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PlatformCatalogAssetServiceTest {
    private final HairstyleCatalogService hairstyles = new HairstyleCatalogService();
    private final OutfitInspirationCatalogService inspirations =
            mock(OutfitInspirationCatalogService.class);
    private final ObjectStorage storage = mock(ObjectStorage.class);
    private final AssetProperties properties = new AssetProperties();
    private final PlatformCatalogAssetService assets =
            new PlatformCatalogAssetService(
                    hairstyles, inspirations, new StudioCatalogService("v1"), storage, properties);

    @Test
    void missingOrWrongArtworkDoesNotAffectTheRestOfThePage() {
        var rows =
                List.<Map<String, Object>>of(
                        Map.of("version", "v1"),
                        Map.of(
                                "version",
                                "v1",
                                "image",
                                Map.of("url", "/api/catalogs/POSE/assets/v1/STAND.png")),
                        Map.of(
                                "version",
                                "v1",
                                "image",
                                Map.of("url", "/api/catalogs/SCENE/assets/v1/STAND.png")),
                        Map.of(
                                "version",
                                "v1",
                                "image",
                                Map.of("url", "/api/catalogs/SCENE/assets/v1/CAFE.png")));
        when(storage.available()).thenReturn(true);
        when(storage.bucket()).thenReturn("private");
        when(storage.imageUrl(
                        eq("private"), endsWith("/CAFE.png"), eq(300L), eq(480), eq(640), eq(80)))
                .thenReturn("https://private.example/scene");
        var result = assets.withThumbnails("SCENE", new PageDto<>(rows, 2, 4, 8L));
        assertThat(result.getPage()).isEqualTo(2);
        assertThat(result.getPageSize()).isEqualTo(4);
        assertThat(result.getTotal()).isEqualTo(8L);
        assertThat(result.getItems().subList(0, 3)).isEqualTo(rows.subList(0, 3));
        assertThat(result.getItems().getLast()).containsKey("thumbnail");
        assertThat(rows.getLast()).doesNotContainKey("thumbnail");
        verify(storage, times(1)).imageUrl(any(), any(), anyLong(), anyInt(), anyInt(), anyInt());
    }

    @Test
    void unavailableStorageSkipsArtworkLoadingAndSigningForLists() {
        var row =
                Map.<String, Object>of(
                        "version",
                        "v1",
                        "image",
                        Map.of("url", "/api/outfit-inspirations/assets/v1/outfit.png"));
        var page = new PageDto<>(List.of(row), 1, 1, 1L);
        assertThat(assets.withThumbnails("OUTFIT", page)).isSameAs(page);
        when(storage.available()).thenReturn(true);
        properties.setMaintenance(true);
        assertThat(assets.withThumbnails("OUTFIT", page)).isSameAs(page);
        verifyNoInteractions(inspirations);
        verify(storage, never()).imageUrl(any(), any(), anyLong(), anyInt(), anyInt(), anyInt());
    }

    @Test
    void registeredHairUsesImmutableObjectAndRequestedImageSize() throws Exception {
        when(storage.available()).thenReturn(true);
        when(storage.bucket()).thenReturn("private");
        var original = hairstyles.asset("v1", "textured-crop-front.png");
        var hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(original));
        var key = "platform-catalog/hairstyles/v1/" + hash + "/textured-crop-front.png";
        when(storage.imageUrl("private", key, 300, 480, 640, 80))
                .thenReturn("https://private.example/thumb");
        var thumbnail = assets.access("hairstyles", "v1", "textured-crop-front.png", "THUMBNAIL");
        assertThat(thumbnail.get("url")).isEqualTo("https://private.example/thumb");
        assertThat((Instant) thumbnail.get("expiresAt"))
                .isBetween(Instant.now().plusSeconds(295), Instant.now().plusSeconds(305));
        when(storage.imageUrl("private", key, 300, 1280, 1280, 85))
                .thenReturn("https://private.example/display");
        assertThat(
                        assets.access("hairstyles", "v1", "textured-crop-front.png", "DISPLAY")
                                .get("url"))
                .isEqualTo("https://private.example/display");
        assertThat(hairstyles.asset("v1", "textured-crop-front.png")).isEqualTo(original);
    }

    @Test
    void invalidVariantsAndUnknownResourcesAreRejectedBeforeSigning() {
        for (String variant : new String[] {null, "", "ORIGINAL", "invalid"}) {
            assertThatThrownBy(
                            () ->
                                    assets.access(
                                            "hairstyles", "v1", "textured-crop-front.png", variant))
                    .isInstanceOfSatisfying(
                            ApiException.class,
                            error -> assertThat(error.getStatus()).isEqualTo(400));
        }
        assertThatThrownBy(() -> assets.access("hairstyles", "v1", "missing.png", "THUMBNAIL"))
                .isInstanceOfSatisfying(
                        ApiException.class, error -> assertThat(error.getStatus()).isEqualTo(404));
        assertThatThrownBy(
                        () ->
                                assets.access(
                                        "hairstyles",
                                        "../v1",
                                        "textured-crop-front.png",
                                        "THUMBNAIL"))
                .isInstanceOfSatisfying(
                        ApiException.class, error -> assertThat(error.getStatus()).isEqualTo(404));
        verifyNoInteractions(storage);
    }

    @Test
    void unavailableStorageAndMaintenanceFailWithoutSigning() {
        assertThatThrownBy(
                        () ->
                                assets.access(
                                        "hairstyles", "v1", "textured-crop-front.png", "THUMBNAIL"))
                .isInstanceOfSatisfying(
                        ApiException.class, error -> assertThat(error.getStatus()).isEqualTo(503));
        when(storage.available()).thenReturn(true);
        properties.setMaintenance(true);
        assertThatThrownBy(
                        () ->
                                assets.access(
                                        "hairstyles", "v1", "textured-crop-front.png", "THUMBNAIL"))
                .isInstanceOfSatisfying(
                        ApiException.class, error -> assertThat(error.getStatus()).isEqualTo(503));
        verify(storage, never()).imageUrl(any(), any(), anyLong(), anyInt(), anyInt(), anyInt());
    }

    @Test
    void outfitAccessUsesTheSameObjectKeyAndClampsExpiration() {
        when(inspirations.asset("v1", "outfit.png")).thenReturn(new byte[] {1, 2, 3});
        when(storage.available()).thenReturn(true);
        when(storage.bucket()).thenReturn("private");
        properties.setAccessSeconds(5000);
        when(storage.imageUrl(
                        eq("private"),
                        startsWith("platform-catalog/outfit-inspirations/v1/"),
                        eq(900L),
                        eq(480),
                        eq(640),
                        eq(80)))
                .thenReturn("https://private.example/outfit");
        assertThat(assets.access("outfit-inspirations", "v1", "outfit.png", "THUMBNAIL").get("url"))
                .isEqualTo("https://private.example/outfit");
    }

    @Test
    void studioAssetsAreBoundToTheirKindBeforeSigning() {
        String filename = "CAFE.png";
        when(storage.available()).thenReturn(true);
        when(storage.bucket()).thenReturn("private");
        var image = new StudioCatalogService("v1").detail("SCENE", "CAFE").image();
        String key = "platform-catalog/studio-catalog/v1/" + image.sha256() + "/" + filename;
        when(storage.imageUrl("private", key, 300, 480, 640, 80))
                .thenReturn("https://private.example/scene");
        assertThat(assets.access("SCENE", "v1", filename, "THUMBNAIL").get("url"))
                .isEqualTo("https://private.example/scene");
        assertThatThrownBy(() -> assets.access("POSE", "v1", filename, "THUMBNAIL"))
                .isInstanceOfSatisfying(
                        ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(404));
        verify(storage, times(1)).imageUrl(any(), any(), anyLong(), anyInt(), anyInt(), anyInt());
    }
}
