package cc.riskswap.lookmate.service;

import static cc.riskswap.lookmate.common.model.param.RecommendationParameters.*;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.dto.PageDto;
import cc.riskswap.lookmate.common.model.dto.RecommendedPageDto;
import cc.riskswap.lookmate.common.model.param.*;
import cc.riskswap.lookmate.dao.entity.CatalogFavoriteRow;
import cc.riskswap.lookmate.dao.mapper.*;
import cc.riskswap.lookmate.dao.mapper.RecommendedCatalogMapper.Filter;
import cc.riskswap.lookmate.dao.mapper.RecommendedCatalogMapper.Item;
import java.time.ZoneOffset;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class RecommendedCatalogService {
    private final RecommendationService preferences;
    private final RecommendedCatalogMapper mapper;
    private final CatalogFavoriteMapper favorites;
    private final CatalogService catalogs;
    private final StudioCatalogService studio;
    private final HairstyleCatalogService hair;
    private final OutfitInspirationCatalogService outfits;
    private final PlatformCatalogAssetService images;
    private final String release;
    private final TransactionTemplate read;

    public RecommendedCatalogService(
            RecommendationService preferences,
            RecommendedCatalogMapper mapper,
            CatalogFavoriteMapper favorites,
            CatalogService catalogs,
            StudioCatalogService studio,
            HairstyleCatalogService hair,
            OutfitInspirationCatalogService outfits,
            PlatformCatalogAssetService images,
            @Value("${lookmate.recommend.release:lm1}") String release,
            PlatformTransactionManager transactions) {
        this.preferences = preferences;
        this.mapper = mapper;
        this.favorites = favorites;
        this.catalogs = catalogs;
        this.studio = studio;
        this.hair = hair;
        this.outfits = outfits;
        this.images = images;
        this.release = release;
        read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    private record Slice(
            long batch, long total, List<Item> items, Map<String, CatalogFavoriteRow> badges) {}

    public RecommendedPageDto list(
            Long user, String kind, CatalogQuery query, RecommendationQuery choice) {
        if (!KINDS.contains(kind)
                || choice.range() != null && !Set.of("all", "favorites").contains(choice.range()))
            throw invalid();
        Long person = RecordParameters.id(choice.personId());
        int page = RecordParameters.page(query.page(), 1, Integer.MAX_VALUE);
        int size = RecordParameters.page(query.pageSize(), 20, 100);
        if ((choice.release() == null) != (choice.batch() == null)
                || page > 1 && choice.batch() == null) throw invalid();
        var slice =
                Objects.requireNonNull(
                        read.execute(
                                status -> {
                                    var profile = preferences.requireProfile(user, person);
                                    long batch = batch(user, person, profile, choice);
                                    Filter f = filter(user, person, batch, kind, query, choice);
                                    if (!mapper.published(release, kind)) throw notReady();
                                    long total = mapper.count(f);
                                    long offset = (page - 1L) * size;
                                    if (offset >= total)
                                        return new Slice(batch, total, List.of(), Map.of());
                                    var items = mapper.page(f, size, offset);
                                    var keys = items.stream().map(Item::catalogKey).toList();
                                    var badges =
                                            favorites.findPage(user, kind, keys).stream()
                                                    .collect(
                                                            Collectors.toMap(
                                                                    CatalogFavoriteRow
                                                                            ::getCatalogKey,
                                                                    Function.identity()));
                                    return new Slice(batch, total, items, badges);
                                }));
        // Resolve only this page's immutable versions. Leave image I/O outside the read snapshot.
        var rows =
                slice.items().stream()
                        .map(i -> display(kind, i, slice.badges().get(i.catalogKey())))
                        .toList();
        var result = images.withThumbnails(kind, new PageDto<>(rows, page, size, slice.total()));
        return new RecommendedPageDto(
                result.getItems(),
                page,
                size,
                slice.total(),
                release,
                Long.toString(slice.batch()));
    }

    private long batch(
            Long user,
            Long person,
            RecommendationMapper.Profile profile,
            RecommendationQuery choice) {
        if (choice.batch() == null) {
            return profile != null && release.equals(profile.rankRelease())
                    ? profile.rankBatch()
                    : 0;
        }
        if (!release.equals(choice.release())) throw expired();
        long batch = PersonParameters.version(choice.batch());
        // A client that started with the default order must keep it after a first publication.
        if (batch != 0
                && (profile == null
                        || !release.equals(profile.rankRelease())
                        || batch > profile.rankBatch()
                        || !mapper.validBatch(user, person, batch, release))) throw expired();
        return batch;
    }

    private Filter filter(
            Long user,
            Long person,
            long batch,
            String kind,
            CatalogQuery query,
            RecommendationQuery choice) {
        var counts = CatalogSelections.participants(query.participants());
        var channels = CatalogSelections.codes(choice.channel(), CHANNELS::contains);
        boolean isHair = kind.equals("HAIR"),
                isOutfit = kind.equals("OUTFIT"),
                isPose = kind.equals("POSE");
        if ((isHair || isOutfit) && counts.stream().anyMatch(count -> count != 1)
                || !isHair
                        && (query.length() != null
                                || query.bangs() != null
                                || query.texture() != null)
                || !isOutfit && query.occasion() != null
                || !isPose && query.sceneKey() != null
                || !isOutfit && !isPose && query.style() != null) throw invalid();

        List<String> categories;
        List<String> occasions = List.of();
        if (isHair) {
            categories =
                    CatalogSelections.codes(
                            CatalogService.category(query, query.length()),
                            HairstyleCatalogService.LENGTHS::contains);
        } else if (isOutfit) {
            categories = List.of();
            occasions =
                    CatalogSelections.codes(
                            CatalogService.category(query, query.occasion()),
                            OutfitInspirationCatalogService.OCCASIONS::contains);
        } else {
            categories =
                    CatalogSelections.codes(query.category(), StudioCatalogService::identifier);
        }
        var styles =
                CatalogSelections.codes(
                        query.style(),
                        isOutfit
                                ? OutfitInspirationCatalogService.STYLES::contains
                                : StudioCatalogService.POSE_STYLES::contains);
        var bangs = CatalogSelections.codes(query.bangs(), HairstyleCatalogService.BANGS::contains);
        var textures =
                CatalogSelections.codes(
                        query.texture(), HairstyleCatalogService.TEXTURES::contains);
        String scenePath = null;
        if (query.sceneKey() != null) {
            if (!StudioCatalogService.identifier(query.sceneKey())
                    || studio.current("SCENE", query.sceneKey()).isEmpty()) throw invalid();
            scenePath = "$.\"" + query.sceneKey() + "\"";
        }
        // Without an explicit range, cast size alone is the studio context, not a user filter.
        boolean featured =
                choice.range() == null
                        && channels.isEmpty()
                        && categories.isEmpty()
                        && occasions.isEmpty()
                        && styles.isEmpty()
                        && bangs.isEmpty()
                        && textures.isEmpty();
        return new Filter(
                user,
                person,
                batch,
                release,
                kind,
                counts,
                scenePath,
                channels,
                categories,
                occasions,
                styles,
                bangs,
                textures,
                featured,
                "favorites".equals(choice.range()));
    }

    private Map<String, Object> display(String kind, Item item, CatalogFavoriteRow badge) {
        var key = item.catalogKey();
        if (kind.equals("HAIR") || kind.equals("OUTFIT")) {
            var source =
                    kind.equals("HAIR")
                            ? hair.currentAvailable(key)
                            : OutfitInspirationCatalogService.safeReference(
                                    outfits.currentAvailable(key));
            if (source == null || !item.catalogVersion().equals(source.get("version")))
                throw notReady();
            var row = CatalogService.professional(kind, source);
            row.put("availability", "AVAILABLE");
            row.put("favorited", badge != null);
            row.put(
                    "favoritedAt",
                    badge == null
                            ? null
                            : badge.getCreatedAt().toInstant(ZoneOffset.UTC).toString());
            return row;
        }
        var material =
                studio.current(kind, key)
                        .filter(m -> item.catalogVersion().equals(m.version()))
                        .orElseThrow(RecommendedCatalogService::notReady);
        var row = catalogs.display(material, badge, null);
        if (item.tier() != null) row.put("recommended", item.tier() < 2);
        return row;
    }

    private static ApiException expired() {
        return new ApiException(409, "RECOMMENDATION_EXPIRED", "推荐列表已更新，请刷新");
    }

    private static ApiException notReady() {
        return new ApiException(503, "CATALOG_NOT_READY", "推荐目录尚未就绪，请查看全部素材");
    }
}
