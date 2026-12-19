package cc.riskswap.lookmate.service;

import cc.riskswap.lookmate.common.exception.ApiException;
import java.util.*;
import java.util.function.Predicate;

/** Parse each group once before matching rows. Missing groups impose no restriction. */
final class CatalogSelections {
    private CatalogSelections() {}

    static List<String> codes(String raw, Predicate<String> allowed) {
        if (raw == null) return List.of();
        if (raw.length() > 2048) throw invalid();
        String[] codes = raw.split(",", -1);
        if (codes.length > 32) throw invalid();
        var unique = new LinkedHashSet<String>();
        for (String code : codes) {
            if (!allowed.test(code)) throw invalid();
            unique.add(code);
        }
        return List.copyOf(unique);
    }

    static List<Integer> participants(String raw) {
        return codes(raw, value -> value.matches("[1-4]")).stream().map(Integer::valueOf).toList();
    }

    private static ApiException invalid() {
        return new ApiException(400, "VALIDATION_ERROR", "素材筛选参数不正确");
    }
}
