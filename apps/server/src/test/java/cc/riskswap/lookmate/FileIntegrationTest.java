package cc.riskswap.lookmate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.filter.AuthGuardFilter;
import cc.riskswap.lookmate.common.model.dto.AccountDto;
import cc.riskswap.lookmate.common.model.param.FileUploadParam;
import cc.riskswap.lookmate.config.AssetProperties;
import cc.riskswap.lookmate.config.GenerationProperties;
import cc.riskswap.lookmate.dao.entity.FileAssetRow;
import cc.riskswap.lookmate.dao.mapper.DressMapper;
import cc.riskswap.lookmate.dao.mapper.FileMapper;
import cc.riskswap.lookmate.dao.mapper.StagingMapper;
import cc.riskswap.lookmate.integration.storage.ObjectStorage;
import cc.riskswap.lookmate.service.AccountAvatarService;
import cc.riskswap.lookmate.service.FileReferenceService;
import cc.riskswap.lookmate.service.FileService;
import cc.riskswap.lookmate.service.GenerationStagingCleanup;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.stubbing.Answer;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

@EnabledIfEnvironmentVariable(named = "LOOKMATE_INTEGRATION", matches = "true")
@SpringBootTest
@org.springframework.test.context.bean.override.mockito.MockitoBean(
        types = {
            cc.riskswap.lookmate.scheduler.AssetScheduler.class,
            cc.riskswap.lookmate.scheduler.RecognitionScheduler.class,
            cc.riskswap.lookmate.scheduler.GenerationScheduler.class
        })
class FileIntegrationTest {
    static final long USER = -911, OTHER = -912;
    @Autowired FileService service;
    @Autowired StagingMapper staging;
    @Autowired WebApplicationContext context;
    @Autowired FileReferenceService references;
    @Autowired TransactionTemplate tx;
    @Autowired DressMapper dresses;
    @Autowired AccountAvatarService avatars;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean FileMapper files;
    @Autowired JdbcTemplate db;
    @Autowired SqlSessionTemplate sqlSession;
    @Autowired AssetProperties properties;
    @MockitoBean ObjectStorage storage;

    @BeforeEach
    void setup() {
        clean();
        properties.setPendingLimit(100);
        properties.setUserPendingLimit(20);
        for (long id : new long[] {USER, OTHER})
            db.update(
                    "INSERT INTO user(id,username,password_hash,created_at,updated_at) VALUES(?,?,'test',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                    id,
                    "filetest" + -id);
        Answer<List<FileAssetRow>> ownedCandidates =
                inv ->
                        db
                                .queryForList(
                                        "SELECT id FROM file_asset WHERE user_id=? AND id>? AND id<=? AND (status='DELETING' OR expires_at<UTC_TIMESTAMP(3) OR cleanup_after<=UTC_TIMESTAMP(3)) ORDER BY id LIMIT ?",
                                        Long.class,
                                        USER,
                                        inv.<Long>getArgument(0),
                                        inv.<Long>getArgument(1),
                                        inv.<Integer>getArgument(2))
                                .stream()
                                .map(id -> files.find(USER, id))
                                .toList();
        doAnswer(ownedCandidates).when(files).garbage(anyLong(), anyLong(), anyInt());
        doAnswer(ownedCandidates).when(files).garbageById(anyLong(), anyLong(), anyInt());
        when(storage.available()).thenReturn(true);
        when(storage.bucket()).thenReturn("test");
        when(storage.uploadUrl()).thenReturn("https://upload.example");
        when(storage.uploadToken(anyString(), anyLong(), anyLong())).thenReturn("scoped-token");
        when(storage.thumbnailUrl(anyString(), anyString(), anyLong()))
                .thenReturn("https://private.example/signed");
    }

