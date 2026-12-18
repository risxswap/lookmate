package cc.riskswap.lookmate.recommend.service;

import cc.riskswap.lookmate.recommend.config.RecommendSettings;
import cc.riskswap.lookmate.recommend.dao.mapper.CatalogMapper;
import cc.riskswap.lookmate.recommend.dao.mapper.CatalogMapper.Row;
import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Service
public class CatalogService {
    static final JsonMapper JSON = JsonMapper.builder().build();
    private final CatalogMapper mapper;
    private final TransactionTemplate transaction;
    private final RecommendSettings config;

    public record Catalog(List<Material> items, Map<Material.Ref, Long> ids) {}

    public CatalogService(
            CatalogMapper mapper, TransactionTemplate transaction, RecommendSettings config) {
        this.mapper = mapper;
        this.transaction = transaction;
        this.config = config;
    }

    public int publish() throws IOException {
        var items = CatalogReader.read(config.root());
        var expected = Selection.rank(items, List.of(), List.of());
        var rows = expected.stream().map(CatalogService::encode).toList();
        transaction.executeWithoutResult(
                tx -> {
                    var existing = mapper.find(config.release());
                    if (existing.isEmpty()) {
                        if (mapper.insert(config.release(), rows) != rows.size())
                            throw new IllegalStateException("Incomplete catalog insert");
                        existing = mapper.find(config.release());
                    }
                    var verified =
                            existing.stream()
                                    .map(
                                            x ->
                                                    new Selection(
                                                            decode(x),
                                                            x.defaultOrder(),
                                                            x.featured()))
                                    .collect(Collectors.toSet());
                    if (verified.size() != expected.size() || !verified.containsAll(expected)) {
                        throw new IllegalStateException(
                                "Catalog differs from stored release; publish under a new release key");
                    }
                });
        return rows.size();
    }

    public Catalog load() {
        var rows = mapper.find(config.release());
        if (rows.isEmpty()) throw new IllegalStateException("Publish the catalog before ranking");
        var items = rows.stream().map(CatalogService::decode).toList();
        Map<Material.Ref, Long> ids = new HashMap<>();
        for (int i = 0; i < items.size(); i++) ids.put(items.get(i).ref(), rows.get(i).id());
        return new Catalog(items, Map.copyOf(ids));
    }

    private static Row encode(Selection s) {
        Material m = s.item();
        return new Row(
                0,
                m.kind(),
                m.key(),
                m.version(),
                m.category(),
                s.position(),
                JSON.writeValueAsString(m.participants()),
                JSON.writeValueAsString(m.styles()),
                JSON.writeValueAsString(m.channels()),
                m.bangs(),
                m.texture(),
                JSON.writeValueAsString(m.occasions()),
                m.tiers() == null ? null : JSON.writeValueAsString(m.tiers()),
                s.featured());
    }

    private static Material decode(Row r) {
        return new Material(
                r.kind(),
                r.key(),
                r.version(),
                r.category(),
                JSON.readValue(r.participants(), new TypeReference<List<Integer>>() {}),
                JSON.readValue(r.styles(), new TypeReference<List<String>>() {}),
                JSON.readValue(r.channels(), new TypeReference<List<Channel>>() {}),
                r.bangs(),
                r.texture(),
                JSON.readValue(r.occasions(), new TypeReference<List<String>>() {}),
                r.tiers() == null
                        ? null
                        : JSON.readValue(r.tiers(), new TypeReference<Map<String, Integer>>() {}));
    }
}
