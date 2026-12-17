package cc.riskswap.lookmate.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import cc.riskswap.lookmate.integration.ai.GenerationFailure;
import cc.riskswap.lookmate.integration.ai.GenerationGateway;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class StudioEngineSeriesTest {
    private final GenerationGateway gateway = mock(GenerationGateway.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final StudioEngine engine =
            new StudioEngine(null, null, gateway, json, null, null, null);
    private final List<String> roles = List.of("p1", "p2", "p3", "p4");

    private Map<String, Object> snapshot(int count) {
        var actors =
                roles.stream()
                        .map(role -> Map.of("roleKey", role, "clothing", Map.of("mode", "KEEP")))
                        .toList();
        var input =
                Map.of(
                        "kind",
                        "STUDIO",
                        "participants",
                        actors,
                        "output",
                        Map.of("count", count, "variation", "POSE_VARIANTS"));
        return Map.of("input", input, "participants", actors);
    }

    private Map<String, Object> plan(Object shots) {
        var styles =
                roles.stream()
                        .map(
                                role ->
                                        Map.of(
                                                "roleKey",
                                                role,
                                                "dressIds",
                                                List.of(),
                                                "virtualClothing",
                                                List.of()))
                        .toList();
        return Map.of(
                "participants",
                styles,
                "schemaVersion",
                3,
                "imagePrompt",
                "four friends",
                "summary",
                "四人合影",
                "shots",
                shots);
    }

    private Map<String, Object> shot(int position) {
        return Map.of("position", position, "imagePrompt", "candidate " + position);
    }

    @Test
    void onePlanForAllSubjectsAndIndependentDirections() {
        var snapshot = snapshot(2);
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenReturn(json.writeValueAsString(plan(List.of(shot(1), shot(2)))));
        var shared = engine.plan(snapshot, Map.of(), List.of());
        verify(gateway)
                .plan(anyMap(), contains("output.count"), contains("POSE_VARIANTS"), anyList());
        for (int i = 1; i <= 2; i++) {
            var independent = engine.shotPlan(shared, i);
            engine.validate(snapshot, independent);
            assertThat(independent)
                    .doesNotContainKey("shots")
                    .containsEntry("imagePrompt", "four friends\ncandidate " + i);
            engine.generate(snapshot, independent, Map.of(), List.of());
        }
        var prompts = ArgumentCaptor.forClass(String.class);
        verify(gateway, times(2)).generate(anyMap(), prompts.capture(), anyList());
        assertThat(prompts.getAllValues())
                .allSatisfy(
                        prompt ->
                                assertThat(prompt)
                                        .contains(
                                                "exactly 4 people",
                                                "p1",
                                                "p2",
                                                "p3",
                                                "p4",
                                                "four friends"));
        assertThat(prompts.getAllValues().getFirst())
                .contains("candidate 1")
                .doesNotContain("candidate 2");
        assertThat(prompts.getAllValues().getLast())
                .contains("candidate 2")
                .doesNotContain("candidate 1");
    }

    @Test
    void sceneDirectionsApplyOnlyToTheNewPromptVersion() {
        var snapshot = snapshot(2);
        var shot = engine.shotPlan(plan(List.of(shot(1), shot(2))), 1);
        engine.generate(snapshot, shot, Map.of("promptVersion", "studio-v3"), List.of());
        engine.generate(
                snapshot, shot, Map.of("promptVersion", StudioEngine.PROMPT_VERSION), List.of());
        var prompts = ArgumentCaptor.forClass(String.class);
        verify(gateway, times(2)).generate(anyMap(), prompts.capture(), anyList());
        assertThat(prompts.getAllValues().getFirst()).doesNotContain("catalog-scene");
        assertThat(prompts.getAllValues().getLast())
                .contains("environment only", "natural skin", "landmarks");
    }

    @Test
    void catalogPoseBindsOnlyFirstVariantEvenWhenRetryingLaterShotsOnTheirOwn() {
        var snapshot = new HashMap<>(snapshot(2));
        var input = new HashMap<>(GenerationService.map(snapshot.get("input")));
        input.put("frame", Map.of("layout", "角色站位", "pose", "登山动作", "scene", "草甸"));
        snapshot.put("input", input);
        snapshot.put("catalogSources", Map.of("pose", Map.of("version", "v3")));
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenReturn(json.writeValueAsString(plan(List.of(shot(1), shot(2)))));
        var common = engine.plan(snapshot, Map.of(), List.of());
        verify(gateway).plan(anyMap(), contains("shot 1 only"), contains("登山动作"), anyList());
        for (int i = 1; i <= 2; i++) {
            var shot = engine.freezeShot(snapshot, common, i);
            assertThat(shot).containsEntry("originalPosition", i);
            engine.validateShot(snapshot, shot);
            engine.generate(snapshot, shot, Map.of(), List.of());
            shot.remove("originalPosition");
            assertThatThrownBy(() -> engine.validateShot(snapshot, shot))
                    .isInstanceOf(GenerationFailure.class);
        }
        input.put("output", Map.of("count", 2, "variation", "SAME_PLAN"));
        var repeated = engine.freezeShot(snapshot, common, 2);
        assertThat(repeated).doesNotContainKey("originalPosition");
        engine.validateShot(snapshot, repeated);
        engine.generate(snapshot, repeated, Map.of(), List.of());
        var prompts = ArgumentCaptor.forClass(String.class);
        verify(gateway, times(3)).generate(anyMap(), prompts.capture(), anyList());
        assertThat(prompts.getAllValues().getFirst())
                .contains("catalog-pose", "角色站位", "登山动作", "草甸");
        assertThat(prompts.getAllValues().get(1))
                .contains("草甸", "candidate 2")
                .doesNotContain("catalog-pose", "角色站位", "登山动作");
        assertThat(prompts.getAllValues().getLast()).contains("catalog-pose", "角色站位", "登山动作", "草甸");
    }

    @Test
    void malformedOrOversizedLaterShotInvalidatesEntireSeries() {
        var snapshot = snapshot(2);
        for (var shots :
                List.of(
                        "bad",
                        List.of(shot(1)),
                        List.of(shot(1), shot(2), shot(3)),
                        List.of(shot(2), shot(1)),
                        List.of(shot(1), shot(1)),
                        List.of(shot(1), Map.of("position", 2, "imagePrompt", " ")),
                        List.of(shot(1), Map.of("position", 2, "imagePrompt", "x".repeat(8000))),
                        List.of(
                                shot(1),
                                Map.of("position", 2, "imagePrompt", "ok", "roleKey", "p3")))) {
            when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                    .thenReturn(json.writeValueAsString(plan(shots)));
            assertThatThrownBy(() -> engine.plan(snapshot, Map.of(), List.of()))
                    .isInstanceOf(GenerationFailure.class)
                    .hasMessage("PLAN_RESULT_INVALID");
        }
        verify(gateway, never()).generate(anyMap(), anyString(), anyList());
    }
}
