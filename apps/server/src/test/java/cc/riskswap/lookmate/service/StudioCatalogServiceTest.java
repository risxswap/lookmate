package cc.riskswap.lookmate.service;

import static org.assertj.core.api.Assertions.*;

import cc.riskswap.lookmate.common.exception.ApiException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import tools.jackson.databind.json.JsonMapper;

class StudioCatalogServiceTest {
    private final StudioCatalogService service = new StudioCatalogService("v1");

    @Test
    void multiSelectValidatesAllTokensAndFiltersBeforePagination() {
        var catalog = new StudioCatalogService("v1", "v2");
        var counts = CatalogSelections.participants("2,4,2");
        assertThat(counts).containsExactly(2, 4);
        var page = catalog.listFiltered("SCENE", "LANDMARK,HIKING", counts, null, null, 2, 1);
        assertThat(page.getTotal()).isEqualTo(30);
        assertThat(page.getItems()).hasSize(1);
        expect(400, () -> CatalogSelections.participants("1,"));
        expect(400, () -> CatalogSelections.participants("2,5"));
        expect(400, () -> catalog.listFiltered("SCENE", "HIKING,!", counts, null, null, 1, 20));
    }

    @Test
    void sceneUpgradeRetainsLegacyKeysWithoutChangingPosesOrTemplates() {
        var catalog = new StudioCatalogService("v1", "v2");
        var page = catalog.list("SCENE", null, 4, 2, 100);
        assertThat(page.getTotal()).isEqualTo(150);
        assertThat(page.getItems()).hasSize(50);
        assertThat(catalog.list("SCENE", "HIKING", 1, 1, 20).getTotal()).isEqualTo(12);
        assertThat(catalog.list("SCENE", "LANDMARK", 2, 1, 20).getTotal()).isEqualTo(18);
        for (String key : List.of("CAFE", "STREET", "BEACH", "PARK")) {
            assertThat(catalog.select("SCENE", key, "v2").presets().get("scene")).isNotBlank();
            expect(409, () -> catalog.select("SCENE", key, "v1"));
        }
        assertThat(catalog.detail("POSE", "SIT").version()).isEqualTo("v1");
        assertThat(catalog.detail("TEMPLATE", "SUNSET_PAIR").version()).isEqualTo("v1");
        expect(404, () -> catalog.previewObjectKey("SCENE", "v1", "CAFE.png"));
        var mountain = catalog.select("SCENE", "WUGONG", "v2");
        assertThat(catalog.previewObjectKey("SCENE", "v2", mountain.image().filename()))
                .contains("/v2/" + mountain.image().sha256() + "/");
    }

    @Test
    void poseVersionFiltersAndRanksBeforePaginationWithoutChangingHistoricalAssets() {
        var catalog = new StudioCatalogService("v1", "v2", "v3");
        var mountain = catalog.select("SCENE", "WUGONG", "v2");
        var all = catalog.matching("POSE", null, 2);
        var first = catalog.list("POSE", null, 2, null, mountain, 1, 2);
        assertThat(first.getTotal()).isEqualTo(all.size());
        assertThat(first.getItems())
                .extracting(StudioCatalogService.Item::key)
                .containsExactly("RIDGE_PAIR", "PEAK_PAIR");
        assertThat(catalog.list("POSE", null, 2, null, mountain, 2, 2).getItems().getFirst().key())
                .isEqualTo("REACH_BACK");
        var ordered = catalog.list("POSE", null, 2, null, mountain, 1, 100).getItems();
        assertThat(ordered).containsExactlyInAnyOrderElementsOf(all);
        assertThat(ordered).extracting(item -> item.sceneRank(mountain)).isSorted();
        assertThat(catalog.list("POSE", "HIKING", 2, "RELAXED", mountain, 1, 1).getItems())
                .containsExactly(catalog.select("POSE", "RIDGE_PAIR", "v3"));
        assertThat(catalog.list("POSE", null, 2, "RELAXED", null, 1, 100).getItems())
                .containsExactlyElementsOf(
                        all.stream()
                                .filter(
                                        item ->
                                                List.of(item.presets().get("styles").split(","))
                                                        .contains("RELAXED"))
                                .toList());
        expect(400, () -> catalog.list("POSE", null, 2, "RELAX", mountain, 1, 2));
        expect(409, () -> catalog.select("POSE", "STAND", "v1"));
        expect(409, () -> catalog.select("POSE", "MISSING", "v3"));
        expect(404, () -> catalog.previewObjectKey("POSE", "v1", "STAND.png"));
        var legacy = service.detail("POSE", "STAND");
        assertThat(catalog.reference(legacy)).isEqualTo(service.reference(legacy));
        assertThat(catalog.detail("TEMPLATE", "SUNSET_PAIR").version()).isEqualTo("v1");
    }

