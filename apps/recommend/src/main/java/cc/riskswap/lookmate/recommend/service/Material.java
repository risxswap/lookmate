package cc.riskswap.lookmate.recommend.service;

import java.util.List;
import java.util.Map;

/** Only selection metadata is shared. Catalog keys are scoped by kind. */
public record Material(
        String kind,
        String key,
        String version,
        String category,
        List<Integer> participants,
        List<String> styles,
        List<Channel> channels,
        String bangs,
        String texture,
        List<String> occasions,
        Map<String, Integer> tiers) {
    public record Ref(String kind, String key) {}

    public Ref ref() {
        return new Ref(kind, key);
    }
}
