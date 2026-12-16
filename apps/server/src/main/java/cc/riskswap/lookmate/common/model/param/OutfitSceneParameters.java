package cc.riskswap.lookmate.common.model.param;

import cc.riskswap.lookmate.common.exception.ApiException;
import java.util.List;
import java.util.Map;
import java.util.Set;

public record OutfitSceneParameters(long outfitId, long version, List<String> names) {
    public static OutfitSceneParameters parse(String id, Map<String, Object> body) {
        if (body == null
                || !body.keySet().equals(Set.of("version", "scenes"))
                || !(body.get("scenes") instanceof List<?> scenes)
                || scenes.size() > 20) throw invalid();
        var names = scenes.stream().map(OutfitSceneParameters::name).distinct().toList();
        try {
            return new OutfitSceneParameters(
                    OutfitParameters.id(id), OutfitParameters.version(body.get("version")), names);
        } catch (ApiException e) {
            throw invalid();
        }
    }

    public static String name(Object raw) {
        try {
            return OutfitParameters.text(raw, 20, false);
        } catch (ApiException e) {
            throw invalid();
        }
    }

    public static int page(String raw, int fallback, int max) {
        try {
            return OutfitParameters.page(raw, fallback, max);
        } catch (ApiException e) {
            throw invalid();
        }
    }

    private static ApiException invalid() {
        return new ApiException(400, "INVALID_REQUEST", "搭配场合参数不合法");
    }
}
