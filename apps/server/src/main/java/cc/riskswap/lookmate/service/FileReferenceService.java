package cc.riskswap.lookmate.service;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.dao.entity.FileAssetRow;
import cc.riskswap.lookmate.dao.mapper.DressMapper;
import cc.riskswap.lookmate.dao.mapper.FileMapper;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
public class FileReferenceService {
    private final FileMapper files;
    private final DressMapper dresses;
    private final ObjectMapper json;

    /** The caller locks the account, the active person and every affected file in ID order. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void retain(
            Long user,
            Long fileId,
            String scope,
            Long personId,
            String ownerType,
            Long ownerId,
            String role,
            int position) {
        var file = files.lock(user, fileId);
        if (file == null || !Objects.equals(personId, file.getPersonId()))
            throw new ApiException(404, "FILE_NOT_FOUND", "图片文件不存在");
        if (scope == null || !scope.equals(file.getScope()) || !usable(file))
            throw new ApiException(409, "FILE_NOT_USABLE", "图片用途不符或不可用");
        if ("TEMP".equals(file.getStatus())) dresses.bindFile(user, fileId);
        files.addReference(user, fileId, ownerType, ownerId, role, position);
    }

    static boolean usable(FileAssetRow file) {
        return Set.of("TEMP", "READY").contains(file.getStatus())
                && file.getCleanupAfter() == null
                && (!"TEMP".equals(file.getStatus()) || file.getExpiresAt() != null)
                && (file.getExpiresAt() == null || file.getExpiresAt().isAfter(file.getDbNow()))
                && file.getSizeBytes() != null
                && file.getSizeBytes() >= 1
                && file.getSizeBytes() <= 20L * 1024 * 1024
                && file.getMimeType() != null
                && Set.of("image/jpeg", "image/png", "image/webp").contains(file.getMimeType());
    }

    /** Remove the business pointer first so release can see the last reference disappear. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void unlink(
            Long user, Long fileId, String ownerType, Long ownerId, String role, int position) {
        files.removeReference(user, fileId, ownerType, ownerId, role, position);
        release(user, fileId);
    }

    /** Called after unlinking in the transaction holding the account lock. */
    void release(Long user, Long asset) {
        if (files.hasDirectReference(user, asset)) return;
        // A recognition can outlive its source. Keep a durable recheck while it holds the file.
        files.scheduleCleanup(user, asset, recognitionHolds(user, asset) ? 60 : 0);
    }

    boolean recognitionHolds(Long user, Long asset) {
        for (String snapshot : files.recognitionReferences(user)) {
            var root = json.readTree(snapshot);
            var images = root.path("images");
            if (root.path("schemaVersion").asInt() != 1 || !images.isArray()) return true;
            for (var image : images) {
                var id = image.path("assetId");
                if (!id.isString()
                        || !id.asText().matches("[1-9][0-9]*")
                        || id.asText().equals(asset.toString())) return true;
            }
        }
        return false;
    }

    /** Every mutation locks the account first, then the union of old/new assets in ID order. */
    void lockOutfitAssets(Long user, Collection<Long> oldAssets, Map<Long, Long> owners) {
        var all = new TreeSet<>(oldAssets);
        all.addAll(owners.keySet());
        for (Long asset : all) {
            var file = files.lock(user, asset);
            if (!owners.containsKey(asset)) continue;
            // A generated output belongs to the account. A borrowed garment retains its owner.
            Long owner = owners.get(asset);
            String scope = owner == null ? "OUTPUT" : "DRESS";
            if (file == null
                    || !Objects.equals(owner, file.getPersonId())
                    || !scope.equals(file.getScope()))
                throw new ApiException(404, "FILE_NOT_FOUND", "搭配图片不存在");
            if (!"READY".equals(file.getStatus()) || !usable(file))
                throw new ApiException(409, "FILE_NOT_USABLE", "搭配图片尚未就绪或已失效");
        }
    }
}
