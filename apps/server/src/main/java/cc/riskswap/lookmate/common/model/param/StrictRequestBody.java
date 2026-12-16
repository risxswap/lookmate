package cc.riskswap.lookmate.common.model.param;

import cc.riskswap.lookmate.common.exception.ApiException;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

public final class StrictRequestBody {
    private static final JsonMapper JSON =
            JsonMapper.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .build();

    private StrictRequestBody() {}

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parse(String body, String... allowed) {
        try {
            if (body != null
                    && JSON.readValue(body, Object.class) instanceof Map<?, ?> fields
                    && Set.of(allowed).containsAll(fields.keySet()))
                return (Map<String, Object>) fields;
        } catch (JacksonException ignored) {
            // Keep parser details and request data out of the response.
        }
        throw new ApiException(400, "INVALID_ARGUMENT", "请求字段或格式不正确");
    }
}
