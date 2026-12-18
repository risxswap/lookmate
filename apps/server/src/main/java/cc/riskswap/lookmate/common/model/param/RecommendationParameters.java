package cc.riskswap.lookmate.common.model.param;

import cc.riskswap.lookmate.common.exception.ApiException;
import java.util.*;

public final class RecommendationParameters {
    private RecommendationParameters() {}

    public static final Set<String> KINDS = Set.of("SCENE", "POSE", "TEMPLATE", "HAIR", "OUTFIT");
    public static final Set<String> CHANNELS =
            Set.of(
                    "HIKING",
                    "STREET",
                    "HERITAGE",
                    "DAILY",
                    "NATURE",
                    "TRAVEL",
                    "COAST",
                    "SPORT",
                    "STUDIO");

    public record Material(String kind, String key, String version) {}

    public record Event(String eventId, Set<Material> items) {}

    public record Preferences(List<String> channels, long version) {}

    public static Preferences preferences(String body) {
        var fields = StrictRequestBody.parse(body, "channels", "version");
        if (!(fields.get("channels") instanceof List<?> raw) || raw.size() > CHANNELS.size())
            throw invalid();
        var channels = new LinkedHashSet<String>();
        for (Object item : raw) {
            if (!(item instanceof String key) || !CHANNELS.contains(key) || !channels.add(key))
                throw invalid();
        }
        return new Preferences(
                List.copyOf(channels), PersonParameters.version(fields.get("version")));
    }

    public static Event event(String body) {
        var fields = StrictRequestBody.parse(body, "eventId", "items");
        String event = PersonParameters.requestId(fields.get("eventId"));
        if (!(fields.get("items") instanceof List<?> raw)
                || raw.isEmpty()
                || raw.size() > KINDS.size()) throw invalid();
        var kinds = new HashSet<String>();
        var items = new HashSet<Material>();
        for (var item : raw) {
            if (!(item instanceof Map<?, ?> ref)
                    || ref.size() != 3
                    || !(ref.get("kind") instanceof String kind)
                    || !KINDS.contains(kind)
                    || !kinds.add(kind)
                    || !(ref.get("key") instanceof String key)
                    || !key.matches("[a-zA-Z0-9][a-zA-Z0-9_-]{0,63}")
                    || !(ref.get("version") instanceof String version)
                    || !version.matches("[a-zA-Z0-9_-]{1,32}")) throw invalid();
            items.add(new Material(kind, key, version));
        }
        return new Event(event, Set.copyOf(items));
    }

    public static ApiException invalid() {
        return new ApiException(400, "INVALID_ARGUMENT", "推荐参数不正确");
    }
}