    @Test
    void explicitNullIsValidOnlyForNewTextScenes() {
        for (var version : List.of("v1", "v2")) {
            var manifest =
                    """
                    [{"kind":"SCENE","key":"RIDGE","version":"%s","active":true,"name":"山脊","category":"HIKING","participants":[1,2,3,4],"roles":[],"presets":{"scene":"远山与草坡"},"image":null}]
                    """
                            .formatted(version);
            var service =
                    new StudioCatalogService(
                            version,
                            file ->
                                    new ByteArrayResource(
                                            manifest.getBytes(
                                                    java.nio.charset.StandardCharsets.UTF_8)));
            if ("v1".equals(version)) {
                expect(503, () -> service.detail("SCENE", "RIDGE"));
                continue;
            }
            var scene = service.select("SCENE", "RIDGE", version);
            assertThat(scene.image()).isNull();
            assertThat(service.list("SCENE", "HIKING", 4, 1, 10).getItems()).containsExactly(scene);
            expect(404, () -> service.asset("SCENE", version, "RIDGE.png"));
            expect(404, () -> service.previewObjectKey("SCENE", version, "RIDGE.png"));
            expect(409, () -> service.reference(scene));
        }
    }

    @Test
    void listFiltersAndPaginatesBeforeReturningTheRequestedPage() {
        var result = service.list("SCENE", "OUTDOOR", 4, 2, 1);
        assertThat(result.getItems())
                .extracting(StudioCatalogService.Item::key)
                .containsExactly("BEACH");
        assertThat(result.getTotal()).isEqualTo(3L);
        assertThat(service.list("POSE", null, 4, 1, 20).getItems()).isEmpty();
        assertThat(service.list("POSE", null, 1, Integer.MAX_VALUE, 100).getItems()).isEmpty();
        assertThat(service.select("POSE", "WALK", "v1").roles())
                .extracting(StudioCatalogService.Role::key)
                .containsExactly("p1");
        expect(400, () -> service.list("SCENE", null, 1, 1, 101));
        expect(400, () -> service.list("UNKNOWN", null, 1, 1, 10));
        expect(400, () -> service.list("SCENE", null, 0, 1, 10));
        expect(404, () -> service.detail("POSE", "CAFE"));
        expect(404, () -> service.asset("POSE", "v1", "../CAFE.png"));
        expect(404, () -> service.asset("POSE", "../v1", "WALK.png"));
        expect(409, () -> service.select("POSE", "WALK", "v2"));
    }

    @ParameterizedTest
    @CsvSource({"TURN_STEP, MOVING, 1", "BACK_TO_BACK, STANDING, 2", "STEPS_TRIO, SEATED, 3"})
    void poseSamplesMatchTheirGroupSizeAndRoleOrder(String key, String category, int participants) {
        var item = service.select("POSE", key, "v1");
        assertThat(service.list("POSE", category, participants, 1, 20).getItems()).contains(item);
        assertThat(item.participants()).containsExactly(participants);
        assertThat(item.roles())
                .extracting(StudioCatalogService.Role::key)
                .containsExactlyElementsOf(List.of("p1", "p2", "p3").subList(0, participants));
        assertThat(item.roles())
                .extracting(StudioCatalogService.Role::label)
                .doesNotHaveDuplicates();
        assertThat(item.presets()).containsOnlyKeys("pose");
        assertThat(service.reference(item)).hasSize(Math.toIntExact(item.image().sizeBytes()));
    }

