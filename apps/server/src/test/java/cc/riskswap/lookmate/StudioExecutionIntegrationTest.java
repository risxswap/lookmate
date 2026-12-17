package cc.riskswap.lookmate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cc.riskswap.lookmate.config.GenerationProperties;
import cc.riskswap.lookmate.dao.entity.StudioExecutionRow;
import cc.riskswap.lookmate.integration.ai.*;
import cc.riskswap.lookmate.integration.storage.ObjectStorage;
import cc.riskswap.lookmate.service.GenerationService;
import cc.riskswap.lookmate.service.StudioExecutor;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.ObjectMapper;

@EnabledIfEnvironmentVariable(named = "LOOKMATE_INTEGRATION", matches = "true")
@SpringBootTest
@MockitoBean(
        types = {
            cc.riskswap.lookmate.scheduler.AssetScheduler.class,
            cc.riskswap.lookmate.scheduler.RecognitionScheduler.class,
            cc.riskswap.lookmate.scheduler.GenerationScheduler.class
        })
class StudioExecutionIntegrationTest {
    static final long USER = -86711, GROUP = -86712, SHOT = -86713;
    @Autowired StudioExecutor executor;
    @Autowired GenerationProperties properties;
    @Autowired GenerationService generation;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @MockitoBean GenerationGateway gateway;
    @MockitoBean ObjectStorage storage;
    @TempDir java.nio.file.Path directory;
    byte[] png;

    @BeforeEach
    void setup() throws Exception {
        clean();
        properties.setPlanApiKey("mock");
        properties.setImageApiKey("mock");
        properties.setStagingDirectory(directory.toString());
        properties.setMinFreeBytes(0);
        properties.setSaveRetrySeconds(30);
        properties.setSaveRetryLimit(10);
        png = ImageProcessorTest.png(15, 20);
        when(storage.bucket()).thenReturn("unit");
        when(storage.signedUrl(anyString(), anyString(), anyLong()))
                .thenReturn("https://image.invalid/");
        when(gateway.generate(anyMap(), anyString(), anyList())).thenReturn(png);
        db.update(
                "INSERT INTO user(id,username,active_group_id,created_at,updated_at) VALUES(?,'studio_exec',?,NOW(),NOW())",
                USER,
                GROUP);
        for (int i = 0; i < 4; i++) {
            db.update(
                    """
            INSERT INTO file_asset(id,user_id,scope,person_id,bucket,storage_key,mime_type,size_bytes,status,created_at,updated_at)
            VALUES(?,?,?,?, 'unit',?,'image/jpeg',300,'READY',NOW(),NOW())
            """,
                    -87100L - i,
                    USER,
                    i == 0 ? "PERSON_PHOTO" : i == 3 ? "REFERENCE" : "DRESS",
                    i == 3 ? null : i == 1 ? 2 : 1,
                    "input" + i);
        }
    }

    @AfterEach
    void clean() {
        for (String table :
                List.of(
                        "model_call",
                        "file_reference",
                        "file_asset",
                        "design_shot",
                        "design_participant",
                        "design_group"))
            db.update("DELETE FROM " + table + " WHERE user_id=?", USER);
        db.update("DELETE FROM user WHERE id=?", USER);
    }

    private void queue(String kind, String fill) {
        boolean evaluation = kind.equals("OUTFIT_EVALUATION");
        boolean fixed = kind.startsWith("OUTFIT");
        Map<String, Object> input =
                Map.of(
                        "kind",
                        kind,
                        "participants",
                        List.of(
                                Map.of(
                                        "roleKey",
                                        "p1",
                                        "personId",
                                        "1",
                                        "clothing",
                                        fixed
                                                ? Map.of("mode", "FIXED")
                                                : Map.of("mode", "WARDROBE", "fillMode", fill))));
        var items = new ArrayList<Map<String, Object>>();
        items.add(
                Map.of(
                        "categoryCode",
                        "TOP",
                        "name",
                        "上衣",
                        "fileId",
                        "-87101",
                        "ownerPersonId",
                        "2",
                        "dressId",
                        "12",
                        "required",
                        true));
        if (!"AI".equals(fill))
            items.add(
                    Map.of(
                            "categoryCode",
                            "BOTTOM",
                            "name",
                            "裤子",
                            "fileId",
                            "-87102",
                            "ownerPersonId",
                            "1",
                            "dressId",
                            "13",
                            "required",
                            fixed));
        var snapshot =
                Map.of(
                        "schemaVersion",
                        4,
                        "input",
                        input,
                        "participants",
                        List.of(
                                Map.of(
                                        "roleKey",
                                        "p1",
                                        "person",
                                        Map.of("id", "1", "name", "我"),
                                        "photos",
                                        evaluation
                                                ? List.of()
                                                : List.of(
                                                        Map.of(
                                                                "angle",
                                                                "PORTRAIT",
                                                                "fileId",
                                                                "-87100")),
                                        "items",
                                        items)),
                        "references",
                        fixed
                                ? List.of()
                                : List.of(Map.of("fileId", "-87103", "uses", List.of("HAIR"))));
        db.update(
                """
            INSERT INTO design_group(id,user_id,client_request_id,request_hash,kind,origin,status,shot_count,input_snapshot,config_snapshot,created_at,updated_at)
            VALUES(?,?,UUID(),UNHEX(SHA2('input',256)),?,'FREE','QUEUED',?,?,?,NOW(),NOW())
            """,
                GROUP,
                USER,
                kind,
                evaluation ? 0 : 1,
                json.writeValueAsString(snapshot),
                json.writeValueAsString(generation.configuration("OVERALL")));
        db.update(
                """
            INSERT INTO design_participant(group_id,user_id,person_id,role_key,position,person_snapshot,styling_snapshot,created_at,updated_at)
            VALUES(?,?,1,'p1',1,'{}','{}',NOW(),NOW())
            """,
                GROUP,
                USER);
        if (!evaluation)
            db.update(
                    """
            INSERT INTO design_shot(id,user_id,group_id,position,status,created_at,updated_at) VALUES(?,?,?,1,'WAITING_PLAN',NOW(),NOW())
            """,
                    SHOT,
                    USER,
                    GROUP);
        answer(evaluation, List.of("12", "13"), List.of());
    }

