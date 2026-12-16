package cc.riskswap.lookmate.service;

import cc.riskswap.lookmate.config.AssetProperties;
import cc.riskswap.lookmate.config.GenerationProperties;
import cc.riskswap.lookmate.dao.mapper.StagingMapper;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@Slf4j
public class GenerationStagingCleanup {
    private static final Set<String> FILES =
            Set.of("image", "image.tmp", "manifest.json", "manifest.json.tmp");
    private static final Set<String> TERMINAL = Set.of("SUCCEEDED", "FAILED", "SKIPPED");
    private final GenerationProperties properties;
    private final AssetProperties assets;
    private final StagingMapper staging;
    private Stream<Path> paths;
    private Iterator<Path> entries;

    private record Candidate(Path path, long group, long shot) {}

    public synchronized void sweep() {
        Path base = GenerationStaging.directory(properties);
        Path root = base.resolve("studio");
        if (assets.isMaintenance()
                || Files.isSymbolicLink(base)
                || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            close();
            return;
        }
        Instant cutoff =
                Instant.now().minusSeconds(Math.max(1, properties.getStagingCleanupGraceSeconds()));
        List<Candidate> candidates = new ArrayList<>();
        try {
            if (paths == null) {
                paths = Files.walk(root, 4);
                entries = paths.iterator();
            }
            int limit = Math.clamp(properties.getStagingCleanupBatchSize(), 1, 512);
            for (int i = 0; i < limit && entries.hasNext(); i++) {
                Path path = entries.next();
                Path relative = root.relativize(path);
                if (relative.getNameCount() != 4
                        || !FILES.contains(path.getFileName().toString())
                        || !old(root, path, cutoff)) continue;
                String group = relative.getName(0).toString(),
                        shot = relative.getName(1).toString();
                String token = relative.getName(2).toString();
                try {
                    if (!UUID.fromString(token).toString().equals(token)
                            || !group.matches("[1-9][0-9]{0,18}")
                            || !shot.matches("[1-9][0-9]{0,18}")) continue;
                    candidates.add(
                            new Candidate(path, Long.parseLong(group), Long.parseLong(shot)));
                } catch (IllegalArgumentException invalid) {
                    // Unknown paths and out-of-range IDs are never staging candidates.
                }
            }
            if (!entries.hasNext()) close();
        } catch (IOException | UncheckedIOException failure) {
            close();
            log.warn("Staging scan deferred: type={}", failure.getClass().getSimpleName());
            return;
        }
        if (candidates.isEmpty()) return;
        var ids = new HashSet<Long>();
        for (var file : candidates) ids.add(file.shot());
        var shots = new HashMap<Long, StagingMapper.Shot>();
        for (var row : staging.shots(ids)) shots.put(row.id(), row);
        for (var file : candidates) {
            // IDs are never reused. A missing row was already removed by lifecycle cleanup.
            var row = shots.get(file.shot());
            if (row != null
                    && (row.groupId() != file.group()
                            || row.attemptToken() != null
                            || !TERMINAL.contains(row.status()))) continue;
            try {
                if (!old(root, file.path(), cutoff)) continue;
                Files.deleteIfExists(file.path());
                for (var dir = file.path().getParent(); !dir.equals(root); dir = dir.getParent()) {
                    try {
                        Files.deleteIfExists(dir);
                    } catch (DirectoryNotEmptyException stillUsed) {
                        break;
                    }
                }
            } catch (IOException failure) {
                log.warn(
                        "Staging removal deferred: shot={}, type={}",
                        file.shot(),
                        failure.getClass().getSimpleName());
            }
        }
    }

    private static boolean old(Path root, Path path, Instant cutoff) throws IOException {
        for (var dir = path.getParent(); ; dir = dir.getParent()) {
            if (Files.isSymbolicLink(dir)) return false;
            if (dir.equals(root)) break;
        }
        return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                && !Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS)
                        .toInstant()
                        .isAfter(cutoff);
    }

    @PreDestroy
    public synchronized void close() {
        if (paths != null) paths.close();
        paths = null;
        entries = null;
    }
}
