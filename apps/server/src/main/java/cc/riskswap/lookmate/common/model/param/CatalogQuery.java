package cc.riskswap.lookmate.common.model.param;

public record CatalogQuery(
        String page,
        String pageSize,
        String category,
        String participants,
        String scope,
        String length,
        String bangs,
        String texture,
        String occasion,
        String style,
        String sceneKey) {}