    private void answer(boolean evaluation, List<String> ids, List<String> virtual) {
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenReturn(
                        json.writeValueAsString(
                                Map.of(
                                        "schemaVersion",
                                        3,
                                        "summary",
                                        "方案",
                                        "participants",
                                        List.of(
                                                Map.of(
                                                        "roleKey",
                                                        "p1",
                                                        "dressIds",
                                                        ids,
                                                        "virtualClothing",
                                                        virtual)),
                                        "imagePrompt",
                                        evaluation ? "" : "portrait")));
    }

    private void queueSequence(int count) {
        queue("STUDIO", "WARDROBE");
        db.update(
                """
            UPDATE design_group SET shot_count=?, variation='POSE_VARIANTS',
                input_snapshot=JSON_SET(input_snapshot,'$.input.output',JSON_OBJECT('count',?,'variation','POSE_VARIANTS'))
            WHERE id=?
            """,
                count,
                count,
                GROUP);
        var plans = new ArrayList<Map<String, Object>>();
        for (int i = 1; i <= count; i++) {
            plans.add(Map.of("position", i, "imagePrompt", "frame-" + i));
            if (i > 1)
                db.update(
                        """
                INSERT INTO design_shot(id,user_id,group_id,position,status,created_at,updated_at)
                VALUES(?,?,?,?,'WAITING_PLAN',NOW(),NOW())
                """,
                        SHOT - i,
                        USER,
                        GROUP,
                        i);
        }
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenReturn(
                        json.writeValueAsString(
                                Map.of(
                                        "schemaVersion",
                                        3,
                                        "summary",
                                        "组图",
                                        "imagePrompt",
                                        "portrait",
                                        "participants",
                                        List.of(
                                                Map.of(
                                                        "roleKey",
                                                        "p1",
                                                        "dressIds",
                                                        List.of("12", "13"),
                                                        "virtualClothing",
                                                        List.of())),
                                        "shots",
                                        plans)));
    }

    private List<String> states() {
        return db.queryForList(
                "SELECT status FROM design_shot WHERE group_id=? ORDER BY position",
                String.class,
                GROUP);
    }

    @Test
    void onePlanAndOnlyOneCandidateForEachOfSixFrames() {
        queueSequence(6);
        step();
        assertThat(states()).containsOnly("READY");
        for (int i = 1; i <= 6; i++) {
            assertThat(executor.pending()).filteredOn(r -> r.getGroupId() == GROUP).hasSize(1);
            step();
            assertThat(states().get(i - 1)).isEqualTo("SAVING");
            step();
            assertThat(states().get(i - 1)).isEqualTo("SUCCEEDED");
            assertThat(status()).isEqualTo(i == 6 ? "SUCCEEDED" : "RUNNING");
            verify(gateway).generate(anyMap(), contains("frame-" + i), anyList());
        }
        verify(gateway).plan(anyMap(), anyString(), anyString(), anyList());
        verify(gateway, times(6)).generate(anyMap(), anyString(), anyList());
        assertThat(
                        db.queryForObject(
                                "SELECT count(distinct output_file_id) FROM design_shot WHERE group_id=?",
                                Integer.class,
                                GROUP))
                .isEqualTo(6);
    }

