package cc.riskswap.lookmate.service;

import cc.riskswap.lookmate.config.GenerationProperties;
import cc.riskswap.lookmate.dao.entity.FileAssetRow;
import cc.riskswap.lookmate.dao.entity.StudioExecutionRow;
import cc.riskswap.lookmate.integration.storage.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
class StudioExecutionStaging {
    private final GenerationProperties properties;
    private final GeneratedImageValidator validator;
    private final ObjectStorage storage;
    private final ObjectMapper json;

    private record Manifest(String bucket, String objectKey, int size, String sha256) {}

    private Path path(StudioExecutionRow row) {
        return GenerationStaging.directory(properties)
                .resolve("studio")
                .resolve(row.getGroupId().toString())
                .resolve(row.getShotId().toString())
                .resolve(UUID.fromString(row.getImageToken()).toString());
    }

    private Manifest manifest(StudioExecutionRow row, GeneratedImageValidator.Validated image)
            throws Exception {
        String ext =
                switch (image.mimeType()) {
                    case "image/png" -> ".png";
                    case "image/webp" -> ".webp";
                    default -> ".jpg";
                };
        String key =
                "generated/studio/"
                        + row.getUserId()
                        + "/"
                        + row.getGroupId()
                        + "/"
                        + row.getShotId()
                        + "/"
                        + row.getImageToken()
                        + ext;
        return new Manifest(
                storage.bucket(),
                key,
                image.bytes().length,
                HexFormat.of()
                        .formatHex(MessageDigest.getInstance("SHA-256").digest(image.bytes())));
    }

    private GeneratedImageValidator.Validated validateOutput(byte[] bytes) throws IOException {
        var image = validator.validate(bytes);
        if (image.width() * 4L != image.height() * 3L) {
            throw new InvalidImageException("工作室成图画幅必须为 3:4");
        }
        return image;
    }

    void stage(StudioExecutionRow row, byte[] bytes, int limit) throws Exception {
        if (bytes == null || bytes.length > limit) throw new InvalidImageException("图片超过大小限制");
        var image = validateOutput(bytes);
        var dir = Files.createDirectories(path(row));
        GenerationStaging.writeDurable(dir.resolve("image"), bytes, limit);
        GenerationStaging.writeDurable(
                dir.resolve("manifest.json"), json.writeValueAsBytes(manifest(row, image)), 4096);
    }

    boolean published(StudioExecutionRow row) {
        return row.getImageToken() != null
                && Files.isRegularFile(path(row).resolve("manifest.json"));
    }

    FileAssetRow upload(StudioExecutionRow row) throws Exception {
        Path dir = path(row);
        var path = dir.resolve("image");
        if (Files.size(path) > GeneratedImageValidator.MAX_BYTES)
            throw new InvalidImageException("图片超过大小限制");
        var image = validateOutput(Files.readAllBytes(path));
        Manifest expected = manifest(row, image);
        if (!expected.equals(
                json.readValue(Files.readAllBytes(dir.resolve("manifest.json")), Manifest.class)))
            throw new InvalidImageException("暂存校验失败");
        String key = expected.objectKey();
        if (storage.stat(expected.bucket(), key) == null)
            storage.put(expected.bucket(), key, image.bytes(), image.mimeType());
        else if (!MessageDigest.isEqual(
                image.bytes(), storage.read(expected.bucket(), key, expected.size())))
            throw new IOException("存储内容不一致");
        var f = new FileAssetRow();
        f.setUserId(row.getUserId());
        f.setBucket(expected.bucket());
        f.setStorageKey(key);
        f.setMimeType(image.mimeType());
        f.setSizeBytes((long) expected.size());
        f.setWidth(image.width());
        f.setHeight(image.height());
        return f;
    }

    void remove(StudioExecutionRow row) throws IOException {
        Path dir = path(row);
        Files.deleteIfExists(dir.resolve("manifest.json"));
        Files.deleteIfExists(dir.resolve("image"));
        Files.deleteIfExists(dir);
        Files.deleteIfExists(dir.getParent());
        Files.deleteIfExists(dir.getParent().getParent());
    }
}