    @AfterEach
    void clean() {
        db.update("DELETE FROM design_shot WHERE user_id IN (?,?)", USER, OTHER);
        db.update("DELETE FROM file_reference WHERE user_id IN (?,?)", USER, OTHER);
        db.update("DELETE FROM person_photo WHERE user_id IN (?,?)", USER, OTHER);
        db.update("DELETE FROM person WHERE user_id IN (?,?)", USER, OTHER);
        db.update("DELETE FROM dress_recognition WHERE user_id IN (?,?)", USER, OTHER);
        db.update("DELETE FROM outfit WHERE user_id IN (?,?)", USER, OTHER);
        db.update("DELETE FROM file_asset WHERE user_id IN (?,?)", USER, OTHER);
        db.update("DELETE FROM user WHERE id IN (?,?)", USER, OTHER);
    }

    private String upload() {
        var p = new FileUploadParam();
        p.setOriginalName("shirt.png");
        p.setSizeBytes(100L);
        p.setMimeType("image/png");
        p.setScope("AVATAR");
        return (String) service.authorize(USER, p).get("fileId");
    }

    private Long person() {
        db.update(
                "INSERT INTO person(user_id,client_request_id,create_hash,name,created_at,updated_at) VALUES(?,UUID(),RANDOM_BYTES(32),'test',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                USER);
        return db.queryForObject("SELECT id FROM person WHERE user_id=?", Long.class, USER);
    }

    private FileUploadParam scoped(String scope, Long person) {
        var p =
                FileUploadParam.parse(
                        """
                {"scope":"%s","originalName":"image.jpg","mimeType":"image/jpeg","sizeBytes":100}
                """
                                .formatted(scope));
        if (person != null) p.setPersonId(person.toString());
        return p;
    }

    @Test
    void retiredPhotoAndUploadRoutesCannotIssueCredentialsOrBindFiles() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).build();
        var account = new AccountDto(Long.toString(USER), "test", null);
        for (var request :
                List.of(
                        get("/api/photos"),
                        get("/api/photos/slots"),
                        post("/api/photos"),
                        post("/api/photos/slots"),
                        put("/api/profile/default-photos"))) {
            mvc.perform(
                            request.requestAttr(AuthGuardFilter.ACCOUNT, account)
                                    .contentType("application/json")
                                    .content("{}"))
                    .andExpect(status().isNotFound());
        }
        // /files/{id} still defines GET. The old POST is not mapped.
        mvc.perform(
                        post("/api/files/upload-intents")
                                .requestAttr(AuthGuardFilter.ACCOUNT, account)
                                .contentType("application/json")
                                .content(
                                        """
         {"originalName":"image.jpg","mimeType":"image/jpeg","sizeBytes":100}
        """))
                .andExpect(status().isMethodNotAllowed());
        verify(storage, never()).uploadToken(anyString(), anyLong(), anyLong());
        assertThat(files.userPendingCount(USER)).isZero();
    }

    @Test
    void authorizationEndpointRejectsDuplicateKeysAndRequiresConsentBeforeSigning()
            throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).build();
        var account = new AccountDto(Long.toString(USER), "test", null);
        var id = person();
        var endpoint = "/api/files/upload-authorizations";
        String body =
                """
                {"scope":"PERSON_PHOTO","personId":"%d","originalName":"本人.jpg","mimeType":"image/jpeg","sizeBytes":100}
                """
                        .formatted(id);
        mvc.perform(
                        post(endpoint)
                                .requestAttr(AuthGuardFilter.ACCOUNT, account)
                                .contentType("application/json")
                                .content(body.replace("{", "{\"scope\":\"AVATAR\",")))
                .andExpect(status().isBadRequest());
        mvc.perform(
                        post(endpoint)
                                .requestAttr(AuthGuardFilter.ACCOUNT, account)
                                .contentType("application/json")
                                .content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PHOTO_CONSENT_REQUIRED"));
        verify(storage, never()).uploadToken(anyString(), anyLong(), anyLong());
        db.update("UPDATE person SET photo_consent_at=UTC_TIMESTAMP(3) WHERE id=?", id);
        mvc.perform(
                        post(endpoint)
                                .requestAttr(AuthGuardFilter.ACCOUNT, account)
                                .contentType("application/json")
                                .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fileId").isString())
                .andExpect(jsonPath("$.data.token").value("scoped-token"))
                .andExpect(jsonPath("$.data.expiresAt").exists());
        assertThat(
                        db.queryForObject(
                                "SELECT original_name FROM file_asset WHERE user_id=?",
                                String.class,
                                USER))
                .isEqualTo("本人.jpg");
    }

    @Test
    void checksOwnershipConsentAndPurposeBeforeIssuingCredentials() {
        var id = person();
        var photo = scoped("PERSON_PHOTO", id);
        assertThatThrownBy(() -> service.authorize(OTHER, photo))
                .isInstanceOfSatisfying(
                        ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(404));
        assertThatThrownBy(() -> service.authorize(USER, photo))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo("PHOTO_CONSENT_REQUIRED"));
        for (var p :
                List.of(
                        scoped("AVATAR", id),
                        scoped("REFERENCE", id),
                        scoped("PERSON_PHOTO", null),
                        scoped("DRESS", null),
                        scoped("ACCOUNT", null)))
            assertThatThrownBy(() -> service.authorize(USER, p)).isInstanceOf(ApiException.class);
        verify(storage, never()).uploadToken(anyString(), anyLong(), anyLong());
        assertThat(files.userPendingCount(USER)).isZero();
        assertThat(service.authorize(USER, scoped("DRESS", id))).containsKey("token");
        db.update("UPDATE person SET status='ARCHIVED' WHERE id=?", id);
        assertThatThrownBy(() -> service.authorize(USER, scoped("DRESS", id)))
                .isInstanceOfSatisfying(
                        ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(409));
        assertThat(files.userPendingCount(USER)).isOne();
    }

    @Test
    void scopedFilesAreBoundToOnePersonAndKeptUntilFinalRelease() throws Exception {
        var id = person();
        db.update("UPDATE person SET photo_consent_at=UTC_TIMESTAMP(3) WHERE id=?", id);
        String fileId = (String) service.authorize(USER, scoped("PERSON_PHOTO", id)).get("fileId");
        Long file = Long.valueOf(fileId);
        when(storage.stat(anyString(), anyString()))
                .thenReturn(new ObjectStorage.Metadata(100, "image/jpeg"));
        service.complete(USER, fileId);
        assertThat(files.find(USER, file).getPersonId()).isEqualTo(id);
        assertThat(files.find(USER, file).getScope()).isEqualTo("PERSON_PHOTO");
        assertThatThrownBy(() -> avatars.save(USER, file)).isInstanceOf(ApiException.class);

        assertThat(dresses.file(USER, file)).isNull();
        tx.executeWithoutResult(
                status -> {
                    files.lockUser(USER);
                    references.retain(
                            USER, file, "PERSON_PHOTO", id, "PERSON_PHOTO", id, "PORTRAIT", 1);
                    references.retain(
                            USER, file, "PERSON_PHOTO", id, "DESIGN_GROUP", 9L, "INPUT", 1);
                    references.unlink(USER, file, "PERSON_PHOTO", id, "PORTRAIT", 1);
                });
        assertThat(files.find(USER, file).getStatus()).isEqualTo("READY");
        assertThat(files.find(USER, file).getCleanupAfter()).isNull();
        for (var p : List.of(scoped("PERSON_PHOTO", id + 1), scoped("DRESS", id))) {
            assertThatThrownBy(
                            () ->
                                    tx.executeWithoutResult(
                                            status -> {
                                                files.lockUser(USER);
                                                references.retain(
                                                        USER,
                                                        file,
                                                        p.getScope(),
                                                        Long.valueOf(p.getPersonId()),
                                                        "PERSON_PHOTO",
                                                        id,
                                                        "PORTRAIT",
                                                        1);
                                            }))
                    .isInstanceOf(ApiException.class);
        }
        files.scheduleCleanup(USER, file, 0);
        service.cleanup();
        assertThat(files.find(USER, file).getCleanupAfter()).isNull();
        tx.executeWithoutResult(
                status -> {
                    files.lockUser(USER);
                    files.lock(USER, file);
                    references.unlink(USER, file, "DESIGN_GROUP", 9L, "INPUT", 1);
                });
        assertThat(files.find(USER, file).getCleanupAfter()).isNotNull();
        service.cleanup();
        assertThat(files.find(USER, file)).isNull();
    }

    @Test
    void cleanupKeepsRecoverableShotUntilTerminalState(@TempDir Path directory) throws Exception {
        db.update(
                """
                INSERT INTO design_shot(user_id,group_id,position,status,created_at,updated_at)
                VALUES(?,1,1,'UNKNOWN',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """,
                USER);
        var id = db.queryForObject("SELECT id FROM design_shot WHERE user_id=?", Long.class, USER);
        var image =
                Files.createDirectories(
                                directory.resolve("studio/1/" + id + "/" + UUID.randomUUID()))
                        .resolve("image");
        Files.setLastModifiedTime(Files.createFile(image), FileTime.fromMillis(0));
        var config = new GenerationProperties();
        config.setStagingDirectory(directory.toString());
        var cleanup = new GenerationStagingCleanup(config, properties, staging);
        try {
            cleanup.sweep();
            assertThat(image).exists();
            db.update("UPDATE design_shot SET status='FAILED' WHERE user_id=? AND id=?", USER, id);
            cleanup.sweep();
            assertThat(image).doesNotExist();
        } finally {
            cleanup.close();
        }
    }

    @Test
    void cleanupProtectsDirectPhotoAndShotPointersWithoutReferenceRows() throws Exception {
        var person = person();
        long photo = cleanupFile("TEMP", "2000-01-01 00:00:00", null, null);
        long shot = cleanupFile("TEMP", "2000-01-01 00:00:00", null, null);
        db.update(
                """
                INSERT INTO person_photo(user_id,person_id,file_id,angle,position,created_at,updated_at)
                VALUES(?,?,?,'PORTRAIT',1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """,
                USER,
                person,
                photo);
        db.update(
                """
                INSERT INTO design_shot(user_id,group_id,position,status,output_file_id,created_at,updated_at)
                VALUES(?,1,1,'SUCCEEDED',?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """,
                USER,
                shot);
        service.cleanup();
        verify(storage, never()).delete(anyString(), anyString());
        assertThat(files.find(USER, photo)).isNotNull();
        assertThat(files.find(USER, shot)).isNotNull();
    }

    @Test
    void avatarAndReferenceUploadsCannotBecomePersonPhotos() throws Exception {
        var person = person();
        when(storage.stat(anyString(), anyString()))
                .thenReturn(new ObjectStorage.Metadata(100, "image/jpeg"));
        var reference = (String) service.authorize(USER, scoped("REFERENCE", null)).get("fileId");
        for (var file : List.of(upload(), reference)) {
            service.complete(USER, file);
            assertThatThrownBy(
                            () ->
                                    tx.executeWithoutResult(
                                            status -> {
                                                files.lockUser(USER);
                                                references.retain(
                                                        USER,
                                                        Long.valueOf(file),
                                                        "PERSON_PHOTO",
                                                        person,
                                                        "PERSON_PHOTO",
                                                        person,
                                                        "PORTRAIT",
                                                        1);
                                            }))
                    .isInstanceOfSatisfying(
                            ApiException.class,
                            e -> assertThat(e.getCode()).isEqualTo("FILE_NOT_FOUND"));
            assertThat(files.find(USER, Long.valueOf(file)).getStatus()).isEqualTo("TEMP");
        }
        assertThatThrownBy(() -> avatars.save(USER, Long.valueOf(reference)))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void avatarReferenceIsIdempotentAndClearedOnRemoval() throws Exception {
        when(storage.stat(anyString(), anyString()))
                .thenReturn(new ObjectStorage.Metadata(100, "image/jpeg"));
        var file = (String) service.authorize(USER, scoped("AVATAR", null)).get("fileId");
        service.complete(USER, file);
        avatars.save(USER, Long.valueOf(file));
        avatars.save(USER, Long.valueOf(file));
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM file_reference WHERE user_id=? AND file_id=? AND role='AVATAR'",
                                Long.class,
                                USER,
                                file))
                .isOne();
        avatars.save(USER, null);
        assertThat(files.hasDirectReference(USER, Long.valueOf(file))).isFalse();
        service.cleanup();
        assertThat(files.find(USER, Long.valueOf(file))).isNull();
    }

    @Test
    void verifiesActualBytesAndScopesAccess() throws Exception {
        String id = upload();
        when(storage.stat(anyString(), anyString()))
                .thenReturn(new ObjectStorage.Metadata(100, "image/png"));
        var dto = service.complete(USER, id);
        assertThat(dto.getStatus()).isEqualTo("TEMP");
        assertThat(dto.getMimeType()).isEqualTo("image/png");
        assertThat(dto.getWidth()).isNull();
        assertThat(files.find(USER, Long.valueOf(id)).getStorageKey())
                .isEqualTo(files.find(USER, Long.valueOf(id)).getOriginalKey());
        verify(storage, never()).read(anyString(), anyString(), anyInt());
        verify(storage, never()).put(anyString(), anyString(), any(), anyString());
        assertThat(service.access(USER, id, "THUMBNAIL")).containsKey("url");
        assertThatThrownBy(() -> service.access(OTHER, id, "DISPLAY"))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo("FILE_NOT_FOUND"));
        db.update(
                "UPDATE file_asset SET expires_at=DATE_SUB(UTC_TIMESTAMP(3),INTERVAL 1 SECOND) WHERE id=?",
                id);
        assertThatThrownBy(() -> service.access(USER, id, "DISPLAY"))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo("FILE_NOT_USABLE"));
    }

    @Test
    void invalidMetadataAndMissingObjectCanRetry() throws Exception {
        String id = upload();
        when(storage.stat(anyString(), anyString())).thenReturn(null);
        assertThatThrownBy(() -> service.complete(USER, id))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo("UPLOAD_NOT_COMPLETE"));
        when(storage.stat(anyString(), anyString()))
                .thenReturn(new ObjectStorage.Metadata(100, "text/plain"));
        assertThatThrownBy(() -> service.complete(USER, id))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo("VALIDATION_ERROR"));
        assertThat(service.get(USER, id).getStatus()).isEqualTo("UPLOADING");
        when(storage.stat(anyString(), anyString()))
                .thenReturn(new ObjectStorage.Metadata(100, "image/jpeg"));
        assertThat(service.complete(USER, id).getStatus()).isEqualTo("TEMP");
    }

    @Test
    void legacyDerivativesRemainTrackedAndNullLeaseCanBeCleaned() throws Exception {
        String id = upload();
        db.update(
                "UPDATE file_asset SET status='VERIFYING',storage_key='legacy/display',thumbnail_key='legacy/thumb',verification_lease_until=NULL WHERE id=?",
                id);
        when(storage.stat(anyString(), anyString()))
                .thenReturn(new ObjectStorage.Metadata(100, "image/jpeg"));
        service.complete(USER, id);
        var row = files.find(USER, Long.valueOf(id));
        assertThat(row.getStorageKey()).isEqualTo(row.getOriginalKey());
        assertThat(row.getThumbnailKey()).isNull();
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM file_asset WHERE user_id=? AND status='DELETING' AND storage_key='legacy/display' AND thumbnail_key='legacy/thumb'",
                                Long.class,
                                USER))
                .isEqualTo(1L);
        service.complete(USER, id);
        service.cleanup();
        verify(storage).delete("test", "legacy/display");
        verify(storage).delete("test", "legacy/thumb");
        verify(storage, never()).delete("test", row.getOriginalKey());
    }

    @Test
    void cleanupPreservesReferencesAndRetriesDeletion() throws Exception {
        Long personId = person();
        db.update("UPDATE person SET photo_consent_at=UTC_TIMESTAMP(3) WHERE id=?", personId);
        String id =
                (String) service.authorize(USER, scoped("PERSON_PHOTO", personId)).get("fileId");
        db.update(
                "UPDATE file_asset SET expires_at=DATE_SUB(UTC_TIMESTAMP(3),INTERVAL 1 SECOND) WHERE id=?",
                id);
        db.update(
                "INSERT INTO person_photo(user_id,person_id,file_id,angle,position,created_at,updated_at) VALUES(?,?,?,'PORTRAIT',1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                USER,
                personId,
                id);
        service.cleanup();
        assertThat(files.find(USER, Long.valueOf(id))).isNotNull();
        verify(storage, never()).delete(anyString(), anyString());
        db.update("DELETE FROM person_photo WHERE user_id=?", USER);
        doThrow(new java.io.IOException()).when(storage).delete(anyString(), anyString());
        service.cleanup();
        assertThat(files.find(USER, Long.valueOf(id)).getStatus()).isEqualTo("DELETING");
        doNothing().when(storage).delete(anyString(), anyString());
        service.cleanup();
        assertThat(files.find(USER, Long.valueOf(id))).isNull();
    }

    @Test
    void directReferenceIsOwnerScopedWhileCleanupProtectsAnyOwner() throws Exception {
        Long asset = Long.valueOf(upload());
        db.update(
                "UPDATE file_asset SET scope='AVATAR',status='READY',expires_at=NULL,cleanup_after=UTC_TIMESTAMP(3) WHERE id=?",
                asset);
        db.update(
                "INSERT INTO outfit(user_id,person_id,name,source_output_file_id,created_at,updated_at) VALUES(?,1,'source',?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                OTHER,
                asset);
        assertThat(files.hasDirectReference(USER, asset)).isFalse();
        service.cleanup();
        assertThat(files.find(USER, asset).getCleanupAfter()).isNotNull();
        verify(storage, never()).delete(anyString(), anyString());

        db.update("UPDATE user SET avatar_file_id=? WHERE id=?", asset, USER);
        assertThat(files.hasDirectReference(USER, asset)).isTrue();
        service.cleanup();
        assertThat(files.find(USER, asset).getCleanupAfter()).isNull();

        avatars.save(USER, null);
        service.cleanup();
        assertThat(files.find(USER, asset).getCleanupAfter()).isNotNull();
        db.update("DELETE FROM outfit WHERE user_id=?", OTHER);
        service.cleanup();
        assertThat(files.find(USER, asset)).isNull();
    }

    @Test
    void referencedFirstBatchDoesNotStarveLaterExpiredFiles() {
        for (int n = 0; n < 10; n++) {
            var id = upload();
            db.update(
                    "INSERT INTO file_reference(user_id,file_id,owner_type,owner_id,role,position,created_at,updated_at) VALUES(?,?,'DESIGN_GROUP',?,'INPUT',1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                    USER,
                    id,
                    id);
        }
        String last = upload();
        db.update(
                "UPDATE file_asset SET expires_at=DATE_SUB(UTC_TIMESTAMP(3),INTERVAL 1 SECOND) WHERE user_id=?",
                USER);
        service.cleanup();
        service.cleanup();
        assertThat(files.find(USER, Long.valueOf(last))).isNull();
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM file_asset WHERE user_id=?",
                                Integer.class,
                                USER))
                .isEqualTo(10);
    }

    @Test
    void garbageMapperPagesDistinctEligibleFilesInsideTheSweep() {
        var mapper = sqlSession.getMapper(FileMapper.class);
        String past = "2000-01-01 00:00:00", future = "2099-01-01 00:00:00";
        long after = cleanupFile("DELETING", null, null, null);
        cleanupFile("VERIFYING", past, past, future);
        cleanupFile("VERIFYING", past, past, future);
        cleanupFile("READY", null, future, null);
        long unleased = cleanupFile("VERIFYING", past, null, null);
        long overlapping = cleanupFile("TEMP", past, past, null);
        long deleting = cleanupFile("DELETING", null, null, null);
        long legacy = cleanupFile("LEGACY", null, past, null);
        long through = cleanupFile("VERIFYING", null, past, past);
        cleanupFile("REJECTED", past, null, null);

        assertThat(mapper.garbage(after, through, 2))
                .extracting(FileAssetRow::getId)
                .containsExactly(unleased, overlapping);
        assertThat(mapper.garbageById(after, through, 2))
                .extracting(FileAssetRow::getId)
                .containsExactly(unleased, overlapping);
        assertThat(mapper.garbage(overlapping, through, 2))
                .extracting(FileAssetRow::getId)
                .containsExactly(deleting, legacy);
        assertThat(mapper.garbage(legacy, through, 2))
                .extracting(FileAssetRow::getId)
                .containsExactly(through);
        assertThat(mapper.garbage(through, through, 2)).isEmpty();
    }

    @Test
    void cleanupUsesNearbyIdsForABacklogAndFillsTheLastBatchFromASparseTail() {
        List<Long> dense = new ArrayList<>();
        for (int i = 0; i < 21; i++) dense.add(cleanupFile("DELETING", null, null, null));
        db.update(
                """
                INSERT INTO file_asset(user_id,bucket,storage_key,status,created_at,updated_at)
                WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<150)
                SELECT ?,'test',CONCAT('gap/',UUID()),'READY',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3) FROM seq
                """,
                USER);
        long last = cleanupFile("READY", null, "2000-01-01 00:00:00", null);
        // Use the production queries, fencing the global worker to this test's newly inserted IDs.
        var mapper = sqlSession.getMapper(FileMapper.class);
        doReturn(last).when(files).highestId();
        doAnswer(
                        inv ->
                                mapper.garbage(
                                        Math.max(dense.getFirst() - 1, inv.<Long>getArgument(0)),
                                        inv.getArgument(1),
                                        inv.getArgument(2)))
                .when(files)
                .garbage(anyLong(), anyLong(), anyInt());
        doAnswer(
                        inv ->
                                mapper.garbageById(
                                        inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)))
                .when(files)
                .garbageById(anyLong(), anyLong(), anyInt());
        service.cleanup();
        assertThat(files.find(USER, dense.get(9))).isNull();
        assertThat(files.find(USER, dense.get(10))).isNotNull();
        service.cleanup();
        verify(files).garbageById(eq(dense.get(9)), anyLong(), eq(10));
        assertThat(files.find(USER, dense.get(19))).isNull();
        assertThat(files.find(USER, dense.get(20))).isNotNull();
        service.cleanup();
        verify(files).garbage(anyLong(), eq(last), eq(9));
        assertThat(files.find(USER, dense.getLast())).isNull();
        assertThat(files.find(USER, last)).isNull();
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM file_asset WHERE user_id=?",
                                Long.class,
                                USER))
                .isEqualTo(150L);
    }

    private long cleanupFile(
            String status, String expiresAt, String cleanupAfter, String leaseUntil) {
        long id = Long.parseLong(upload());
        db.update(
                "UPDATE file_asset SET status=?,expires_at=?,cleanup_after=?,verification_lease_until=? WHERE id=?",
                status,
                expiresAt,
                cleanupAfter,
                leaseUntil,
                id);
        return id;
    }

    @Test
    void cleanupRespectsUnknownSnapshotAndRecognitionAssets() {
        String id = upload();
        db.update(
                "UPDATE file_asset SET expires_at=DATE_SUB(UTC_TIMESTAMP(3),INTERVAL 1 SECOND) WHERE id=?",
                id);
        db.update(
                "INSERT INTO dress_recognition(user_id,person_id,dress_id,image_revision,attempt_no,status,input_snapshot,holds_input_assets,config_snapshot,created_at,updated_at) VALUES(?,1,999,1,1,'UNKNOWN',?,1,'{}',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                USER,
                "{\"schemaVersion\":1,\"images\":[{\"assetId\":\"" + id + "\"}]}");
        service.cleanup();
        assertThat(files.find(USER, Long.valueOf(id))).isNotNull();
        db.update(
                "UPDATE dress_recognition SET input_snapshot='{\"schemaVersion\":99,\"images\":[]}' WHERE user_id=?",
                USER);
        service.cleanup();
        assertThat(files.find(USER, Long.valueOf(id))).isNotNull();
        db.update("UPDATE dress_recognition SET holds_input_assets=0 WHERE user_id=?", USER);
        service.cleanup();
        assertThat(files.find(USER, Long.valueOf(id))).isNull();
    }

    @Test
    void rejectsUnconfiguredAndPerUserCapacity() {
        when(storage.available()).thenReturn(false);
        assertThatThrownBy(this::upload)
                .isInstanceOfSatisfying(
                        ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(503));
        when(storage.available()).thenReturn(true);
        properties.setUserPendingLimit(1);
        upload();
        assertThatThrownBy(this::upload)
                .isInstanceOfSatisfying(
                        ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(429));
    }
}
