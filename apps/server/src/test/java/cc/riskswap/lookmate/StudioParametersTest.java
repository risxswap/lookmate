package cc.riskswap.lookmate;

import static org.assertj.core.api.Assertions.*;

import cc.riskswap.lookmate.common.api.ApiResponses;
import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.param.StudioParameters;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class StudioParametersTest {
    private Map<String, Object> actor(int i) {
        return new HashMap<>(Map.of("roleKey", "P" + i, "personId", "" + i, "version", "0"));
    }

    private Map<String, Object> input(int count) {
        var group = new ArrayList<Map<String, Object>>();
        for (int i = 1; i <= count; i++) group.add(actor(i));
        return new HashMap<>(Map.of("kind", "STUDIO", "origin", "FREE", "participants", group));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> first(Map<String, Object> body) {
        return ((List<Map<String, Object>>) body.get("participants")).getFirst();
    }

    private void invalid(Map<String, Object> body) {
        assertThatThrownBy(() -> StudioParameters.normalize(body))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo("INVALID_ARGUMENT"));
    }

    @Test
    void supportsFourPeopleAndIndependentFrameWithoutMutatingRequest() {
        var body = input(4);
        first(body).put("gazeTargetRoleKey", "P4");
        first(body).put("expression", "微笑");
        body.put(
                "frame",
                Map.of(
                        "scene",
                        Map.of("mode", "TEXT", "description", "咖啡馆"),
                        "pose",
                        Map.of("mode", "AI")));
        var normalized = StudioParameters.normalize(body);
        assertThat(first(normalized))
                .containsEntry("gazeTargetRoleKey", "P4")
                .containsEntry("expression", "微笑");
        assertThat(first(body)).doesNotContainKeys("hair", "photos", "clothing");
        body.put("kind", "OUTFIT_TRY_ON");
        invalid(body);
        invalid(input(0));
        invalid(input(5));
    }

    @Test
    void rejectDanglingGazeAndCollisions() {
        var body = input(2);
        first(body).put("gazeTargetRoleKey", "P3");
        invalid(body);
        first(body).put("gazeTargetRoleKey", "P1");
        invalid(body);
        first(body).put("gazeTargetRoleKey", "P2");
        first(body).put("gaze", "镜头");
        invalid(body);
        body = input(2);
        first(body).put("roleKey", "P2");
        invalid(body);
        body = input(2);
        first(body).put("personId", "2");
        invalid(body);
    }

    @Test
    void poseOrderMustBeAnExactPermutationAndCannotMixWithUploadedPose() {
        var body = input(2);
        var choice =
                new HashMap<String, Object>(
                        Map.of("mode", "CATALOG", "key", "RIDGE_PAIR", "version", "v3"));
        body.put("frame", Map.of("pose", choice));
        for (var order :
                List.of(
                        "P2",
                        List.of(),
                        List.of("P1"),
                        List.of("P1", "P1"),
                        List.of("P1", "P3"),
                        List.of("P2", "P1", "P2"),
                        List.of("P2", 1))) {
            choice.put("roleOrder", order);
            assertThatThrownBy(() -> StudioParameters.normalize(body))
                    .isInstanceOfSatisfying(
                            ApiException.class,
                            e -> assertThat(e.getField()).isEqualTo("frame.pose.roleOrder"));
        }
        choice.put("roleOrder", List.of("P2", "P1"));
        assertThat(StudioParameters.normalize(body))
                .containsEntry(
                        "frame",
                        Map.of("pose", choice, "composition", "FULL_BODY", "ratio", "3:4"));
        body.put(
                "references",
                List.of(
                        Map.of(
                                "fileId",
                                "81",
                                "uses",
                                List.of("POSE"),
                                "targetRoleKeys",
                                List.of("P1"))));
        invalid(body);
        body.put("references", List.of(Map.of("fileId", "81", "uses", List.of("LIGHT"))));
        assertThat(StudioParameters.normalize(body)).containsKey("references");
        body.put("frame", Map.of("scene", choice));
        invalid(body);
        body.put("frame", Map.of("pose", Map.of("mode", "AI", "roleOrder", List.of("P1", "P2"))));
        invalid(body);
    }

    @Test
    void sharedFrameRequiresMatchingUseAndMode() {
        var body = input(2);
        body.put("frame", Map.of("scene", Map.of("mode", "KEEP")));
        invalid(body);
        body.put("frame", Map.of("scene", Map.of("mode", "TEXT", "description", " ")));
        invalid(body);
        body.put("frame", Map.of("scene", Map.of("mode", "REFERENCE")));
        invalid(body);
        var ref =
                new HashMap<String, Object>(
                        Map.of("fileId", "81", "uses", List.of("LIGHT", "SCENE", "COMPOSITION")));
        body.put("references", List.of(ref));
        invalid(body);
        for (var mode : List.of("PRESERVE", "RECREATE")) {
            ref.put("sceneMode", mode);
            assertThat(StudioParameters.normalize(body)).containsKey("references");
        }
        body.put("frame", Map.of("scene", Map.of("mode", "TEXT", "description", "咖啡厅")));
        invalid(body);
        body.remove("frame");
        ref.put("uses", List.of("LIGHT", "LIGHT"));
        ref.remove("sceneMode");
        invalid(body);
        ref.put("uses", List.of("EXPRESSION"));
        first(body).put("expression", "微笑");
        invalid(body);
        ref.put("targetRoleKeys", List.of("P2"));
        assertThat(StudioParameters.normalize(body)).containsKey("references");
    }

    @Test
    void separateLocalSourcesAndDuplicateTargets() {
        var body = input(2);
        var second = actor(2);
        first(body).put("hair", Map.of("mode", "REFERENCE"));
        second.put("hair", Map.of("mode", "REFERENCE"));
        body.put("participants", List.of(first(body), second));
        var right =
                new HashMap<String, Object>(
                        Map.of(
                                "fileId",
                                "32",
                                "uses",
                                List.of("HAIR"),
                                "targetRoleKeys",
                                List.of("P2")));
        body.put(
                "references",
                List.of(
                        Map.of(
                                "fileId",
                                "31",
                                "uses",
                                List.of("HAIR"),
                                "targetRoleKeys",
                                List.of("P1")),
                        right));
        StudioParameters.normalize(body);
        right.put("targetRoleKeys", List.of("P1"));
        invalid(body);
        right.put("targetRoleKeys", List.of("p2"));
        invalid(body);
        right.put("targetRoleKeys", List.of("P2"));
        right.put("fileId", "31");
        invalid(body);
        body.remove("references");
        invalid(body);
    }

    private void fieldError(Map<String, Object> body, String field) {
        var error =
                catchThrowableOfType(ApiException.class, () -> StudioParameters.normalize(body));
        assertThat(error.getStatus()).isEqualTo(400);
        assertThat(error.getCode()).isEqualTo("INVALID_ARGUMENT");
        var response = ApiResponses.error(error, new MockHttpServletRequest());
        assertThat(response)
                .containsEntry(
                        "fieldErrors",
                        List.of(Map.of("field", field, "message", error.getMessage())));
        assertThat(response.toString()).doesNotContain("PRIVATE_USER_INPUT");
    }

    @Test
    void identifiesExactParticipantAndFrameErrorsWithoutEchoingValues() {
        var body = input(2);
        first(body).put("roleKey", "P2");
        fieldError(body, "participants[1].roleKey");
        first(body).put("roleKey", "P1");
        first(body).put("gazeTargetRoleKey", "PRIVATE_USER_INPUT");
        fieldError(body, "participants[0].gazeTargetRoleKey");
        first(body).remove("gazeTargetRoleKey");
        first(body).remove("version");
        fieldError(body, "participants[0].version");
        assertThat(first(body)).doesNotContainKeys("photos", "beauty");
        body = input(2);
        body.put("frame", Map.of("scene", Map.of("mode", "KEEP")));
        fieldError(body, "frame.scene");
        body.put("frame", Map.of("pose", Map.of("mode", "TEXT")));
        fieldError(body, "frame.pose.description");
        body = input(1);
        first(body)
                .put(
                        "clothing",
                        Map.of(
                                "mode",
                                "WARDROBE",
                                "requiredItems",
                                List.of(
                                        Map.of(
                                                "ownerPersonId",
                                                "2",
                                                "dressId",
                                                "PRIVATE_USER_INPUT"))));
        fieldError(body, "participants[0].clothing.requiredItems[0].dressId");
    }

    @Test
    void identifiesReferenceConflictsAndLeavesUnrelatedResponsesUnchanged() {
        var body = input(2);
        var ref =
                new HashMap<String, Object>(
                        Map.of(
                                "fileId",
                                "81",
                                "uses",
                                List.of("POSE"),
                                "roleToken",
                                "PRIVATE_USER_INPUT",
                                "bindings",
                                List.of()));
        body.put("references", List.of(ref));
        fieldError(body, "references[0].bindings");
        ref.remove("bindings");
        ref.remove("roleToken");
        fieldError(body, "frame.pose");
        ref.put("uses", List.of("SCENE"));
        fieldError(body, "references[0].sceneMode");
        body.put(
                "references",
                List.of(
                        Map.of("fileId", "21", "uses", List.of("LIGHT")),
                        Map.of("fileId", "22", "uses", List.of("LIGHT"))));
        fieldError(body, "references[1].uses");
        var previous =
                ApiResponses.error(
                        new ApiException(400, "INVALID_ARGUMENT", "错误"),
                        new MockHttpServletRequest());
        assertThat(previous).containsOnlyKeys("code", "message", "requestId");
    }

    @Test
    void templateIntentPreservesOmittedOverridesAndRejectsInvalidSource() {
        var body = input(1);
        body.put("template", Map.of("key", "WINDOW_SOLO", "version", "v1"));
        invalid(body);
        body.put("origin", "TEMPLATE");
        var normalized = StudioParameters.normalize(body);
        assertThat(first(normalized)).doesNotContainKeys("hair", "clothing");
        assertThat(normalized.get("frame")).isEqualTo(Map.of("ratio", "3:4"));
        first(body).put("hair", Map.of("mode", "KEEP"));
        assertThat(StudioParameters.forDigest(StudioParameters.normalize(body)))
                .isNotEqualTo(StudioParameters.forDigest(normalized));
        body.put("frame", Map.of("scene", Map.of("mode", "CATALOG", "key", "CAFE")));
        invalid(body);
        body.remove("frame");
        body.put("kind", "OUTFIT_TRY_ON");
        first(body).put("clothing", Map.of("mode", "FIXED", "outfitId", "4", "revision", "1"));
        invalid(body);
        body.put("kind", "STUDIO");
        body.put("template", Map.of("key", "WINDOW_SOLO", "version", "v1", "light", "x"));
        invalid(body);
        body.remove("template");
        invalid(body);
    }

    @Test
    void variationOnlyForStudioSeries() {
        var input = input(4);
        assertThat(StudioParameters.normalize(input)).containsEntry("output", Map.of("count", 1));
        for (int count : List.of(2, 4, 6)) {
            for (String variation : List.of("SAME_PLAN", "POSE_VARIANTS", "FREE_SERIES")) {
                var output = Map.of("count", count, "variation", variation);
                input.put("output", output);
                assertThat(StudioParameters.normalize(input)).containsEntry("output", output);
            }
        }
        for (var count : List.of("2", 2.0, 0, 3, -1, 7, true, 1)) {
            input.put("output", Map.of("count", count, "variation", "SAME_PLAN"));
            invalid(input);
        }
        for (var output :
                List.of(
                        Map.of("variation", "FREE_SERIES"),
                        Map.of("count", 2),
                        Map.of("count", 2, "variation", "OTHER"),
                        Map.of("count", 1, "shots", List.of()))) {
            input.put("output", output);
            invalid(input);
        }
        var fixed = input(1);
        first(fixed).put("clothing", Map.of("mode", "FIXED", "outfitId", "8", "revision", "0"));
        fixed.put("output", Map.of("count", 2, "variation", "SAME_PLAN"));
        fixed.put("kind", "OUTFIT_TRY_ON");
        invalid(fixed);
        fixed.put("kind", "OUTFIT_EVALUATION");
        invalid(fixed);
    }
}
