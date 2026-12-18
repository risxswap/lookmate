package cc.riskswap.lookmate.recommend.service;

import java.util.List;
import java.util.Set;

public enum Channel {
    HIKING("HIKING", "WUGONG", "SIGUNIANG", "HUANGSHAN", "YADING", "YUANJIAJIE"),
    STREET("STREET_PHOTO", "NIGHT", "HONGYA", "BUND", "CANTON_TOWER"),
    HERITAGE("HERITAGE", "PALACE", "ZHUOZHENG", "WUZHEN", "WEST_LAKE"),
    DAILY("ART", "DINING", "DAILY"),
    NATURE("NATURE", "SEASON", "ERHAI", "KANAS", "YANGSHUO", "NALATI", "SAILIMU"),
    TRAVEL("TRAVEL", "LANDMARK"),
    COAST("COAST"),
    SPORT("SPORT"),
    STUDIO("STUDIO");

    private final Set<String> tags;

    Channel(String... tags) {
        this.tags = Set.of(tags);
    }

    boolean matches(String code) {
        return tags.contains(code);
    }

    List<Channel> adjacent() {
        return switch (this) {
            case HIKING -> List.of(NATURE, TRAVEL, SPORT);
            case STREET -> List.of(DAILY, STUDIO, TRAVEL);
            case HERITAGE -> List.of(DAILY, NATURE, TRAVEL);
            case DAILY -> List.of(STREET, STUDIO, HERITAGE);
            case NATURE -> List.of(HIKING, COAST, TRAVEL);
            case TRAVEL -> List.of(COAST, HIKING, STREET);
            case COAST -> List.of(TRAVEL, NATURE, SPORT);
            case SPORT -> List.of(HIKING, STREET, COAST);
            case STUDIO -> List.of(STREET, DAILY, HERITAGE);
        };
    }
}
