package cc.riskswap.lookmate.common.model.param;

public record RecommendationQuery(
        String personId, String channel, String release, String batch, String range) {}
