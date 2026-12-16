package cc.riskswap.lookmate.service;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.dto.*;
import cc.riskswap.lookmate.common.model.param.RecordParameters;
import cc.riskswap.lookmate.dao.entity.CollectionRow;
import cc.riskswap.lookmate.dao.mapper.DesignLifecycleMapper;
import cc.riskswap.lookmate.dao.mapper.RecordsMapper;
import java.text.Normalizer;
import java.time.ZoneOffset;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class RecordsService {

    private final RecordsMapper records;
    private final DesignLifecycleMapper designs;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageDto<FavoriteDto> favorites(
            Long userId, String pageValue, String sizeValue, String collectionValue) {
        int page = RecordParameters.page(pageValue, 1, Integer.MAX_VALUE);
        int size = RecordParameters.page(sizeValue, 20, 100);
        Long collectionId = collectionValue == null ? null : RecordParameters.id(collectionValue);
        if (collectionId != null) requireCollection(userId, collectionId);
        var rows = records.favorites(userId, collectionId, size, offset(page, size));
        long total = records.favoriteCount(userId, collectionId);
        if (rows.isEmpty()) return new PageDto<>(List.of(), page, size, total);

        var byId = new java.util.LinkedHashMap<Long, FavoriteDto>();
        for (var favorite : rows) byId.put(Long.valueOf(favorite.getId()), favorite);
        var ids = List.copyOf(byId.keySet());
        for (var shot : records.shots(userId, ids))
            byId.get(Long.valueOf(shot.favoriteId())).getShots().add(shot);
        for (var item : records.memberships(userId, ids))
            byId.get(item.getFavoriteId())
                    .getCollectionIds()
                    .add(item.getCollectionId().toString());
        return new PageDto<>(rows, page, size, total);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageDto<CollectionDto> collections(Long userId, String pageValue, String sizeValue) {
        int page = RecordParameters.page(pageValue, 1, Integer.MAX_VALUE);
        int size = RecordParameters.page(sizeValue, 20, 100);
        return new PageDto<>(
                records.collections(userId, size, offset(page, size)).stream()
                        .map(this::collectionDto)
                        .toList(),
                page,
                size,
                records.collectionCount(userId));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public CollectionDto collection(Long userId, String idValue) {
        return collectionDto(requireCollection(userId, RecordParameters.id(idValue)));
    }

    @Transactional
    public void setFavorite(Long user, String groupValue, String shotValue, boolean add) {
        Long group = RecordParameters.id(groupValue);
        Long shot = shotValue == null ? null : RecordParameters.id(shotValue);
        lockUser(user);
        var design = designs.lock(user, group);
        if (design == null || design.hidden())
            throw new ApiException(404, "DESIGN_NOT_FOUND", "设计记录不存在");
        if (shot != null && !designs.hasShot(user, group, shot))
            throw new ApiException(404, "SHOT_NOT_FOUND", "图片不存在");
        if (!designs.hasOutput(user, group, shot))
            throw new ApiException(409, "ACTION_NOT_ALLOWED", "请先生成可见的成功图片");
        String type = shot == null ? "GROUP" : "SHOT";
        Long target = shot == null ? group : shot;
        Long id = records.favoriteId(user, type, target);
        if (add && id == null) records.createFavorite(user, type, target);
        if (!add && id != null) {
            records.deleteFavoriteItems(user, id);
            records.deleteFavorite(user, id);
        }
    }

    @Transactional
    public CollectionDto createCollection(Long userId, String rawName) {
        String name = normalizeName(rawName);
        lockUser(userId);
        requireUniqueName(userId, name, 0L);
        var row = new CollectionRow();
        row.setName(name);
        records.createCollection(userId, row);
        return collectionDto(requireCollection(userId, row.getId()));
    }

    @Transactional
    public CollectionDto renameCollection(
            Long userId, String idValue, String rawName, String rawVersion) {
        Long id = RecordParameters.id(idValue);
        String name = normalizeName(rawName);
        Long version = version(rawVersion);
        lockUser(userId);
        var row = requireCollection(userId, id);
        if (!version.equals(row.getVersion()) || version == Long.MAX_VALUE) throw versionConflict();
        requireUniqueName(userId, name, id);
        if (records.renameCollection(userId, id, name, version) != 1) throw versionConflict();
        return collectionDto(requireCollection(userId, id));
    }

    @Transactional
    public void deleteCollection(Long userId, String idValue) {
        Long id = RecordParameters.id(idValue);
        lockUser(userId);
        requireCollection(userId, id);
        records.deleteCollectionItems(userId, id);
        records.deleteCollection(userId, id);
    }

    @Transactional
    public void membership(Long userId, String collectionValue, String favoriteValue, boolean add) {
        Long collectionId = RecordParameters.id(collectionValue);
        Long favoriteId = RecordParameters.id(favoriteValue);
        lockUser(userId);
        requireCollection(userId, collectionId);
        var favorite = records.favorite(userId, favoriteId);
        if (favorite == null) throw new ApiException(404, "FAVORITE_NOT_FOUND", "收藏不存在");
        if (add) {
            if (records.membership(userId, collectionId, favoriteId) == null)
                records.addItem(userId, collectionId, favoriteId);
        } else records.removeItem(userId, collectionId, favoriteId);
    }

    private void lockUser(Long userId) {
        if (records.lockUser(userId) == null)
            throw new ApiException(401, "UNAUTHENTICATED", "请先登录");
    }

    private CollectionRow requireCollection(Long userId, Long id) {
        var row = records.collection(userId, id);
        if (row == null) throw new ApiException(404, "COLLECTION_NOT_FOUND", "收藏夹不存在");
        return row;
    }

    private void requireUniqueName(Long userId, String name, Long excludedId) {
        if (records.duplicateName(userId, name, excludedId) != null)
            throw new ApiException(409, "COLLECTION_NAME_EXISTS", "已有同名收藏夹");
    }

    private CollectionDto collectionDto(CollectionRow row) {
        return new CollectionDto(
                row.getId().toString(),
                row.getName(),
                row.getVersion().toString(),
                row.getCreatedAt().toInstant(ZoneOffset.UTC).toString(),
                row.getUpdatedAt().toInstant(ZoneOffset.UTC).toString());
    }

    static String normalizeName(String raw) {
        if (raw == null) throw validation();
        int start = 0;
        int end = raw.length();
        while (start < end && whitespace(raw.codePointAt(start)))
            start += Character.charCount(raw.codePointAt(start));
        while (end > start && whitespace(raw.codePointBefore(end)))
            end -= Character.charCount(raw.codePointBefore(end));
        String name = Normalizer.normalize(raw.substring(start, end), Normalizer.Form.NFC);
        if (name.isEmpty() || name.codePointCount(0, name.length()) > 64) throw validation();
        return name;
    }

    private static boolean whitespace(int codePoint) {
        return Character.isWhitespace(codePoint)
                || Character.isSpaceChar(codePoint)
                || codePoint == 0x85;
    }

    private static Long version(String raw) {
        if (raw == null || !raw.matches("[0-9]{1,19}")) throw validation();
        try {
            return Long.valueOf(raw);
        } catch (NumberFormatException error) {
            throw validation();
        }
    }

    private static ApiException validation() {
        return new ApiException(400, "VALIDATION_ERROR", "收藏夹名称或版本不合法");
    }

    private static ApiException versionConflict() {
        return new ApiException(409, "VERSION_CONFLICT", "收藏夹已更新，请刷新后重试");
    }

    private static long offset(int page, int size) {
        return ((long) page - 1) * size;
    }
}
