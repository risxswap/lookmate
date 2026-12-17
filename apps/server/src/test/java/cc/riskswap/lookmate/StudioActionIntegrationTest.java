package cc.riskswap.lookmate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cc.riskswap.lookmate.common.filter.AuthGuardFilter;
import cc.riskswap.lookmate.common.model.dto.AccountDto;
import cc.riskswap.lookmate.config.GenerationProperties;
import cc.riskswap.lookmate.dao.entity.UserEntity;
import cc.riskswap.lookmate.integration.ai.GenerationGateway;
import cc.riskswap.lookmate.integration.storage.ObjectStorage;
import cc.riskswap.lookmate.scheduler.*;
import cc.riskswap.lookmate.service.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@EnabledIfEnvironmentVariable(named = "LOOKMATE_INTEGRATION", matches = "true")
@MockitoBean(types = {AssetScheduler.class, RecognitionScheduler.class, GenerationScheduler.class})
class StudioActionIntegrationTest {
    @Autowired StudioSubmissionService submissions;
    @Autowired StudioPreviewService previews;
    @Autowired StudioRecordsService records;
    @Autowired RegistrationService registration;
    @Autowired GenerationProperties config;
    @Autowired WebApplicationContext context;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @MockitoBean ObjectStorage storage;
    @MockitoBean GenerationGateway gateway;
    @TempDir java.nio.file.Path directory;
    private final String key = UUID.randomUUID().toString();
    private Long user;
    private Long person;
    private AccountDto account;
    private MockMvc mvc;