    @ParameterizedTest
    @CsvSource({
        "WINDOW_SOLO, 窗边日光, INDOOR, 1",
        "SUNSET_PAIR, 海边日落, OUTDOOR, 2",
        "PARK_TRIO, 林间合影, OUTDOOR, 3"
    })
    void templateSamplesExposeOriginalRolesPresetsAndVerifiedPhotos(
            String key, String name, String category, int participants) {
        var item = service.select("TEMPLATE", key, "v1");
        assertThat(service.list("TEMPLATE", category, participants, 1, 20).getItems())
                .contains(item);
        assertThat(item.name()).isEqualTo(name);
        assertThat(item.participants()).containsExactly(participants);
        assertThat(item.roles())
                .extracting(StudioCatalogService.Role::key)
                .containsExactlyElementsOf(List.of("p1", "p2", "p3").subList(0, participants));
        assertThat(item.roles())
                .extracting(StudioCatalogService.Role::label)
                .doesNotHaveDuplicates();
        assertThat(item.presets())
                .containsOnlyKeys("scene", "pose", "hair", "clothing", "composition", "light")
                .containsEntry("composition", "FULL_BODY");
        assertThat(item.roleDescriptions("hair")).hasSize(participants);
        assertThat(item.roleDescriptions("clothing")).hasSize(participants);
        var image = item.image();
        assertThat(service.previewObjectKey("TEMPLATE", "v1", image.filename()))
                .isEqualTo(
                        "platform-catalog/studio-catalog/v1/"
                                + image.sha256()
                                + "/"
                                + image.filename());
        assertThat(service.reference(item)).hasSize(Math.toIntExact(image.sizeBytes()));
    }

    @Test
    void inactiveTemplatesRetainCheckedBytesButCannotBeBrowsedSignedOrSelected(@TempDir Path dir)
            throws Exception {
        var image = service.detail("SCENE", "CAFE").image();
        var bytes = service.asset("SCENE", "v1", image.filename());
        var roles =
                List.of(
                        new StudioCatalogService.Role("left", "窗边坐着的人"),
                        new StudioCatalogService.Role("right", "旁边站着的人"));
        var entry =
                new StudioCatalogService.Item(
                        "TEMPLATE",
                        "pair",
                        "v3",
                        false,
                        "双人写真",
                        "PORTRAIT",
                        List.of(2),
                        roles,
                        Map.of(
                                "scene",
                                "咖啡馆",
                                "pose",
                                "一坐一站",
                                "hair",
                                "保留发型",
                                "clothing",
                                "休闲服",
                                "composition",
                                "PORTRAIT",
                                "light",
                                "自然光"),
                        image);
        var root = Files.createDirectory(dir.resolve("v3"));
        var manifest = root.resolve("catalog.json");
        var photo = root.resolve(image.filename());
        var json = JsonMapper.builder().build();
        Files.write(manifest, json.writeValueAsBytes(List.of(entry)));
        var catalog =
                new StudioCatalogService("v3", file -> new FileSystemResource(dir.resolve(file)));
        expect(503, () -> catalog.detail("TEMPLATE", "pair"));
        Files.write(photo, bytes);
        // Active multi-person templates must have a separate clause for each role.
        Files.writeString(
                manifest, json.writeValueAsString(List.of(entry)).replace("false", "true"));
        expect(503, () -> catalog.detail("TEMPLATE", "pair"));
        Files.write(manifest, json.writeValueAsBytes(List.of(entry, entry)));
        expect(503, () -> catalog.detail("TEMPLATE", "pair"));
        Files.write(manifest, json.writeValueAsBytes(List.of(entry)));
        assertThat(catalog.list("TEMPLATE", null, 2, 1, 20).getItems()).isEmpty();
        expect(404, () -> catalog.detail("TEMPLATE", "pair"));
        expect(404, () -> catalog.previewObjectKey("TEMPLATE", "v3", image.filename()));
        expect(409, () -> catalog.select("TEMPLATE", "pair", "v3"));
        assertThat(catalog.asset("TEMPLATE", "v3", image.filename())).isEqualTo(bytes);
        var accepted =
                new StudioCatalogService.Item(
                        entry.kind(),
                        entry.key(),
                        entry.version(),
                        true,
                        entry.name(),
                        entry.category(),
                        entry.participants(),
                        entry.roles(),
                        entry.presets(),
                        image);
        assertThat(catalog.reference(accepted)).isEqualTo(bytes);
        var stale =
                new StudioCatalogService.Item(
                        entry.kind(),
                        entry.key(),
                        entry.version(),
                        true,
                        entry.name(),
                        entry.category(),
                        entry.participants(),
                        entry.roles(),
                        entry.presets(),
                        service.detail("SCENE", "STREET").image());
        expect(409, () -> catalog.reference(stale));
        bytes[0] ^= 1;
        Files.write(photo, bytes);
        expect(503, () -> catalog.asset("TEMPLATE", "v3", image.filename()));
    }

    private static void expect(
            int status, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(status));
    }
}
