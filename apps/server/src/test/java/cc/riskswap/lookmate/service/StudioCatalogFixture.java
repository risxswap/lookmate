package cc.riskswap.lookmate.service;

import static org.mockito.Mockito.doReturn;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Keep text-only contract tests independent of newly registered catalog photos. */
public final class StudioCatalogFixture {
    private StudioCatalogFixture() {}

    public static void useTextPose(StudioCatalogService studio) {
        var pose =
                new StudioCatalogService.Item(
                        "POSE",
                        "TEXT_TEST",
                        "v3",
                        true,
                        "回身",
                        "TURN",
                        List.of(1),
                        List.of(new StudioCatalogService.Role("p1", "左转")),
                        Map.of(
                                "pose",
                                "左转回眸",
                                "source",
                                "TEXT",
                                "styles",
                                "RELAXED",
                                "sceneCategories",
                                "LANDMARK"),
                        null);
        doReturn(Optional.of(pose)).when(studio).current("POSE", pose.key());
        doReturn(List.of(pose)).when(studio).matching("POSE", null, null);
    }

    public static void useTextScene(StudioCatalogService studio) {
        var scene =
                new StudioCatalogService.Item(
                        "SCENE",
                        "TEXT_TEST",
                        "v2",
                        true,
                        "海边礁石",
                        "COAST",
                        List.of(1, 2, 3, 4),
                        List.of(),
                        Map.of("scene", "浪花打在礁石上"),
                        null);
        doReturn(Optional.of(scene)).when(studio).current("SCENE", scene.key());
        doReturn(List.of(scene)).when(studio).matching("SCENE", "COAST", null);
        doReturn(List.of(scene)).when(studio).matching("SCENE", null, null);
    }
}
