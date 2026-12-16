package cc.riskswap.lookmate.common.model.param;

import cc.riskswap.lookmate.common.exception.ApiException;
import java.util.Locale;

public final class PersonParameters {
    private PersonParameters() {}

    public static String requestId(Object input) {
        if (!(input instanceof String id)
                || !id.matches("(?i)[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) throw invalid();
        return id.toLowerCase(Locale.ROOT);
    }

    public static String name(Object input) {
        if (!(input instanceof String value) || value.isBlank()) throw invalid();
        return text(value, 64);
    }

    public static String relationship(Object input) {
        if (input == null) return null;
        if (!(input instanceof String value)) throw invalid();
        return value.isBlank() ? null : text(value, 32);
    }

    private static String text(String input, int max) {
        var value = input.strip();
        if (value.codePointCount(0, value.length()) > max
                || value.codePoints()
                        .anyMatch(
                                c ->
                                        Character.isISOControl(c)
                                                || Character.getType(c) == Character.SURROGATE))
            throw invalid();
        return value;
    }

    public static Long version(Object value) {
        if (!(value instanceof String raw) || !raw.matches("0|[1-9][0-9]{0,18}")) throw invalid();
        try {
            return Long.valueOf(raw);
        } catch (NumberFormatException ignored) {
            throw invalid();
        }
    }

    public static ApiException invalid() {
        return new ApiException(400, "INVALID_ARGUMENT", "人物资料参数不正确");
    }
}
