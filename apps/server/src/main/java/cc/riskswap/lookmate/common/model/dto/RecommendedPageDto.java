package cc.riskswap.lookmate.common.model.dto;

import java.util.List;
import java.util.Map;

public record RecommendedPageDto(
        List<Map<String, Object>> items,
        int page,
        int pageSize,
        long total,
        String release,
        String batch) {}
