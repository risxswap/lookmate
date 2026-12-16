package cc.riskswap.lookmate.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.param.OutfitSceneParameters;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OutfitSceneParametersTest {
    @Test
    void trimsBeforeDeduplicatingAndAllowsClearingAllTags() {
        var scenes = List.of("　通勤 ", "参加婚礼", "通勤", "🌞".repeat(20));
        var tags =
                OutfitSceneParameters.parse(
                        "9007199254740993", Map.of("version", "0", "scenes", scenes));
        assertThat(tags.outfitId()).isEqualTo(9007199254740993L);
        assertThat(tags.names()).containsExactly("通勤", "参加婚礼", "🌞".repeat(20));
        assertThat(
                        OutfitSceneParameters.parse(
                                        "1", Map.of("version", "1", "scenes", List.of()))
                                .names())
                .isEmpty();
    }

    @Test
    void rejectsInvalidScenesUnknownFieldsAndInvalidPaging() {
        for (var scenes :
                List.of(List.of("　"), List.of("衣".repeat(21)), Collections.nCopies(21, "通勤"))) {
            invalid(
                    () ->
                            OutfitSceneParameters.parse(
                                    "1", Map.of("version", "0", "scenes", scenes)));
        }
        invalid(
                () ->
                        OutfitSceneParameters.parse(
                                "1", Map.of("version", "0", "scenes", List.of(), "userId", "4")));
        invalid(() -> OutfitSceneParameters.parse("1", Map.of("version", -1, "scenes", List.of())));
        invalid(() -> OutfitSceneParameters.page("101", 20, 100));
    }

    private static void invalid(Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(
                        ApiException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("INVALID_REQUEST"));
    }
}
