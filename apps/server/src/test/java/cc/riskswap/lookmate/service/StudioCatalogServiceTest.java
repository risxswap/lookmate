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
import org.springframework.core.io.FileSystemResource;
import tools.jackson.databind.json.JsonMapper;

class StudioCatalogServiceTest {
    private final StudioCatalogService service = new StudioCatalogService("v1");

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
