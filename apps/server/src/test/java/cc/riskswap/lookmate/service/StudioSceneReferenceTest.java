package cc.riskswap.lookmate.service;

import static cc.riskswap.lookmate.service.GenerationService.map;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import cc.riskswap.lookmate.dao.entity.FileAssetRow;
import cc.riskswap.lookmate.dao.mapper.StudioPreviewMapper;
import cc.riskswap.lookmate.integration.ai.GenerationFailure;
import cc.riskswap.lookmate.integration.ai.GenerationGateway;
import cc.riskswap.lookmate.integration.storage.ObjectStorage;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import tools.jackson.databind.json.JsonMapper;

class StudioSceneReferenceTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final StudioCatalogService legacy = new StudioCatalogService("v1");
    private final StudioCatalogService.Image image = legacy.detail("SCENE", "CAFE").image();
    private final byte[] photo = legacy.asset("SCENE", "v1", image.filename());
    private final StudioCatalogService.Image poseImage = legacy.detail("POSE", "SIT").image();
    private final byte[] posePhoto = legacy.asset("POSE", "v1", poseImage.filename());
    private final Map<String, Object> config =
            new HashMap<>(
                    Map.of(
                            "maxInputBytes",
                            photo.length + 100,
                            "planningMaxImages",
                            2,
                            "imageMaxImages",
                            2,
                            "timeoutSeconds",
                            10));
    private final Map<String, Object> plan =
            Map.of("participants", List.of(Map.of("roleKey", "p1", "dressIds", List.of())));

    // Reuse known PNG bytes in a private, in-memory test manifest only.
    private StudioCatalogService catalog(boolean active, StudioCatalogService.Image picture) {
        var item =
                new StudioCatalogService.Item(
                        "SCENE",
                        "CAFE",
                        "v2",
                        active,
                        "窗边",
                        "DINING",
                        List.of(1, 2, 3, 4),
                        List.of(),
                        Map.of("scene", "窗边木椅"),
                        picture);
        var pose =
                new StudioCatalogService.Item(
                        "POSE",
                        "SIT",
                        "v3",
                        active,
                        "坐姿",
                        "SEATED",
                        List.of(1),
                        List.of(new StudioCatalogService.Role("p1", "坐在椅上")),
                        Map.of(
                                "pose",
                                "靠椅背坐着",
                                "source",
                                picture == null ? "TEXT" : "AI",
                                "styles",
                                "RELAXED",
                                "sceneCategories",
                                "DINING"),
                        picture == null ? null : poseImage);
        byte[] manifest = json.writeValueAsBytes(List.of(item));
        byte[] poses = json.writeValueAsBytes(List.of(pose));
        return new StudioCatalogService(
                "v1",
                "v2",
                "v3",
                path ->
                        new ByteArrayResource(
                                switch (path) {
                                    case "v2/catalog.json" -> manifest;
                                    case "v3/catalog.json" -> poses;
                                    default -> path.startsWith("v3/") ? posePhoto : photo;
                                }));
    }

    private Map<String, Object> snapshot(StudioCatalogService catalog, String version) {
        return snapshot(catalog, version, false);
    }

    private Map<String, Object> snapshot(
            StudioCatalogService catalog, String version, boolean pose) {
        var frame = new LinkedHashMap<String, Object>();
        if (pose)
            frame.put(
                    "pose",
                    Map.of(
                            "mode",
                            "CATALOG",
                            "key",
                            "SIT",
                            "version",
                            "v1".equals(version) ? "v1" : "v3"));
        frame.put("scene", Map.of("mode", "CATALOG", "key", "CAFE", "version", version));
        var actor = Map.of("roleKey", "p1", "personId", "8");
        Map<String, Object> input =
                Map.of("kind", "STUDIO", "frame", frame, "participants", List.of(actor));
        var presets =
                new StudioPresetService(catalog, new GenerationService(null, null, null, json));
        var sources = presets.expand(input, new ArrayList<>());
        assertThat(map(frame.get("scene"))).containsEntry("mode", "TEXT");
        var member =
                Map.of(
                        "roleKey",
                        "p1",
                        "person",
                        Map.of("id", "8"),
                        "photos",
                        List.of(Map.of("fileId", "22", "angle", "PORTRAIT")));
        return Map.of(
                "schemaVersion",
                4,
                "participants",
                List.of(member),
                "input",
                input,
                "catalogSources",
                sources);
    }

    private StudioEngine engine(StudioCatalogService catalog) {
        var file = new FileAssetRow();
        file.setId(22L);
        file.setScope("PERSON_PHOTO");
        file.setStatus("READY");
        file.setPersonId(8L);
        file.setSizeBytes(100L);
        file.setMimeType("image/jpeg");
        var files = mock(StudioPreviewMapper.class);
        when(files.files(1L, Set.of(22L))).thenReturn(List.of(file));
        return new StudioEngine(
                files,
                mock(ObjectStorage.class),
                null,
                json,
                new HairstyleCatalogService(),
                new OutfitInspirationCatalogService(),
                catalog);
    }

    @Test
    void acceptedPhotoSurvivesArchivalAndIsCheckedInBothStages() {
        var snapshot = snapshot(catalog(true, image), "v2");
        var source = map(map(snapshot.get("catalogSources")).get("scene"));
        assertThat(source)
                .containsEntry("referenceBytes", image.sizeBytes())
                .containsEntry("imageSha256", image.sha256());
        var engine = engine(catalog(false, image));
        for (var images :
                List.of(
                        engine.images(1L, snapshot, config, null),
                        engine.images(1L, snapshot, config, plan))) {
            assertThat(images)
                    .extracting(GenerationGateway.Image::getImageId)
                    .containsExactly("person:p1:PORTRAIT:1", "catalog-scene uses=SCENE");
            assertThat(images.getLast().getBytes()).isEqualTo(photo);
        }
        source.put("imageSha256", "0".repeat(64));
        assertThatThrownBy(() -> engine.images(1L, snapshot, config, null))
                .isInstanceOf(GenerationFailure.class)
                .hasMessage("INPUT_FILE_UNAVAILABLE");
        source.put("imageSha256", image.sha256());
        photo[0] ^= 1;
        assertThatThrownBy(() -> engine.images(1L, snapshot, config, plan))
                .isInstanceOf(GenerationFailure.class)
                .hasMessage("INPUT_FILE_UNAVAILABLE");
    }

    @Test
    void bothStagesCountPhotoSizeAndSlots() {
        var catalog = catalog(true, image);
        var snapshot = snapshot(catalog, "v2");
        var engine = engine(catalog);
        config.put("maxInputBytes", photo.length + 99);
        assertThatThrownBy(() -> engine.images(1L, snapshot, config, null))
                .hasMessage("INPUT_BUDGET_EXCEEDED");
        config.put("maxInputBytes", photo.length + 100);
        config.put("imageMaxImages", 1);
        assertThatThrownBy(() -> engine.images(1L, snapshot, config, plan))
                .hasMessage("INPUT_BUDGET_EXCEEDED");
    }

    @Test
    void poseAndSceneRemainIndependentOnBothStagesAndWhenAShotIsRetried() {
        var catalog = catalog(true, image);
        var snapshot = snapshot(catalog, "v2", true);
        var source = map(map(snapshot.get("catalogSources")).get("pose"));
        assertThat(source)
                .containsEntry("referenceBytes", poseImage.sizeBytes())
                .containsEntry("imageSha256", poseImage.sha256());
        assertThat(catalog.previewObjectKey("POSE", "v3", poseImage.filename()))
                .contains("/v3/" + poseImage.sha256() + "/");
        var engine = engine(catalog(false, image));
        config.put("planningMaxImages", 3);
        config.put("imageMaxImages", 3);
        config.put("maxInputBytes", photo.length + posePhoto.length + 99);
        assertThatThrownBy(() -> engine.images(1L, snapshot, config, null))
                .hasMessage("INPUT_BUDGET_EXCEEDED");
        config.put("maxInputBytes", photo.length + posePhoto.length + 100);
        for (var images :
                List.of(
                        engine.images(1L, snapshot, config, null),
                        engine.images(1L, snapshot, config, plan))) {
            assertThat(images)
                    .extracting(GenerationGateway.Image::getImageId)
                    .containsExactly(
                            "person:p1:PORTRAIT:1",
                            "catalog-scene uses=SCENE",
                            "catalog-pose uses=POSE");
            assertThat(images.get(1).getBytes()).isEqualTo(photo);
            assertThat(images.getLast().getBytes()).isEqualTo(posePhoto);
        }
        config.put("imageMaxImages", 2);
        assertThatThrownBy(() -> engine.images(1L, snapshot, config, plan))
                .hasMessage("INPUT_BUDGET_EXCEEDED");
        var later = new HashMap<>(plan);
        later.put("originalPosition", 2);
        assertThat(engine.images(1L, snapshot, config, later))
                .extracting(GenerationGateway.Image::getImageId)
                .containsExactly("person:p1:PORTRAIT:1", "catalog-scene uses=SCENE");
        source.put("referenceBytes", poseImage.sizeBytes() + 1);
        assertThatThrownBy(() -> engine.images(1L, snapshot, config, null))
                .hasMessage("INPUT_FILE_UNAVAILABLE");
        source.put("referenceBytes", poseImage.sizeBytes());
        posePhoto[0] ^= 1;
        assertThatThrownBy(() -> engine.images(1L, snapshot, config, plan))
                .hasMessage("INPUT_FILE_UNAVAILABLE");
    }

    @Test
    void textOnlyAndLegacySelectionsNeverAttachAReferenceEvenWhenANewPhotoExists() {
        var engine = engine(catalog(true, image));
        for (var snapshot :
                List.of(snapshot(catalog(true, null), "v2", true), snapshot(legacy, "v1", true))) {
            for (var field : List.of("scene", "pose"))
                assertThat(map(map(snapshot.get("catalogSources")).get(field)))
                        .doesNotContainKey("referenceBytes");
            assertThat(engine.images(1L, snapshot, config, null)).hasSize(1);
            assertThat(engine.images(1L, snapshot, config, plan)).hasSize(1);
        }
    }
}
