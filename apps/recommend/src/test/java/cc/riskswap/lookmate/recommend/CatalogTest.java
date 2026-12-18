package cc.riskswap.lookmate.recommend;

import static org.assertj.core.api.Assertions.*;

import cc.riskswap.lookmate.recommend.service.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CatalogTest {
    final List<Material> catalog = CatalogReader.read(Path.of("../server/src/main/resources"));

    CatalogTest() throws IOException {}

    @Test
    void importEveryEntryWithoutCopyingImages() {
        assertThat(
                        catalog.stream()
                                .collect(
                                        Collectors.groupingBy(
                                                Material::kind, Collectors.counting())))
                .isEqualTo(
                        Map.of(
                                "HAIR",
                                48L,
                                "OUTFIT",
                                24L,
                                "POSE",
                                220L,
                                "SCENE",
                                150L,
                                "TEMPLATE",
                                3L));
        assertThat(catalog).extracting(Material::ref).doesNotHaveDuplicates();
        assertThat(catalog).allMatch(x -> !x.channels().isEmpty());
        assertThat(
                        catalog.stream()
                                .filter(
                                        m ->
                                                "POSE".equals(m.kind())
                                                        && m.participants().equals(List.of(2))
                                                        && Objects.equals(
                                                                m.tiers().get("WUGONG"), 0)))
                .hasSize(3);
    }

    @Test
    void allChannelsHaveDistinctBoundedChoicesForEverySize() {
        for (var c : Channel.values()) {
            var ranked = Selection.rank(catalog, List.of(c), List.of());
            assertThat(ranked).hasSize(445).extracting(Selection::item).doesNotHaveDuplicates();
            for (var rows :
                    ranked.stream()
                            .collect(
                                    Collectors.groupingBy(
                                            row -> row.item().kind() + row.item().participants()))
                            .values()) {
                long count = rows.stream().filter(Selection::featured).count();
                assertThat(count).isBetween(Math.min(6L, rows.size()), 24L);
                if (rows.stream().anyMatch(r -> r.item().channels().contains(c))) {
                    assertThat(rows.getFirst().item().channels()).contains(c);
                }
            }
        }
    }

    @Test
    void personalizedDiscoveryMixesInterestsAndAllowsReusingHistory() {
        var ranked = Selection.rank(catalog, List.of(Channel.HIKING), List.of());
        var primary =
                ranked.stream()
                        .filter(r -> r.item().kind().equals("SCENE") && r.featured())
                        .toList();
        assertThat(primary.subList(0, 5))
                .allMatch(r -> r.item().channels().contains(Channel.HIKING));
        assertThat(primary.get(5).item().channels())
                .doesNotContain(Channel.HIKING)
                .containsAnyOf(Channel.NATURE, Channel.TRAVEL, Channel.SPORT);
        var recent = primary.getFirst().item().ref();
        var next = Selection.rank(catalog, List.of(Channel.HIKING), List.of(recent));
        assertThat(next.getFirst().item().ref()).isNotEqualTo(recent);
        assertThat(next).extracting(r -> r.item().ref()).containsOnlyOnce(recent);
        assertThat(Selection.rank(catalog, List.of(), List.of(recent)).getFirst().item().channels())
                .contains(Channel.HIKING);
        assertThat(Selection.rank(catalog, List.of(), List.of()))
                .isEqualTo(
                        Selection.rank(
                                catalog, List.of(), List.of(new Material.Ref("POSE", "MISSING"))));
    }

    @Test
    void changeTemplateOrderAcrossParticipantsAndSpreadColdStart() {
        for (var channel : List.of(Channel.COAST, Channel.DAILY, Channel.NATURE)) {
            var templates =
                    Selection.rank(catalog, List.of(channel), List.of()).stream()
                            .filter(x -> x.item().kind().equals("TEMPLATE") && x.featured())
                            .toList();
            assertThat(templates).hasSize(3);
            assertThat(templates.getFirst().item().channels()).contains(channel);
        }
        var selections = Selection.rank(catalog, List.of(), List.of());
        assertThat(
                        selections.stream()
                                .map(Selection::item)
                                .filter(m -> m.kind().equals("HAIR"))
                                .limit(6)
                                .map(Material::category)
                                .distinct())
                .hasSizeGreaterThan(1);
        assertThat(
                        selections.stream()
                                .map(Selection::item)
                                .filter(m -> m.kind().equals("OUTFIT"))
                                .limit(6)
                                .map(Material::styles)
                                .distinct())
                .hasSizeGreaterThan(2);
        assertThat(
                        Selection.rank(
                                selections.stream().map(Selection::item).toList(),
                                List.of(),
                                List.of()))
                .isEqualTo(selections);
    }

    @Test
    void rejectStaleReferencesOrInvalidParticipants(@TempDir Path dir) throws IOException {
        Path poses = dir.resolve("studio-catalog/v3/catalog.json");
        Path scenes = dir.resolve("studio-catalog/v2/catalog.json");
        Files.createDirectories(poses.getParent());
        Files.createDirectories(scenes.getParent());
        String scene =
                """
            [{"key":"PATH","kind":"SCENE","version":"v2","category":"HIKING","participants":[1,1]}]
            """;
        Files.writeString(scenes, scene);
        assertThatThrownBy(() -> CatalogReader.read(dir))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("PATH");
        Files.writeString(scenes, scene.replace("[1,1]", "[1]"));
        Files.writeString(
                poses,
                """
            [{"key":"HIKE","kind":"POSE","version":"v3","category":"HIKING","participants":[1],
              "presets":{"sceneKeys":"UNKNOWN","sceneCategories":"HIKING"}}]
            """);
        assertThatThrownBy(() -> CatalogReader.read(dir))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("HIKE");
    }
}