    @Test
    void squareOutputFailsOnlyItsShotWithoutRetry() throws Exception {
        queueSequence(2);
        when(gateway.generate(anyMap(), contains("frame-1"), anyList()))
                .thenReturn(ImageProcessorTest.png(20, 20));
        step();
        step();
        assertThat(states()).containsExactly("FAILED", "READY");
        step();
        step();
        assertThat(states()).containsExactly("FAILED", "SUCCEEDED");
        assertThat(status()).isEqualTo("PARTIAL");
        assertThat(
                        db.queryForObject(
                                "SELECT output_file_id FROM design_shot WHERE id=?",
                                Long.class,
                                SHOT))
                .isNull();
        executor.recover();
        assertThat(executor.pending()).noneMatch(r -> r.getGroupId() == GROUP);
        verify(gateway, times(2)).generate(anyMap(), anyString(), anyList());
        verify(storage).put(anyString(), anyString(), any(), anyString());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"true,UNKNOWN", "false,PARTIAL"})
    void independentImageFailuresDoNotSuppressRemainingShots(boolean uncertain, String expected) {
        queueSequence(4);
        when(gateway.generate(anyMap(), contains("frame-2"), anyList()))
                .thenThrow(new GenerationFailure("IMAGE_FAILED", uncertain));
        step();
        step();
        step();
        step();
        assertThat(status()).isEqualTo("RUNNING");
        assertThat(
                        db.queryForObject(
                                "SELECT active_group_id FROM user WHERE id=?", Long.class, USER))
                .isEqualTo(GROUP);
        for (int i = 0; i < 4; i++) step();
        assertThat(status()).isEqualTo(expected);
        assertThat(states())
                .containsExactly(
                        "SUCCEEDED", uncertain ? "UNKNOWN" : "FAILED", "SUCCEEDED", "SUCCEEDED");
        assertThat(
                        db.queryForObject(
                                "SELECT active_group_id FROM user WHERE id=?", Long.class, USER))
                .isNull();
        executor.recover();
        assertThat(executor.pending()).noneMatch(r -> r.getGroupId() == GROUP);
        verify(gateway, times(4)).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void explicitPlanningFailureSkipsEveryFrame() {
        queueSequence(4);
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenThrow(new GenerationFailure("PLAN_FAILED", false));
        step();
        assertThat(status()).isEqualTo("FAILED");
        assertThat(states()).hasSize(4).containsOnly("SKIPPED");
        verify(gateway, never()).generate(anyMap(), anyString(), anyList());
    }

    private StudioExecutionRow next() {
        return executor.pending().stream()
                .filter(r -> r.getGroupId() == GROUP)
                .findFirst()
                .orElseThrow();
    }

    private void step() {
        executor.execute(next());
    }

    private String status() {
        return db.queryForObject("SELECT status FROM design_group WHERE id=?", String.class, GROUP);
    }

    private void success() {
        assertThat(status()).isEqualTo("SUCCEEDED");
        assertThat(
                        db.queryForObject(
                                "SELECT active_group_id FROM user WHERE id=?", Long.class, USER))
                .isNull();
        assertThat(
                        db.queryForObject(
                                "SELECT count(*) FROM model_call WHERE group_id=? AND state='SUCCEEDED'",
                                Integer.class,
                                GROUP))
                .isEqualTo(2);
        assertThat(
                        db.queryForObject(
                                """
            SELECT count(*) FROM design_shot s JOIN file_asset f ON f.id=s.output_file_id AND f.status='READY'
            JOIN file_reference r ON r.file_id=f.id AND r.owner_id=s.id AND r.role='OUTPUT'
            WHERE s.id=? AND s.status='SUCCEEDED'
            """,
                                Integer.class,
                                SHOT))
                .isOne();
    }

    @Test
    void oneWinnerForDuplicateClaimAndSave() throws Exception {
        queue("STUDIO", "WARDROBE");
        for (int i = 0; i < 3; i++) {
            var candidate = next();
            try (var pool = Executors.newFixedThreadPool(2)) {
                var a = pool.submit(() -> executor.execute(candidate));
                var b = pool.submit(() -> executor.execute(candidate));
                a.get(10, TimeUnit.SECONDS);
                b.get(10, TimeUnit.SECONDS);
            }
        }
        success();
        verify(gateway, times(1)).plan(anyMap(), anyString(), anyString(), anyList());
        verify(gateway, times(1))
                .generate(
                        anyMap(),
                        anyString(),
                        argThat(
                                images ->
                                        images.stream()
                                                .map(GenerationGateway.Image::getImageId)
                                                .toList()
                                                .equals(
                                                        List.of(
                                                                "person:p1:PORTRAIT:1",
                                                                "reference:1",
                                                                "dress:p1:12",
                                                                "dress:p1:13"))));
        verify(storage, times(1)).put(anyString(), anyString(), any(), anyString());
    }

    @Test
    void missingRequiredOrFabricatedItemsRejectPlan() {
        queue("STUDIO", "AI");
        answer(false, List.of("13"), List.of("黑色裤子"));
        step();
        assertThat(status()).isEqualTo("FAILED");
        assertThat(
                        db.queryForObject(
                                "SELECT status FROM design_shot WHERE id=?", String.class, SHOT))
                .isEqualTo("SKIPPED");
        verify(gateway, never()).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void virtualClothesDoNotBecomeRealGarments() {
        queue("STUDIO", "AI");
        answer(false, List.of("12"), List.of("黑色裤子"));
        step();
        step();
        step();
        success();
        verify(gateway).generate(anyMap(), contains("黑色裤子"), argThat(images -> images.size() == 3));
        assertThat(
                        db.queryForObject(
                                "SELECT count(*) FROM dress WHERE user_id=?", Integer.class, USER))
                .isZero();
    }

    @Test
    void evaluationEndsWithoutImageOrPortrait() {
        queue("OUTFIT_EVALUATION", "WARDROBE");
        step();
        assertThat(status()).isEqualTo("SUCCEEDED");
        assertThat(
                        db.queryForObject(
                                "SELECT active_group_id FROM user WHERE id=?", Long.class, USER))
                .isNull();
        verify(gateway)
                .plan(anyMap(), anyString(), anyString(), argThat(images -> images.size() == 2));
        verify(gateway, never()).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void uncertainImageIsNeverResent() {
        queue("STUDIO", "WARDROBE");
        when(gateway.generate(anyMap(), anyString(), anyList()))
                .thenThrow(new GenerationFailure("TIMEOUT", true));
        step();
        step();
        executor.recover();
        assertThat(status()).isEqualTo("UNKNOWN");
        assertThat(executor.pending()).noneMatch(r -> r.getGroupId() == GROUP);
        verify(gateway).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void interruptedSaveReadsSameKeyWithoutRegeneration() throws Exception {
        queue("OUTFIT_TRY_ON", "WARDROBE");
        doThrow(new java.io.IOException("write succeeded but reply lost"))
                .when(storage)
                .put(anyString(), anyString(), any(), anyString());
        step();
        step();
        step();
        assertThat(status()).isEqualTo("RUNNING");
        assertThat(executor.pending()).noneMatch(r -> r.getGroupId() == GROUP);
        when(storage.stat(eq("unit"), anyString()))
                .thenReturn(new ObjectStorage.Metadata(png.length, "image/png"));
        when(storage.read(eq("unit"), anyString(), eq(png.length))).thenReturn(png);
        db.update("UPDATE design_shot SET next_check_at=NULL WHERE id=?", SHOT);
        step();
        success();
        verify(storage).put(anyString(), anyString(), any(), anyString());
        verify(gateway).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void uploadLimitPreservesBytesAndSlotUntilManualRecovery() throws Exception {
        queue("STUDIO", "WARDROBE");
        properties.setSaveRetryLimit(2);
        properties.setSaveRetrySeconds(0);
        doThrow(new java.io.IOException("offline"))
                .doThrow(new java.io.IOException("offline"))
                .doNothing()
                .when(storage)
                .put(anyString(), anyString(), any(), anyString());
        step();
        step();
        var old = next();
        step();
        step();
        executor.execute(old);
        executor.recover();
        assertThat(executor.pending()).noneMatch(r -> r.getGroupId() == GROUP);
        assertThat(states()).containsExactly("SAVING");
        assertThat(status()).isEqualTo("RUNNING");
        assertThat(
                        db.queryForObject(
                                "SELECT active_group_id FROM user WHERE id=?", Long.class, USER))
                .isEqualTo(GROUP);
        assertThat(
                        db.queryForObject(
                                "SELECT outcome->>'$.code' FROM design_shot WHERE id=?",
                                String.class,
                                SHOT))
                .isEqualTo("SAVE_REVIEW_REQUIRED");
        db.update("UPDATE design_shot SET outcome=NULL,next_check_at=NULL WHERE id=?", SHOT);
        step();
        success();
        verify(gateway).generate(anyMap(), anyString(), anyList());
        verify(storage, times(3)).put(anyString(), anyString(), any(), anyString());
    }

    private void expire() {
        db.update(
                "UPDATE design_group SET lease_until=DATE_SUB(UTC_TIMESTAMP(3),INTERVAL 1 SECOND) WHERE id=?",
                GROUP);
    }

    @Test
    void interruptedBeforeSendingCanResume() {
        queue("STUDIO", "WARDROBE");
        db.update(
                "UPDATE design_group SET status='PLANNING',attempt_token=UUID() WHERE id=?", GROUP);
        expire();
        executor.recover();
        assertThat(status()).isEqualTo("QUEUED");
        step();
        step();
        step();
        success();
        verify(gateway).plan(anyMap(), anyString(), anyString(), anyList());
    }

    @Test
    void expiredImageWithCommittedManifestResumesOnlySaving() {
        queue("STUDIO", "WARDROBE");
        step();
        when(gateway.generate(anyMap(), anyString(), anyList()))
                .thenAnswer(
                        call -> {
                            executor.renew();
                            expire();
                            return png;
                        });
        step();
        assertThat(
                        db.queryForObject(
                                "SELECT status FROM design_shot WHERE id=?", String.class, SHOT))
                .isEqualTo("GENERATING");
        executor.recover();
        assertThat(next().saving()).isTrue();
        step();
        success();
        verify(gateway).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void verifiedLatePlanWaitsForExplicitResumeAndNeverReleasesAnotherGroup() {
        queue("STUDIO", "WARDROBE");
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenAnswer(
                        call -> {
                            executor.renew();
                            db.update("UPDATE user SET active_group_id=101 WHERE id=?", USER);
                            expire();
                            executor.recover();
                            return json.writeValueAsString(
                                    Map.of(
                                            "schemaVersion",
                                            3,
                                            "summary",
                                            "方案",
                                            "participants",
                                            List.of(
                                                    Map.of(
                                                            "roleKey",
                                                            "p1",
                                                            "dressIds",
                                                            List.of("12", "13"),
                                                            "virtualClothing",
                                                            List.of())),
                                            "imagePrompt",
                                            "portrait"));
                        });
        step();
        assertThat(status()).isEqualTo("AWAITING_RESUME");
        assertThat(states()).containsExactly("READY");
        assertThat(executor.pending()).noneMatch(r -> r.getGroupId() == GROUP);
        assertThat(
                        db.queryForObject(
                                "SELECT active_group_id FROM user WHERE id=?", Long.class, USER))
                .isEqualTo(101L);
        assertThat(
                        db.queryForObject(
                                "SELECT plan_snapshot FROM design_group WHERE id=?",
                                String.class,
                                GROUP))
                .isNotNull();
        assertThat(
                        db.queryForObject(
                                "SELECT state FROM model_call WHERE group_id=?",
                                String.class,
                                GROUP))
                .isEqualTo("SUCCEEDED");
        verify(gateway, never()).generate(anyMap(), anyString(), anyList());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"current", "hidden", "wrongToken"})
    void lateImageRequiresMatchingVisibleCallAndDoesNotTakeAnotherSlot(String test)
            throws Exception {
        queue("STUDIO", "WARDROBE");
        step();
        when(gateway.generate(anyMap(), anyString(), anyList()))
                .thenAnswer(
                        call -> {
                            expire();
                            executor.recover();
                            assertThat(status()).isEqualTo("UNKNOWN");
                            db.update("UPDATE user SET active_group_id=101 WHERE id=?", USER);
                            if (test.equals("hidden"))
                                db.update(
                                        "UPDATE design_group SET hidden_at=UTC_TIMESTAMP(3) WHERE id=?",
                                        GROUP);
                            if (test.equals("wrongToken"))
                                db.update(
                                        "UPDATE model_call SET attempt_token=UUID() WHERE shot_id=?",
                                        SHOT);
                            return png;
                        });
        step();
        if (test.equals("current")) {
            assertThat(next().saving()).isTrue();
            step();
            assertThat(status()).isEqualTo("SUCCEEDED");
            verify(storage).put(anyString(), anyString(), any(), anyString());
        } else {
            executor.recover();
            assertThat(status()).isEqualTo("UNKNOWN");
            verify(storage, never()).put(anyString(), anyString(), any(), anyString());
        }
        assertThat(
                        db.queryForObject(
                                "SELECT active_group_id FROM user WHERE id=?", Long.class, USER))
                .isEqualTo(101L);
        verify(gateway).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void snapshotArrivesAfterRecoveryAndOtherShotsAreQueued() {
        queueSequence(2);
        step();
        when(gateway.generate(anyMap(), contains("frame-1"), anyList()))
                .thenAnswer(
                        call -> {
                            expire();
                            executor.recover();
                            assertThat(states()).containsExactly("UNKNOWN", "READY");
                            assertThat(status()).isEqualTo("RUNNING");
                            return png;
                        });
        step();
        assertThat(states()).containsExactly("SAVING", "READY");
        step();
        step();
        step();
        assertThat(states()).containsOnly("SUCCEEDED");
        assertThat(status()).isEqualTo("SUCCEEDED");
        verify(gateway, times(2)).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void deferredUploadDoesNotBlockAnotherReadyFrame() throws Exception {
        queueSequence(2);
        doThrow(new java.io.IOException("temporary"))
                .doNothing()
                .when(storage)
                .put(anyString(), anyString(), any(), anyString());
        step();
        step();
        step();
        assertThat(states()).containsExactly("SAVING", "READY");
        assertThat(next().getShotId()).isNotEqualTo(SHOT);
        step();
        step();
        assertThat(states()).containsExactly("SAVING", "SUCCEEDED");
        assertThat(status()).isEqualTo("RUNNING");
        assertThat(executor.pending()).noneMatch(r -> r.getGroupId() == GROUP);
        db.update("UPDATE design_shot SET next_check_at=NULL WHERE id=?", SHOT);
        step();
        assertThat(status()).isEqualTo("SUCCEEDED");
        verify(gateway, times(2)).generate(anyMap(), anyString(), anyList());
        verify(storage, times(3)).put(anyString(), anyString(), any(), anyString());
    }

    @Test
    void noSpaceFailsEveryFrameBeforeSendingToImageProvider() {
        queueSequence(2);
        step();
        properties.setMinFreeBytes(Long.MAX_VALUE);
        step();
        step();
        assertThat(status()).isEqualTo("FAILED");
        assertThat(states()).containsExactly("FAILED", "FAILED");
        verify(gateway, never()).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void planningTimeoutDoesNotLaunchOrMarkAnyImageFailed() {
        queueSequence(2);
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenThrow(new GenerationFailure("TIMEOUT", true));
        step();
        assertThat(status()).isEqualTo("UNKNOWN");
        assertThat(states()).containsExactly("WAITING_PLAN", "WAITING_PLAN");
        executor.recover();
        assertThat(executor.pending()).noneMatch(r -> r.getGroupId() == GROUP);
        verify(gateway, never()).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void squareOutputStagedBeforeUpgradeCannotBeUploadedEvenWithMatchingDigest() throws Exception {
        queue("STUDIO", "WARDROBE");
        step();
        step();
        assertThat(states()).containsExactly("SAVING");
        try (var staged = Files.walk(directory)) {
            var image = staged.filter(p -> p.endsWith("image")).findFirst().orElseThrow();
            var manifest = image.resolveSibling("manifest.json");
            var square = ImageProcessorTest.png(20, 20);
            var digest = MessageDigest.getInstance("SHA-256").digest(square);
            var metadata =
                    json.readValue(
                            Files.readAllBytes(manifest),
                            tools.jackson.databind.node.ObjectNode.class);
            metadata.put("size", square.length);
            metadata.put("sha256", HexFormat.of().formatHex(digest));
            Files.write(image, square);
            Files.write(manifest, json.writeValueAsBytes(metadata));
        }
        executor.recover();
        step();
        assertThat(states()).containsExactly("FAILED");
        verify(storage, never()).put(anyString(), anyString(), any(), anyString());
        verify(gateway).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void tamperedStagingNeverReachesStorage() throws Exception {
        queue("STUDIO", "WARDROBE");
        step();
        step();
        try (var staged = java.nio.file.Files.walk(directory)) {
            var image = staged.filter(p -> p.endsWith("image")).findFirst().orElseThrow();
            java.nio.file.Files.write(image, new byte[] {0, 1});
        }
        step();
        assertThat(status()).isEqualTo("FAILED");
        verify(storage, never()).put(anyString(), anyString(), any(), anyString());
        verify(gateway).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void emptyWardrobeCanGenerateWithOnePhotoAndNoFakeItems() throws Exception {
        queue("STUDIO", "AI");
        db.update(
                """
            UPDATE design_group SET input_snapshot=JSON_SET(input_snapshot,
                '$.input.participants[0].clothing',JSON_OBJECT('mode','AI'),
                '$.participants[0].items',JSON_ARRAY(),'$.references',JSON_ARRAY(),
                '$.participants[0].person.name','PRIVATE_PERSON_NAME','$.participants[0].person.birthDate','1990-01-01')
            WHERE id=?
            """,
                GROUP);
        answer(false, List.of(), List.of("蓝色连衣裙"));
        step();
        step();
        step();
        success();
        verify(gateway)
                .plan(
                        anyMap(),
                        anyString(),
                        argThat(
                                prompt ->
                                        !prompt.contains("PRIVATE_PERSON_NAME")
                                                && !prompt.contains("1990-01-01")),
                        argThat(images -> images.size() == 1));
        verify(gateway)
                .generate(anyMap(), contains("蓝色连衣裙"), argThat(images -> images.size() == 1));
    }

    @Test
    void mismatchedPhotoOwnerStopsBeforeExternalCall() {
        queue("STUDIO", "WARDROBE");
        db.update(
                "UPDATE file_asset SET person_id=2 WHERE user_id=? AND scope='PERSON_PHOTO'", USER);
        step();
        assertThat(status()).isEqualTo("FAILED");
        verifyNoInteractions(gateway);
        verify(storage, never()).signedUrl(anyString(), anyString(), anyLong());
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM model_call WHERE group_id=?",
                                Integer.class,
                                GROUP))
                .isZero();
    }

    private void queueGroup(int count, String sceneMode) {
        queue("STUDIO", "WARDROBE");
        var snapshot =
                generation.read(
                        db.queryForObject(
                                "SELECT input_snapshot FROM design_group WHERE id=?",
                                String.class,
                                GROUP));
        var input = GenerationService.map(snapshot.get("input"));
        var actors = GenerationService.list(input.get("participants"));
        var members = GenerationService.list(snapshot.get("participants"));
        var plans = new ArrayList<Map<String, Object>>();
        plans.add(
                Map.of(
                        "roleKey",
                        "p1",
                        "dressIds",
                        List.of("12", "13"),
                        "virtualClothing",
                        List.of()));
        actors.getFirst().put("gazeTargetRoleKey", "p2");
        for (int k = 2; k <= count; k++) {
            String role = "p" + k;
            long photo = -87200L - k;
            db.update(
                    """
                INSERT INTO file_asset(id,user_id,scope,person_id,bucket,storage_key,mime_type,size_bytes,status,created_at,updated_at)
                VALUES(?,?,'PERSON_PHOTO',?, 'unit',?,'image/jpeg',300,'READY',NOW(),NOW())
                """,
                    photo,
                    USER,
                    k,
                    "person" + k);
            db.update(
                    """
                INSERT INTO design_participant(group_id,user_id,person_id,role_key,position,person_snapshot,styling_snapshot,created_at,updated_at)
                VALUES(?,?,?,?,?,'{}','{}',NOW(),NOW())
                """,
                    GROUP,
                    USER,
                    k,
                    role,
                    k);
            actors.add(
                    Map.of(
                            "roleKey",
                            role,
                            "personId",
                            "" + k,
                            "expression",
                            "微笑",
                            "hair",
                            Map.of("mode", "REFERENCE"),
                            "clothing",
                            Map.of("mode", "AI"),
                            "beauty",
                            Map.of("mode", "RETOUCH")));
            members.add(
                    Map.of(
                            "roleKey",
                            role,
                            "person",
                            Map.of("id", "" + k, "name", "PRIVATE_NAME", "birthDate", "2001-01-01"),
                            "photos",
                            List.of(Map.of("angle", "FULL_BODY", "fileId", "" + photo)),
                            "items",
                            List.of()));
            plans.addFirst(
                    Map.of(
                            "roleKey",
                            role,
                            "dressIds",
                            List.of(),
                            "virtualClothing",
                            List.of("裙子" + k)));
        }
        input.put(
                "frame",
                Map.of("scene", Map.of("mode", "REFERENCE"), "pose", Map.of("mode", "REFERENCE")));
        var roles = new ArrayList<Map<String, Object>>();
        var links = new ArrayList<Map<String, Object>>();
        for (int i = 1; i <= count; i++) {
            roles.add(Map.of("referenceRole", "r" + i, "label", "位置" + i));
            links.add(
                    Map.of(
                            "roleKey",
                            "p" + i,
                            "referenceRole",
                            "r" + (i == 1 ? 2 : i == 2 ? 1 : i),
                            "uses",
                            List.of("POSE")));
            if (i > 1)
                links.add(
                        Map.of(
                                "roleKey",
                                "p" + i,
                                "referenceRole",
                                "r" + i,
                                "uses",
                                List.of("HAIR")));
        }
        snapshot.put(
                "references",
                List.of(
                        Map.of(
                                "fileId",
                                "-87103",
                                "uses",
                                List.of("SCENE", "POSE", "HAIR"),
                                "bindings",
                                links,
                                "roles",
                                roles,
                                "sceneMode",
                                sceneMode)));
        db.update(
                "UPDATE design_group SET input_snapshot=? WHERE id=?",
                json.writeValueAsString(snapshot),
                GROUP);
        answerGroup(plans);
    }

    private void answerGroup(List<Map<String, Object>> plans) {
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenReturn(
                        json.writeValueAsString(
                                Map.of(
                                        "schemaVersion",
                                        3,
                                        "summary",
                                        "合影",
                                        "participants",
                                        plans,
                                        "imagePrompt",
                                        "group")));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"2,PRESERVE", "3,RECREATE", "4,PRESERVE"})
    void allRolesShareOneShotWithIndependentBindings(int count, String mode) {
        queueGroup(count, mode);
        step();
        step();
        step();
        success();
        for (int i = 1; i <= count; i++) {
            var personal =
                    generation.read(
                            db.queryForObject(
                                    "SELECT plan_snapshot FROM design_participant WHERE group_id=? AND position=?",
                                    String.class,
                                    GROUP,
                                    i));
            assertThat(personal)
                    .containsOnlyKeys("roleKey", "dressIds", "virtualClothing")
                    .containsEntry("roleKey", "p" + i)
                    .containsEntry("dressIds", i == 1 ? List.of("12", "13") : List.of())
                    .containsEntry("virtualClothing", i == 1 ? List.of() : List.of("裙子" + i));
        }
        var order = new ArrayList<>(List.of("person:p1:PORTRAIT:1"));
        for (int i = 2; i <= count; i++) order.add("person:p" + i + ":FULL_BODY:1");
        order.addAll(List.of("reference:1", "dress:p1:12", "dress:p1:13"));
        verify(gateway)
                .plan(
                        anyMap(),
                        anyString(),
                        argThat(prompt -> assertSettings(prompt, mode)),
                        argThat(
                                img ->
                                        img.stream()
                                                .map(GenerationGateway.Image::getImageId)
                                                .toList()
                                                .equals(order)));
        verify(gateway)
                .generate(
                        anyMap(),
                        argThat(
                                prompt ->
                                        prompt.contains("exactly " + count + " people")
                                                && assertSettings(prompt, mode)),
                        argThat(
                                img ->
                                        img.stream()
                                                .map(GenerationGateway.Image::getImageId)
                                                .toList()
                                                .equals(order)));
    }

    private boolean assertSettings(String prompt, String mode) {
        var data =
                generation.read(prompt.substring(prompt.indexOf('{'), prompt.lastIndexOf('}') + 1));
        var settings = GenerationService.map(data.getOrDefault("settings", data));
        var ref = GenerationService.list(settings.get("references")).getFirst();
        assertThat(ref).containsEntry("sceneMode", mode);
        assertThat(GenerationService.list(ref.get("bindings")))
                .contains(
                        Map.of("roleKey", "p1", "referenceRole", "r2", "uses", List.of("POSE")),
                        Map.of("roleKey", "p2", "referenceRole", "r1", "uses", List.of("POSE")),
                        Map.of("roleKey", "p2", "referenceRole", "r2", "uses", List.of("HAIR")));

        assertThat(prompt)
                .contains(
                        "p1",
                        "p2",
                        "r1",
                        "r2",
                        "POSE",
                        "HAIR",
                        "微笑",
                        "RETOUCH",
                        "gazeTargetRoleKey",
                        "位置2",
                        mode,
                        "reference:1")
                .doesNotContain(
                        "-87103", "PRIVATE_NAME", "2001-01-01", "ownerPersonId", "personId");
        return true;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"missing", "extra", "duplicate", "wrongDress"})
    void invalidGroupPlanStopsBeforeGeneration(String failure) {
        queueGroup(2, "PRESERVE");
        var plans = new ArrayList<Map<String, Object>>();
        var one =
                Map.<String, Object>of(
                        "roleKey",
                        "p1",
                        "dressIds",
                        List.of("12", "13"),
                        "virtualClothing",
                        List.of());
        plans.add(one);
        if (!failure.equals("missing")) {
            plans.add(
                    Map.of(
                            "roleKey",
                            failure.equals("duplicate") ? "p1" : "p2",
                            "dressIds",
                            failure.equals("wrongDress") ? List.of("12") : List.of(),
                            "virtualClothing",
                            List.of("秋装")));
        }
        if (failure.equals("extra"))
            plans.add(
                    Map.of("roleKey", "fake", "dressIds", List.of(), "virtualClothing", List.of()));
        answerGroup(plans);
        step();
        assertThat(status()).isEqualTo("FAILED");
        verify(gateway).plan(anyMap(), anyString(), anyString(), anyList());
        verify(gateway, never()).generate(anyMap(), anyString(), anyList());
        assertThat(
                        db.queryForObject(
                                "SELECT count(*) FROM design_participant WHERE group_id=? AND plan_snapshot IS NOT NULL",
                                Integer.class,
                                GROUP))
                .isZero();
    }

    @Test
    void sharedCandidateIsSentOnceAndOnlyBoundToFinalWearerAfterPlanning() {
        queueGroup(2, "PRESERVE");
        db.update(
                """
            UPDATE design_group SET input_snapshot=JSON_SET(input_snapshot,
            '$.input.participants[1].clothing',JSON_OBJECT('mode','WARDROBE','fillMode','WARDROBE'),
            '$.participants[1].items',JSON_ARRAY(JSON_EXTRACT(input_snapshot,'$.participants[0].items[0]')))
            WHERE id=?
            """,
                GROUP);
        // The second participant owns the top which p1 has borrowed.
        db.update(
                """
            UPDATE design_group SET input_snapshot=JSON_SET(input_snapshot,
            '$.participants[1].items[0].required',CAST('false' AS JSON),
            '$.participants[1].items[1]',JSON_OBJECT('categoryCode','DRESS','fileId','-87205','dressId','14','ownerPersonId','2','required',CAST('true' AS JSON)))
            WHERE id=?
            """,
                GROUP);
        db.update(
                """
            INSERT INTO file_asset(id,user_id,scope,person_id,bucket,storage_key,mime_type,size_bytes,status,created_at,updated_at)
            VALUES(-87205,?,'DRESS',2,'unit','dress14','image/jpeg',300,'READY',NOW(),NOW())
            """,
                USER);
        answerGroup(
                List.of(
                        Map.of(
                                "roleKey",
                                "p1",
                                "dressIds",
                                List.of("12", "13"),
                                "virtualClothing",
                                List.of()),
                        Map.of(
                                "roleKey",
                                "p2",
                                "dressIds",
                                List.of("14"),
                                "virtualClothing",
                                List.of())));
        step();
        step();
        step();
        success();
        verify(gateway)
                .plan(
                        anyMap(),
                        anyString(),
                        anyString(),
                        argThat(
                                images ->
                                        images.size() == 6
                                                && images.get(3)
                                                        .getImageId()
                                                        .equals("dress:p1:12 + dress:p2:12")));
        verify(gateway)
                .generate(
                        anyMap(),
                        anyString(),
                        argThat(
                                images ->
                                        images.size() == 6
                                                && images.get(3)
                                                        .getImageId()
                                                        .equals("dress:p1:12")));
    }

    @Test
    void wrongSecondIdentityFailsBeforePlanning() {
        queueGroup(2, "PRESERVE");
        db.update(
                """
            UPDATE design_group SET input_snapshot=JSON_SET(input_snapshot,
              '$.participants[1].photos[0].fileId','-87100') WHERE id=?
            """,
                GROUP);
        step();
        assertThat(status()).isEqualTo("FAILED");
        verifyNoInteractions(gateway);
    }
}
