package cc.riskswap.lookmate.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import cc.riskswap.lookmate.config.AssetProperties;
import cc.riskswap.lookmate.config.GenerationProperties;
import cc.riskswap.lookmate.dao.mapper.StagingMapper;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class GenerationStagingCleanupTest {
    @TempDir Path directory;
    final GenerationProperties properties = new GenerationProperties();
    final AssetProperties assets = new AssetProperties();
    final StagingMapper staging = mock(StagingMapper.class);
    final GenerationStagingCleanup cleanup =
            new GenerationStagingCleanup(properties, assets, staging);

    @BeforeEach
    void start() {
        properties.setStagingDirectory(directory.toString());
    }

    @AfterEach
    void close() {
        cleanup.close();
    }

    @Test
    void failedPublicationRemovesItsTemporaryFileOnly() throws IOException {
        Path target = Files.createDirectory(directory.resolve("1-2.image"));
        Path nested = Files.createFile(target.resolve("keep"));
        assertThatIOException()
                .isThrownBy(() -> GenerationStaging.writeDurable(target, new byte[16], 16));
        assertThat(directory.resolve("1-2.image.tmp")).doesNotExist();
        assertThat(nested).exists();

        Path link = Files.createSymbolicLink(directory.resolve("1-3.image.tmp"), nested);
        assertThatIOException()
                .isThrownBy(
                        () ->
                                GenerationStaging.writeDurable(
                                        directory.resolve("1-3.image"), new byte[16], 16));
        assertThat(Files.isSymbolicLink(link)).isTrue();
        assertThat(Files.size(nested)).isZero();
    }

    @Test
    void onlyExpiredFilesOfUnownedTerminalOrRemovedShotsAreReleased() throws IOException {
        var live = List.of("UNKNOWN", "READY", "SAVING", "GENERATING", "WAITING_PLAN", "OTHER");
        List<StagingMapper.Shot> rows = new ArrayList<>();
        for (int i = 0; i < live.size(); i++) {
            rows.add(new StagingMapper.Shot(i + 1L, 1L, live.get(i), null));
        }
        rows.add(new StagingMapper.Shot(7L, 2L, "SUCCEEDED", null));
        rows.add(new StagingMapper.Shot(8L, 1L, "FAILED", "owned"));
        rows.add(new StagingMapper.Shot(9L, 1L, "SUCCEEDED", null));
        rows.add(new StagingMapper.Shot(10L, 1L, "FAILED", null));
        List<Path> files = new ArrayList<>();
        for (int i = 1; i <= 11; i++) files.add(old(i, "image"));
        when(staging.shots(anySet())).thenReturn(rows);
        Path recent = old(12, "manifest.json");
        Files.setLastModifiedTime(recent, FileTime.from(Instant.now()));
        Path other = old(13, "extra");
        Path link = other.resolveSibling("image");
        Files.createSymbolicLink(link, other);
        properties.setStagingCleanupBatchSize(128);
        cleanup.sweep();
        for (int i = 0; i < 8; i++) assertThat(files.get(i)).exists();
        for (int i = 8; i < 11; i++) assertThat(files.get(i)).doesNotExist();
        assertThat(recent).exists();
        assertThat(other).exists();
        assertThat(Files.isSymbolicLink(link)).isTrue();
    }

    @Test
    void boundedSweepRetriesAfterDatabaseFailureAndSkipsMaintenance() throws IOException {
        Path target = old(42, "image.tmp");
        properties.setStagingCleanupBatchSize(1);
        assets.setMaintenance(true);
        cleanup.sweep();
        verifyNoInteractions(staging);
        assets.setMaintenance(false);
        when(staging.shots(anySet())).thenThrow(new IllegalStateException()).thenReturn(List.of());
        for (int i = 0; i < 4; i++) cleanup.sweep();
        assertThatThrownBy(cleanup::sweep).isInstanceOf(IllegalStateException.class);
        assertThat(target).exists();
        for (int i = 0; i < 5; i++) cleanup.sweep();
        assertThat(target).doesNotExist();
    }

    private Path old(int shot, String name) throws IOException {
        var path =
                Files.createDirectories(
                                directory.resolve("studio/1/" + shot + "/" + UUID.randomUUID()))
                        .resolve(name);
        return Files.setLastModifiedTime(Files.createFile(path), FileTime.from(Instant.EPOCH));
    }
}
