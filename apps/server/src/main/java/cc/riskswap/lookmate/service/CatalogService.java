package cc.riskswap.lookmate.service;

import static cc.riskswap.lookmate.service.HairstyleCatalogService.pageNumber;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.dto.CatalogFavoriteDto;
import cc.riskswap.lookmate.common.model.dto.PageDto;
import cc.riskswap.lookmate.common.model.param.CatalogQuery;
import cc.riskswap.lookmate.dao.entity.CatalogFavoriteRow;
import cc.riskswap.lookmate.dao.mapper.CatalogFavoriteMapper;
import cc.riskswap.lookmate.dao.mapper.UserMapper;
import cc.riskswap.lookmate.service.StudioCatalogService.Item;
import java.time.ZoneOffset;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Service
public class CatalogService {
    private static final Set<String> STUDIO = Set.of("SCENE", "POSE", "TEMPLATE");
    private final HairstyleFavoriteService hairstyles;
    private final OutfitInspirationFavoriteService outfits;
    private final StudioCatalogService studio;
    private final PlatformCatalogAssetService assets;
    private final CatalogFavoriteMapper favorites;
    private final UserMapper users;
    private final ObjectMapper json;
    private final TransactionTemplate read;
    private final TransactionTemplate write;

    public CatalogService(
            HairstyleFavoriteService hairstyles,
            OutfitInspirationFavoriteService outfits,
            StudioCatalogService studio,
            PlatformCatalogAssetService assets,
            CatalogFavoriteMapper favorites,
            UserMapper users,
            ObjectMapper json,
            PlatformTransactionManager manager) {
        this.hairstyles = hairstyles;
        this.outfits = outfits;
        this.studio = studio;
        this.assets = assets;
        this.favorites = favorites;
        this.users = users;
        this.json = json;
        read = new TransactionTemplate(manager);
        read.setReadOnly(true);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        write = new TransactionTemplate(manager);
        write.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public List<String> categories(String kind) {
        return switch (kind) {
            case "HAIR" -> List.of("SHORT", "MEDIUM", "LONG");
            case "OUTFIT" -> List.of("DAILY", "COMMUTE", "DATE", "PARTY", "TRAVEL");
            default ->
                    studio.matching(kind, null, null).stream()
                            .map(Item::category)
                            .distinct()
                            .toList();
        };
    }

    public Map<String, Object> access(
            String kind, String version, String filename, String variant) {
        if (!STUDIO.contains(kind)) throw invalid();
        return assets.access(kind, version, filename, variant);
    }

    public PageDto<Map<String, Object>> list(
            Long userId, String kind, CatalogQuery query, boolean favoritesOnly) {
        return assets.withThumbnails(kind, catalogPage(userId, kind, query, favoritesOnly));
    }

    private PageDto<Map<String, Object>> catalogPage(
            Long userId, String kind, CatalogQuery query, boolean favoritesOnly) {
        if (kind == null
                || (query.scope() != null && !Set.of("all", "favorites").contains(query.scope())))
            throw invalid();
        boolean saved = favoritesOnly || "favorites".equals(query.scope());
        String scope = saved ? "favorites" : "all";
        Integer participants =
                query.participants() == null ? null : pageNumber(query.participants(), 1, 4);
        if ("HAIR".equals(kind) || "OUTFIT".equals(kind)) {
            if (participants != null && participants != 1) throw invalid();
            var rows =
                    "HAIR".equals(kind)
                            ? hairstyles.list(
                                    userId,
                                    query.page(),
                                    query.pageSize(),
                                    category(query, query.length()),
                                    query.bangs(),
                                    query.texture(),
                                    scope)
                            : outfits.list(
                                    userId,
                                    query.page(),
                                    query.pageSize(),
                                    category(query, query.occasion()),
                                    query.style(),
                                    scope);
            return new PageDto<>(
                    rows.getItems().stream().map(row -> professional(kind, row)).toList(),
                    rows.getPage(),
                    rows.getPageSize(),
                    rows.getTotal());
        }

        int page = pageNumber(query.page(), 1, Integer.MAX_VALUE);
        int size = pageNumber(query.pageSize(), 20, 100);
        Item scene =
                "POSE".equals(kind) && query.sceneKey() != null
                        ? studio.current("SCENE", query.sceneKey()).orElse(null)
                        : null;
        if (saved) return favoritePage(userId, kind, query, participants, scene, page, size);

        var result =
                studio.list(kind, query.category(), participants, query.style(), scene, page, size);
        if (result.getItems().isEmpty())
            return new PageDto<>(List.of(), page, size, result.getTotal());
        var keys = result.getItems().stream().map(Item::key).toList();
        var badges =
                favorites.findPage(userId, kind, keys).stream()
                        .collect(
                                Collectors.toMap(
                                        CatalogFavoriteRow::getCatalogKey, Function.identity()));
        return new PageDto<>(
                result.getItems().stream()
                        .map(item -> display(item, badges.get(item.key()), scene))
                        .toList(),
                page,
                size,
                result.getTotal());
    }

    private static String category(CatalogQuery query, String field) {
        if (field == null) return query.category();
        if (query.category() != null && !field.equals(query.category())) throw invalid();
        return field;
    }

    private static Map<String, Object> professional(String kind, Map<String, Object> source) {
        var row = new LinkedHashMap<>(source);
        row.put("kind", kind);
        row.put("key", source.get("id"));
        row.put("category", source.get("HAIR".equals(kind) ? "length" : "primaryOccasion"));
        row.put("participants", List.of(1));
        row.put("roles", List.of());
        row.put("presets", Map.of());
        if (source.get("images") instanceof List<?> images && !images.isEmpty())
            row.put("image", images.getFirst());
        row.putIfAbsent("image", null);
        return row;
    }

    private PageDto<Map<String, Object>> favoritePage(
            Long userId,
            String kind,
            CatalogQuery query,
            Integer participants,
            Item scene,
            int page,
            int size) {
        String category = query.category();
        var matching = studio.matching(kind, category, participants, query.style());
        var active =
                category == null && participants == null && query.style() == null
                        ? matching
                        : studio.matching(kind, null, null);
        var catalog = active.stream().collect(Collectors.toMap(Item::key, Function.identity()));
        var filter =
                new CatalogFavoriteMapper.Filter(
                        userId,
                        kind,
                        category,
                        participants,
                        query.style(),
                        List.copyOf(catalog.keySet()),
                        matching.stream().map(Item::key).toList());
        var result =
                read.execute(
                        status ->
                                new PageDto<>(
                                        favorites.page(filter, size, (page - 1L) * size),
                                        page,
                                        size,
                                        favorites.count(filter)));
        return new PageDto<>(
                result.getItems().stream()
                        .map(row -> display(catalog.get(row.getCatalogKey()), row, scene))
                        .toList(),
                page,
                size,
                result.getTotal());
    }

    public Map<String, Object> detail(Long userId, String kind, String key) {
        validate(kind, key);
        return switch (kind) {
            case "HAIR" -> professional(kind, hairstyles.detail(userId, key));
            case "OUTFIT" -> professional(kind, outfits.detail(userId, key));
            default ->
                    display(
                            studio.current(kind, key).orElse(null),
                            favorites.find(userId, kind, key),
                            null);
        };
    }

    private Map<String, Object> display(Item current, CatalogFavoriteRow favorite, Item scene) {
        if (current == null && favorite == null)
            throw new ApiException(404, "RESOURCE_NOT_FOUND", "素材不存在");
        Item item =
                current != null
                        ? current
                        : json.readValue(favorite.getDisplaySnapshot(), Item.class);
        var row = new LinkedHashMap<String, Object>();
        row.put("kind", item.kind());
        row.put("key", item.key());
        row.put("version", item.version());
        row.put("name", item.name());
        row.put("category", item.category());
        row.put("participants", item.participants());
        row.put("roles", item.roles());
        row.put("presets", item.presets());
        if (current == null || item.image() == null) row.put("image", null);
        else
            row.put(
                    "image",
                    Map.of(
                            "url",
                            "/api/catalogs/"
                                    + item.kind()
                                    + "/assets/"
                                    + item.version()
                                    + "/"
                                    + item.image().filename()));
        if (scene != null) row.put("recommended", current != null && item.sceneRank(scene) < 2);
        row.put("availability", current != null ? "AVAILABLE" : "UNAVAILABLE");
        row.put("favorited", favorite != null);
        row.put("favoritedAt", favorite == null ? null : timestamp(favorite));
        return row;
    }

    public record FavoriteChange(boolean created, CatalogFavoriteDto data) {
        private static FavoriteChange of(boolean created, Object time) {
            return new FavoriteChange(created, new CatalogFavoriteDto(true, (String) time));
        }
    }

    public FavoriteChange favorite(Long userId, String kind, String key) {
        validate(kind, key);
        if ("HAIR".equals(kind)) {
            var change = hairstyles.favorite(userId, key);
            return FavoriteChange.of(change.created(), change.data().get("favoritedAt"));
        }
        if ("OUTFIT".equals(kind)) {
            var change = outfits.favorite(userId, key);
            return FavoriteChange.of(change.created(), change.data().get("favoritedAt"));
        }
        String snapshot = json.writeValueAsString(studio.detail(kind, key));
        return write.execute(
                status -> {
                    lock(userId);
                    var row = favorites.find(userId, kind, key);
                    if (row != null) return FavoriteChange.of(false, timestamp(row));
                    favorites.insert(userId, kind, key, snapshot);
                    return FavoriteChange.of(true, timestamp(favorites.find(userId, kind, key)));
                });
    }

    public void unfavorite(Long userId, String kind, String key) {
        validate(kind, key);
        switch (kind) {
            case "HAIR" -> hairstyles.unfavorite(userId, key);
            case "OUTFIT" -> outfits.unfavorite(userId, key);
            default ->
                    write.executeWithoutResult(
                            status -> {
                                lock(userId);
                                favorites.delete(userId, kind, key);
                            });
        }
    }

    private void lock(Long userId) {
        var user = users.lock(userId);
        if (user == null || !"ACTIVE".equals(user.getStatus()))
            throw new ApiException(401, "UNAUTHENTICATED", "请重新登录");
    }

    private static String timestamp(CatalogFavoriteRow row) {
        return row.getCreatedAt().toInstant(ZoneOffset.UTC).toString();
    }

    private static void validate(String kind, String key) {
        if (!STUDIO.contains(kind) && !"HAIR".equals(kind) && !"OUTFIT".equals(kind)
                || !StudioCatalogService.identifier(key)) throw invalid();
    }

    private static ApiException invalid() {
        return new ApiException(400, "VALIDATION_ERROR", "图库参数不正确");
    }
}