    @BeforeEach
    void register() {
        when(storage.available()).thenReturn(true);
        when(storage.bucket()).thenReturn("unit");
        when(storage.signedUrl(anyString(), anyString(), anyLong()))
                .thenReturn("https://image.invalid/");
        config.setPreviewSecret("local-test-preview-secret-32-characters");
        config.setPlanApiKey("test");
        config.setImageApiKey("test");
        config.setImageModel("gpt-image-2");
        config.setPlanningMaxImages(10);
        config.setImageMaxImages(10);
        config.setMaxInputBytes(20000000);
        config.setStagingDirectory(directory.toString());
        config.setPendingLimit(100);
        config.setMinFreeBytes(0);
        var row = new UserEntity();
        row.setUsername("submit_" + key.substring(0, 12));
        row.setCreatedAt(LocalDateTime.now());
        row.setUpdatedAt(row.getCreatedAt());
        registration.create(row);
        user = row.getId();
        person = row.getDefaultPersonId();
        account = AccountDto.from(row);
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @AfterEach
    void clean() {
        config.setMaxShots(6);
        config.setPendingShotLimit(100);
        config.setPendingLimit(100);
        config.setMinFreeBytes(0);
        for (var table :
                List.of(
                        "design_group",
                        "design_favorite",
                        "design_shot",
                        "design_participant",
                        "model_call",
                        "file_reference",
                        "file_asset",
                        "person_photo",
                        "person",
                        "design_series"))
            db.update("DELETE FROM " + table + " WHERE user_id=?", user);
        db.update("DELETE FROM user WHERE id=?", user);
    }

    private void photo() {
        db.update(
                """
            INSERT INTO file_asset(id,user_id,person_id,scope,bucket,storage_key,mime_type,size_bytes,status,created_at,updated_at)
            VALUES(7811,?,?,'PERSON_PHOTO','unit',?,'image/jpeg',100,'READY',NOW(3),NOW(3))
            """,
                user,
                person,
                key);
        db.update("UPDATE person SET photo_consent_at=NOW(3) WHERE id=?", person);
        db.update(
                """
            INSERT INTO person_photo(user_id,person_id,file_id,angle,position,created_at,updated_at)
            VALUES(?,?,7811,'PORTRAIT',1,NOW(3),NOW(3))
            """,
                user,
                person);
    }

    private String group;
    private List<String> shots;
    private String endpoint;
    private final String retryKey = UUID.randomUUID().toString();

    private void source(String status, String... states) {
        photo();
        var actor = Map.of("personId", person.toString(), "version", "0", "roleKey", "p1");
        Map<String, Object> input =
                Map.of(
                        "kind",
                        "STUDIO",
                        "origin",
                        "FREE",
                        "participants",
                        List.of(actor),
                        "output",
                        Map.of("count", 4, "variation", "SAME_PLAN"));
        var token = previews.preview(user, input).get("previewToken");
        group =
                (String)
                        submissions
                                .submit(user, key, Map.of("input", input, "previewToken", token))
                                .get("groupId");
        endpoint = "/api/designs/" + group;
        boolean planned = !states[0].equals("SKIPPED");
        db.update(
                "UPDATE design_group SET status=?, plan_snapshot=? WHERE id=?",
                status,
                planned ? "{\"summary\":\"相机\"}" : null,
                group);
        db.update("UPDATE user SET active_group_id=NULL WHERE id=?", user);
        db.update(
                "UPDATE design_participant SET plan_snapshot=? WHERE group_id=?",
                planned ? "{\"roleKey\":\"p1\"}" : null,
                group);
        shots =
                db.queryForList(
                        "SELECT id FROM design_shot WHERE group_id=? ORDER BY position",
                        String.class,
                        group);
        for (int i = 0; i < states.length; i++) {
            boolean success = states[i].equals("SUCCEEDED");
            db.update(
                    "UPDATE design_shot SET status=?,shot_plan=?,output_file_id=?,outcome=? WHERE id=?",
                    states[i],
                    planned ? "{\"position\":" + (i + 1) + "}" : null,
                    success ? 8811 + i : null,
                    states[i].equals("FAILED") ? "{\"code\":\"IMAGE_FAILED\"}" : null,
                    shots.get(i));
        }
    }

    private org.springframework.test.web.servlet.ResultActions postAction(String key, Object data)
            throws Exception {
        var action =
                post(endpoint + (data == null ? "/resume" : "/retry"))
                        .requestAttr(AuthGuardFilter.ACCOUNT, account)
                        .header("Idempotency-Key", key);
        if (data != null)
            action.contentType("application/json").content(json.writeValueAsBytes(data));
        return mvc.perform(action);
    }

    private Map<String, Object> retry(String... ids) {
        return Map.of("mode", "FAILED_SHOTS", "shotIds", List.of(ids));
    }

    @Test
    void onlyChosenFailureIsCopiedOnce() throws Exception {
        source("PARTIAL", "SUCCEEDED", "FAILED", "SUCCEEDED", "SUCCEEDED");
        var detail = records.detail(user, group);
        assertThat(detail.getActions()).contains("RETRY_FAILED");
        var data = retry(shots.get(1));
        var response =
                postAction(retryKey, data)
                        .andExpect(status().isAccepted())
                        .andReturn()
                        .getResponse();
        var id =
                json.readTree(response.getContentAsByteArray())
                        .path("data")
                        .path("groupId")
                        .asText();
        assertThat(id).isNotEqualTo(group);
        postAction(retryKey, data)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.groupId").value(id));
        assertThat(submissions.byKey(user, retryKey)).containsEntry("groupId", id);
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM design_shot WHERE group_id=? AND status='READY' AND source_shot_id=? AND JSON_EXTRACT(shot_plan,'$.position')=2",
                                Integer.class,
                                id,
                                shots.get(1)))
                .isEqualTo(1);
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM file_reference WHERE owner_type='DESIGN_GROUP' AND owner_id=? AND file_id=7811",
                                Integer.class,
                                id))
                .isEqualTo(1);
        assertThat(records.detail(user, group).getSucceeded()).isEqualTo(3);
        assertThat(records.detail(user, group).getActions()).doesNotContain("RETRY_FAILED");
        db.update("UPDATE user SET active_group_id=NULL WHERE id=?", user);
        postAction(UUID.randomUUID().toString(), data).andExpect(status().isConflict());
        postAction(retryKey, Map.of("mode", "FULL")).andExpect(status().isConflict());
        verifyNoInteractions(gateway);
    }

    @Test
    void resumeUsesTheOriginalGroupAndASeparateKey() throws Exception {
        source("AWAITING_RESUME", "READY", "READY", "READY", "READY");
        db.update("UPDATE user SET active_group_id=111 WHERE id=?", user);
        postAction(retryKey, null).andExpect(status().isConflict());
        assertThat(records.detail(user, group).getActions()).containsExactly("RESUME");
        db.update("UPDATE user SET active_group_id=NULL WHERE id=?", user);
        config.setPendingShotLimit(1);
        postAction(retryKey, null).andExpect(status().isServiceUnavailable());
        config.setPendingShotLimit(100);
        postAction(key, null).andExpect(status().isConflict());
        postAction(retryKey, null)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.groupId").value(group));
        postAction(retryKey, null)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.status").value("RUNNING"));
        postAction(UUID.randomUUID().toString(), null).andExpect(status().isConflict());
        assertThat(submissions.byKey(user, key)).isEqualTo(submissions.byKey(user, retryKey));
        assertThat(records.detail(user, group).getActions()).containsExactly("CANCEL");
        assertThat(
                        db.queryForObject(
                                "SELECT active_group_id FROM user WHERE id=?", String.class, user))
                .isEqualTo(group);
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM design_group WHERE user_id=?",
                                Integer.class,
                                user))
                .isOne();
        verifyNoInteractions(gateway);
    }

    @Test
    void fullRetryStartsFreshOnlyForFailedPlanning() throws Exception {
        source("FAILED", "SKIPPED", "SKIPPED", "SKIPPED", "SKIPPED");
        assertThat(records.detail(user, group).getActions())
                .contains("RETRY_FULL")
                .doesNotContain("RETRY_FAILED");
        postAction(retryKey, retry(shots.getFirst())).andExpect(status().isConflict());
        postAction(retryKey, Map.of("mode", "FULL"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.status").value("QUEUED"));
        String id = (String) submissions.byKey(user, retryKey).get("groupId");
        var copy = records.detail(user, id);
        assertThat(copy.getSourceGroupId()).isEqualTo(group);
        assertThat(copy.getVariation()).isEqualTo("SAME_PLAN");
        assertThat(copy.getShots())
                .hasSize(4)
                .allMatch(shot -> "WAITING_PLAN".equals(shot.getStatus()));
        assertThat(records.detail(user, group).getActions()).doesNotContain("RETRY_FULL");
        verifyNoInteractions(gateway);
    }

    @Test
    void invalidSourcesAndUnavailableFilesNeverCreateAGroup() throws Exception {
        source("PARTIAL", "SUCCEEDED", "FAILED", "SUCCEEDED", "FAILED");
        String failed = shots.get(1);
        postAction(retryKey, retry(failed, failed)).andExpect(status().isBadRequest());
        postAction(retryKey, retry()).andExpect(status().isBadRequest());
        postAction(retryKey, retry(shots.getFirst(), failed)).andExpect(status().isConflict());
        postAction(retryKey, retry("9999999", failed)).andExpect(status().isConflict());
        postAction(retryKey, Map.of("mode", "FULL", "other", false))
                .andExpect(status().isBadRequest());
        postAction(retryKey, Map.of("mode", "FULL")).andExpect(status().isConflict());
        db.update("UPDATE person SET status='ARCHIVED' WHERE id=?", person);
        assertThat(records.detail(user, group).getActions()).doesNotContain("RETRY_FAILED");
        postAction(retryKey, retry(failed)).andExpect(status().isConflict());
        db.update("UPDATE person SET status='ACTIVE' WHERE id=?", person);
        db.update("UPDATE file_asset SET cleanup_after=NOW(3) WHERE id=7811");
        postAction(retryKey, retry(failed)).andExpect(status().isConflict());
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM design_group WHERE user_id=?",
                                Integer.class,
                                user))
                .isOne();
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM design_shot WHERE user_id=?",
                                Integer.class,
                                user))
                .isEqualTo(4);
        db.update("UPDATE design_group SET hidden_at=NOW(3) WHERE id=?", group);
        postAction(retryKey, retry(failed)).andExpect(status().isNotFound());
    }

    @Test
    void unknownGroupKeepsSuccessesAndTheirFavoritesVisible() throws Exception {
        source("UNKNOWN", "SUCCEEDED", "FAILED", "UNKNOWN", "SUCCEEDED");
        db.update(
                "INSERT INTO design_favorite(user_id,target_type,target_id,created_at,updated_at) VALUES(?, 'GROUP',?,NOW(3),NOW(3)),(?, 'SHOT',?,NOW(3),NOW(3))",
                user,
                group,
                user,
                shots.getFirst());
        var detail = records.detail(user, group);
        assertThat(detail.getActions()).containsExactly("SAVE", "FAVORITE");
        assertThat(detail.isFavorited()).isTrue();
        assertThat(detail.getShots().getFirst().isFavorited()).isTrue();
        assertThat(detail.getShots().getFirst().getActions())
                .contains("SAVE")
                .doesNotContain("DELETE");
        assertThat(detail.getShots().get(1).getCode()).isEqualTo("IMAGE_FAILED");
        assertThat(detail.getShots().get(1).getActions()).isEmpty();
        postAction(retryKey, retry(shots.get(1))).andExpect(status().isConflict());
        postAction(retryKey, retry(shots.get(2))).andExpect(status().isConflict());
        db.update(
                "UPDATE design_shot SET deleted_at=NOW(3) WHERE group_id=? AND status='SUCCEEDED'",
                group);
        var empty = records.detail(user, group);
        assertThat(empty.getActions()).containsExactly("HIDE");
        assertThat(empty.getTotal()).isEqualTo(2);
    }

    @Test
    void concurrentSelectionIsOrderedByOriginalPositionAndIsIdempotent() throws Exception {
        source("FAILED", "FAILED", "FAILED", "FAILED", "FAILED");
        var selected = retry(shots.get(3), shots.get(1));
        var reversed = retry(shots.get(1), shots.get(3));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var gate = new CyclicBarrier(2);
            var one =
                    pool.submit(
                            () -> {
                                gate.await();
                                return postAction(retryKey, selected)
                                        .andReturn()
                                        .getResponse()
                                        .getStatus();
                            });
            var two =
                    pool.submit(
                            () -> {
                                gate.await();
                                return postAction(retryKey, reversed)
                                        .andReturn()
                                        .getResponse()
                                        .getStatus();
                            });
            assertThat(List.of(one.get(), two.get())).containsOnly(202);
        }
        String id = (String) submissions.byKey(user, retryKey).get("groupId");
        var copy = records.detail(user, id);
        assertThat(copy.getShots())
                .extracting(shot -> shot.getSourceShotId())
                .containsExactly(shots.get(1), shots.get(3));
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM design_group WHERE user_id=?",
                                Integer.class,
                                user))
                .isEqualTo(2);
        postAction(retryKey, retry(shots.getFirst())).andExpect(status().isConflict());
    }

    @Test
    void cannotAccessAnotherAccount() throws Exception {
        source("FAILED", "FAILED", "FAILED", "FAILED", "FAILED");
        var other = new UserEntity();
        other.setUsername("other_" + key.substring(0, 12));
        other.setCreatedAt(LocalDateTime.now());
        other.setUpdatedAt(other.getCreatedAt());
        registration.create(other);
        try {
            account = AccountDto.from(other);
            postAction(retryKey, retry(shots.getFirst())).andExpect(status().isNotFound());
            postAction(retryKey, null).andExpect(status().isNotFound());
        } finally {
            db.update("DELETE FROM person WHERE user_id=?", other.getId());
            db.update("DELETE FROM user WHERE id=?", other.getId());
        }
    }

    @Test
    void activeResultsAllowSavingButNotDeletionOrRetry() throws Exception {
        source("RUNNING", "SUCCEEDED", "FAILED", "READY", "READY");
        mvc.perform(get(endpoint).requestAttr(AuthGuardFilter.ACCOUNT, account))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.shots[0].actions[0]").value("SAVE"))
                .andExpect(jsonPath("$.data.shots[1].actions").isEmpty())
                .andExpect(jsonPath("$.data.shots[0].retried").doesNotExist())
                .andExpect(jsonPath("$.data.planned").doesNotExist())
                .andExpect(jsonPath("$.data.unavailableParticipants").doesNotExist());
        assertThat(records.detail(user, group).getActions()).containsExactly("SAVE", "FAVORITE");
        postAction(retryKey, retry(shots.get(1))).andExpect(status().isConflict());
    }
}
