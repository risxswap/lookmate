package cc.riskswap.lookmate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.filter.AuthGuardFilter;
import cc.riskswap.lookmate.common.model.dto.AccountDto;
import cc.riskswap.lookmate.common.model.dto.StudioRecordDto.Setting;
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
import org.springframework.web.method.HandlerMethod;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@EnabledIfEnvironmentVariable(named = "LOOKMATE_INTEGRATION", matches = "true")
@MockitoBean(types = {AssetScheduler.class, RecognitionScheduler.class, GenerationScheduler.class})
class StudioSubmissionIntegrationTest {
    @Autowired StudioSubmissionService submissions;
    @Autowired StudioPreviewService previews;
    @Autowired StudioCatalogService studio;
    @Autowired StudioRecordsService records;
    @Autowired WorkspaceService workspace;
    @Autowired StudioExecutor executor;
    @Autowired StudioQueueService queue;
    @Autowired PersonService people;
    @Autowired DesignLifecycleService lifecycle;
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
                        "design_series",
                        "design_shot",
                        "design_participant",
                        "model_call",
                        "file_reference",
                        "file_asset",
                        "person_photo",
                        "person",
                        "dress",
                        "dress_image",
                        "outfit",
                        "outfit_item"))
            db.update("DELETE FROM " + table + " WHERE user_id=?", user);
        db.update("DELETE FROM user WHERE id=?", user);
    }

    private void file(long id, String scope) {
        db.update(
                """
            INSERT INTO file_asset(id,user_id,person_id,scope,bucket,storage_key,mime_type,size_bytes,status,created_at,updated_at)
            VALUES(?,?,?,?,'unit',?,'image/jpeg',100,'READY',NOW(3),NOW(3))
            """,
                id,
                user,
                "REFERENCE".equals(scope) ? null : person,
                scope,
                key + id);
    }

    private void photo() {
        file(7811, "PERSON_PHOTO");
        db.update("UPDATE person SET photo_consent_at=NOW(3) WHERE id=?", person);
        db.update(
                """
            INSERT INTO person_photo(user_id,person_id,file_id,angle,position,created_at,updated_at)
            VALUES(?,?,7811,'PORTRAIT',1,NOW(3),NOW(3))
            """,
                user,
                person);
    }

    private Map<String, Object> input(String kind) {
        var actor = new LinkedHashMap<String, Object>();
        actor.put("personId", person.toString());
        actor.put("version", "0");
        actor.put("roleKey", "p1");
        if (!kind.equals("STUDIO"))
            actor.put("clothing", Map.of("mode", "FIXED", "outfitId", "7821", "revision", "0"));
        return new LinkedHashMap<>(
                Map.of("kind", kind, "participants", List.of(actor), "origin", "FREE"));
    }

    private Map<String, Object> body(Map<String, Object> input) {
        return Map.of(
                "input", input, "previewToken", previews.preview(user, input).get("previewToken"));
    }

    private void error(String expected, Runnable operation) {
        assertThatThrownBy(operation::run)
                .isInstanceOfSatisfying(
                        ApiException.class, e -> assertThat(e.getCode()).isEqualTo(expected));
    }

    @Test
    void oldOutfitJobRoutesAreGone() throws Exception {
        for (var request :
                List.of(
                        get("/api/outfits/7821/ai-jobs"),
                        get("/api/outfits/7821/ai-jobs/current"),
                        post("/api/outfits/7821/ai-jobs"),
                        get("/api/outfit-ai-jobs/1"),
                        get("/api/outfit-ai-jobs/by-request/" + key),
                        post("/api/outfit-ai-jobs/1/retry"))) {
            mvc.perform(
                            request.requestAttr(AuthGuardFilter.ACCOUNT, account)
                                    .header("Idempotency-Key", key)
                                    .contentType("application/json")
                                    .content("{}"))
                    .andExpect(status().isNotFound())
                    .andExpect(
                            result ->
                                    assertThat(result.getHandler())
                                            .isNotInstanceOf(HandlerMethod.class));
        }
    }

    @Test
    void httpStrictInputPreviewSubmitFindAndRead() throws Exception {
        photo();
        file(7810, "REFERENCE");
        var input = input("STUDIO");
        GenerationService.list(input.get("participants"))
                .getFirst()
                .put("hair", Map.of("mode", "REFERENCE"));
        input.put("references", List.of(Map.of("fileId", "7810", "uses", List.of("HAIR"))));
        db.update(
                "UPDATE file_asset SET status='TEMP',expires_at=DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 1 HOUR) WHERE id=7810");
        for (String path : List.of("/api/designs", "/api/designs/preview"))
            mvc.perform(
                            post(path)
                                    .requestAttr(AuthGuardFilter.ACCOUNT, account)
                                    .header("Idempotency-Key", key)
                                    .contentType("application/json")
                                    .content("{\"kind\":1,\"kind\":2}"))
                    .andExpect(status().isBadRequest());
        var preview =
                mvc.perform(
                                post("/api/designs/preview")
                                        .requestAttr(AuthGuardFilter.ACCOUNT, account)
                                        .contentType("application/json")
                                        .content(json.writeValueAsString(input)))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.participants[0].name").value("我"))
                        .andReturn()
                        .getResponse();
        var token =
                json.readTree(preview.getContentAsByteArray())
                        .path("data")
                        .path("previewToken")
                        .asText();
        var response =
                mvc.perform(
                                post("/api/designs")
                                        .requestAttr(AuthGuardFilter.ACCOUNT, account)
                                        .header("Idempotency-Key", key)
                                        .contentType("application/json")
                                        .content(
                                                json.writeValueAsString(
                                                        Map.of(
                                                                "input",
                                                                input,
                                                                "previewToken",
                                                                token))))
                        .andExpect(status().isAccepted())
                        .andExpect(jsonPath("$.data.status").value("QUEUED"))
                        .andReturn()
                        .getResponse();
        var id =
                json.readTree(response.getContentAsByteArray())
                        .path("data")
                        .path("groupId")
                        .asText();
        mvc.perform(
                        get("/api/designs/by-request/" + key)
                                .requestAttr(AuthGuardFilter.ACCOUNT, account))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.groupId").value(id));
        mvc.perform(get("/api/designs/" + id).requestAttr(AuthGuardFilter.ACCOUNT, account))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.shots[0].status").value("WAITING_PLAN"))
                .andExpect(jsonPath("$.data.participants[0].realItems").isEmpty())
                .andExpect(jsonPath("$.data.actions[0]").value("CANCEL"));
        assertThat(workspace.workspace(user, null).getActiveGroup().getParticipantNames())
                .containsExactly("我");
        assertThat(
                        db.queryForList(
                                "SELECT role FROM file_reference WHERE user_id=? AND owner_type='DESIGN_GROUP' AND owner_id=? ORDER BY id",
                                String.class,
                                user,
                                id))
                .containsExactly("REFERENCE", "PERSON_PHOTO");
        assertThat(db.queryForObject("SELECT status FROM file_asset WHERE id=7810", String.class))
                .isEqualTo("READY");
        verifyNoInteractions(gateway);
    }

    @Test
    void simultaneousAndExpiredReplaysWinBeforeCapacityChecks() throws Exception {
        photo();
        var input = input("STUDIO");
        var body = body(input);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var barrier = new CyclicBarrier(2);
            Callable<Map<String, Object>> send =
                    () -> {
                        barrier.await(5, TimeUnit.SECONDS);
                        return submissions.submit(user, key, body);
                    };
            var a = pool.submit(send);
            var b = pool.submit(send);
            assertThat(a.get(10, TimeUnit.SECONDS)).isEqualTo(b.get(10, TimeUnit.SECONDS));
        }
        for (var table :
                List.of("design_group", "design_participant", "design_shot", "file_reference"))
            assertThat(
                            db.queryForObject(
                                    "SELECT COUNT(*) FROM " + table + " WHERE user_id=?",
                                    Long.class,
                                    user))
                    .isOne();
        assertThat(submissions.submit(user, UUID.randomUUID().toString(), body))
                .containsEntry("status", "WAITING");
        config.setPendingLimit(0);
        input.put("output", Map.of("count", 1));
        var expired = Map.of("input", input, "previewToken", (Object) "expired");
        assertThat(submissions.submit(user, key, expired)).isEqualTo(submissions.byKey(user, key));
        input.put("requirements", "不同输入");
        error("IDEMPOTENCY_CONFLICT", () -> submissions.submit(user, key, expired));
    }

    @Test
    void invalidOrStaleOrFullFirstAttemptDoesNotReserveTheKey() {
        photo();
        var input = input("STUDIO");
        var body = body(input);
        error("INVALID_ARGUMENT", () -> submissions.submit(user, "foo", body));
        error(
                "INVALID_ARGUMENT",
                () ->
                        submissions.submit(
                                user,
                                key,
                                Map.of("input", input, "previewToken", "x", "unknown", 1)));
        error(
                "PREVIEW_STALE",
                () ->
                        submissions.submit(
                                user,
                                key,
                                Map.of("input", input, "previewToken", "1." + "a".repeat(43))));
        config.setPendingLimit(0);
        error("TASK_CAPACITY_EXCEEDED", () -> submissions.submit(user, key, body));
        config.setPendingLimit(100);
        config.setMinFreeBytes(Long.MAX_VALUE);
        error("TASK_CAPACITY_EXCEEDED", () -> submissions.submit(user, key, body));
        config.setMinFreeBytes(0);
        db.update("UPDATE person SET version=1 WHERE id=?", person);
        error("VERSION_CONFLICT", () -> submissions.submit(user, key, body));
        error("DESIGN_NOT_FOUND", () -> submissions.byKey(user, key));
        GenerationService.list(input.get("participants")).getFirst().put("version", "1");
        assertThat(submissions.submit(user, key, body(input))).containsEntry("status", "QUEUED");
    }

    @Test
    void detailProjectsOnlySelectedItemsAndVisibleResults() throws Exception {
        photo();
        var body = body(input("STUDIO"));
        var group = (String) submissions.submit(user, key, body).get("groupId");
        db.update(
                """
            UPDATE design_group SET status='SUCCEEDED',
            plan_snapshot='{"summary":"完成","imagePrompt":"PRIVATE","participants":[{"roleKey":"p1","dressIds":["81"],"virtualClothing":["虚拟长裤"]}]}'
            WHERE id=?
            """,
                group);
        db.update(
                """
            UPDATE design_participant SET styling_snapshot=JSON_SET(styling_snapshot,'$.items',JSON_ARRAY(
                JSON_OBJECT('dressId','81','ownerPersonId','123','name','外套','fileId','PRIVATE'),
                JSON_OBJECT('dressId','82','ownerPersonId','124','name','UNSELECTED'))),
            plan_snapshot='{"roleKey":"p1","dressIds":["81"],"virtualClothing":["虚拟长裤"]}'
            WHERE group_id=?
            """,
                group);
        db.update(
                "UPDATE design_shot SET status='SUCCEEDED',output_file_id=9007199254741999 WHERE group_id=?",
                group);
        db.update("UPDATE person SET name='新名字' WHERE id=?", person);
        var response =
                mvc.perform(
                                get("/api/designs/" + group)
                                        .requestAttr(AuthGuardFilter.ACCOUNT, account))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.participants[0].name").value("我"))
                        .andExpect(
                                jsonPath("$.data.participants[0].realItems[0].ownerPersonId")
                                        .value("123"))
                        .andExpect(
                                jsonPath("$.data.participants[0].realItems[0].dressId").value("81"))
                        .andExpect(jsonPath("$.data.participants[0].realItems[0].name").value("外套"))
                        .andExpect(
                                jsonPath("$.data.participants[0].virtualClothing[0]").value("虚拟长裤"))
                        .andExpect(
                                jsonPath("$.data.shots[0].outputFileId").value("9007199254741999"))
                        .andExpect(jsonPath("$.data.succeeded").value(1))
                        .andExpect(jsonPath("$.data.actions[0]").value("SAVE"))
                        .andReturn()
                        .getResponse();
        assertThat(response.getContentAsString())
                .doesNotContain(
                        "PRIVATE", "UNSELECTED", "inputSnapshot", "configSnapshot", "imagePrompt");
        var other = new AccountDto("-789991", "other", null);
        for (String path :
                List.of(
                        "/api/designs/" + group,
                        "/api/designs/by-request/" + key,
                        "/api/designs?personId=" + person))
            mvc.perform(get(path).requestAttr(AuthGuardFilter.ACCOUNT, other))
                    .andExpect(status().isNotFound());
        db.update("UPDATE design_group SET hidden_at=NOW(3) WHERE id=?", group);
        error("DESIGN_NOT_FOUND", () -> records.detail(user, group));
        error("DESIGN_NOT_FOUND", () -> submissions.byKey(user, key));
        error("DESIGN_REQUEST_HIDDEN", () -> submissions.submit(user, key, body));
        assertThat(records.designs(user, null, null, null, null).getTotal()).isZero();
    }

    private Long createOwner() {
        db.update(
                """
            INSERT INTO person(user_id,client_request_id,create_hash,name,created_at,updated_at)
            VALUES(?,UUID(),UNHEX(SHA2('owner',256)),'借衣人',NOW(3),NOW(3))
            """,
                user);
        return db.queryForObject(
                "SELECT id FROM person WHERE user_id=? AND id<>?", Long.class, user, person);
    }

    private void dresses(Long owner, Long second) {
        for (long id : List.of(7813L, 7814L)) {
            Long source = id == 7813 ? owner : second;
            file(id, "DRESS");
            db.update("UPDATE file_asset SET person_id=? WHERE id=?", source, id);
            db.update(
                    """
                INSERT INTO dress(id,user_id,person_id,category_id,name,created_at,updated_at)
                SELECT ?,?,?,id,?,NOW(3),NOW(3) FROM dress_category WHERE code='DRESS'
                """,
                    id,
                    user,
                    source,
                    id == 7813 ? "借来的裙子" : "未选裙子");
            db.update(
                    """
                INSERT INTO dress_image(user_id,person_id,dress_id,asset_id,sort_order,created_at,updated_at)
                VALUES(?,?,?,?,0,NOW(3),NOW(3))
                """,
                    user,
                    source,
                    id,
                    id);
        }
    }

    private Map<String, Object> pair(Long owner) {
        photo();
        file(7815, "PERSON_PHOTO");
        db.update("UPDATE file_asset SET person_id=? WHERE id=7815", owner);
        db.update("UPDATE person SET photo_consent_at=NOW(3) WHERE id=?", owner);
        db.update(
                """
            INSERT INTO person_photo(user_id,person_id,file_id,angle,position,created_at,updated_at)
            VALUES(?,?,7815,'PORTRAIT',1,NOW(3),NOW(3))
            """,
                user,
                owner);
        var input = input("STUDIO");
        var first = GenerationService.list(input.get("participants")).getFirst();
        var second = new LinkedHashMap<>(first);
        second.put("roleKey", "p2");
        second.put("personId", owner.toString());
        input.put("participants", List.of(second, first));
        return input;
    }

    @Test
    void pairSharesOneShotAndCandidateWithoutMixingSelectedItems() {
        var owner = createOwner();
        var input = pair(owner);
        dresses(owner, owner);
        var pair = GenerationService.list(input.get("participants"));
        pair.getFirst().put("clothing", Map.of("mode", "WARDROBE"));
        var required = Map.of("dressId", "7813", "ownerPersonId", owner.toString(), "version", "0");
        pair.getLast()
                .put(
                        "clothing",
                        Map.of(
                                "mode",
                                "WARDROBE",
                                "fillMode",
                                "AI",
                                "requiredItems",
                                List.of(required)));
        var request = body(input);
        String group = (String) submissions.submit(user, key, request).get("groupId");
        assertThat(submissions.submit(user, key, request)).containsEntry("groupId", group);
        assertThat(workspace.workspace(user, null).getActiveGroup().getParticipantNames())
                .containsExactly("借衣人", "我");
        for (String filter : Arrays.asList(null, owner.toString(), person.toString())) {
            var page = records.designs(user, "1", "1", filter, null);
            assertThat(page.getTotal()).isOne();
            assertThat(page.getItems().getFirst().getGroupId()).isEqualTo(group);
        }
        assertThat(
                        db.queryForList(
                                "SELECT file_id FROM file_reference WHERE owner_type='DESIGN_GROUP' AND owner_id=? ORDER BY id",
                                Long.class,
                                group))
                .containsExactly(7811L, 7813L, 7814L, 7815L);
        assertThat(
                        db.queryForList(
                                "SELECT role_key FROM design_participant WHERE group_id=? ORDER BY position",
                                String.class,
                                group))
                .containsExactly("p2", "p1");
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenReturn(
                        """
            {"schemaVersion":3,"summary":"同框","imagePrompt":"portrait","participants":[
                {"roleKey":"p1","dressIds":["7813"],"virtualClothing":["围巾"]},
                {"roleKey":"p2","dressIds":["7814"],"virtualClothing":[]}]}
            """);
        executor.execute(
                executor.pending().stream()
                        .filter(row -> row.getGroupId().toString().equals(group))
                        .findFirst()
                        .orElseThrow());
        var result = records.detail(user, group);
        assertThat(result.getShots()).hasSize(1);
        var members = result.getParticipants();
        assertThat(members).hasSize(2);
        assertThat(members.getFirst().getRealItems())
                .singleElement()
                .satisfies(item -> assertThat(item.dressId()).isEqualTo("7814"));
        assertThat(members.getFirst().getVirtualClothing()).isEmpty();
        assertThat(members.getLast().getRealItems())
                .singleElement()
                .satisfies(
                        item -> {
                            assertThat(item.dressId()).isEqualTo("7813");
                            assertThat(item.ownerPersonId()).isEqualTo(owner.toString());
                        });
        assertThat(members.getLast().getVirtualClothing()).containsExactly("围巾");
    }

    @Test
    void signedRolesAreVerifiedWithoutReanalysisAndOnlyBindingsAffectReplay() throws Exception {
        var input = pair(createOwner());
        file(7810, "REFERENCE");
        var reference = new LinkedHashMap<String, Object>();
        reference.put("fileId", "7810");
        reference.put("uses", List.of("POSE", "LIGHT"));
        input.put("references", List.of(reference));
        input.put("frame", Map.of("pose", Map.of("mode", "REFERENCE")));
        when(storage.read("unit", key + 7810, 100)).thenReturn(new byte[100]);
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenReturn(
                        """
            {"roles":[{"referenceRole":"r1","label":"靠窗"},{"referenceRole":"r2","label":"靠门"}]}
            """);
        var preview = previews.preview(user, input);
        var assignment = GenerationService.list(preview.get("referenceSummary")).getFirst();
        var request = Map.of("input", input, "previewToken", preview.get("previewToken"));
        error("PREVIEW_STALE", () -> submissions.submit(user, key, request));
        reference.put("bindings", assignment.get("bindings"));
        reference.put("roleToken", assignment.get("roleToken"));
        String group = (String) submissions.submit(user, key, request).get("groupId");
        assertThat(
                        db.queryForObject(
                                "SELECT input_snapshot FROM design_group WHERE id=?",
                                String.class,
                                group))
                .contains("bindings", "靠窗")
                .doesNotContain("roleToken");
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM file_reference WHERE owner_id=? AND role='REFERENCE'",
                                Integer.class,
                                group))
                .isOne();
        reference.put("roleToken", "expired");
        assertThat(submissions.submit(user, key, request)).containsEntry("groupId", group);
        reference.put(
                "bindings",
                List.of(
                        Map.of("roleKey", "p2", "referenceRole", "r2", "uses", List.of("POSE")),
                        Map.of("roleKey", "p1", "referenceRole", "r1", "uses", List.of("POSE"))));
        error("IDEMPOTENCY_CONFLICT", () -> submissions.submit(user, key, request));
        verify(gateway, times(1)).plan(anyMap(), anyString(), anyString(), anyList());
        verify(storage, times(1)).read(anyString(), anyString(), anyInt());
    }

    @Test
    void borrowedDressRetainsItsOwnerButOnlyWearerFindsTheResult() {
        photo();
        var owner = createOwner();
        dresses(owner, person);
        var input = input("STUDIO");
        var required = Map.of("dressId", "7813", "ownerPersonId", owner.toString(), "version", "0");
        GenerationService.list(input.get("participants"))
                .getFirst()
                .put("clothing", Map.of("mode", "WARDROBE", "requiredItems", List.of(required)));
        String id = (String) submissions.submit(user, key, body(input)).get("groupId");
        assertThat(
                        db.queryForList(
                                "SELECT file_id FROM file_reference WHERE user_id=? AND role='DRESS' ORDER BY position",
                                Long.class,
                                user))
                .containsExactly(7813L, 7814L);
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenReturn(
                        """
            {"schemaVersion":3,"summary":"只选借来的裙子","participants":[{"roleKey":"p1","dressIds":["7813"],"virtualClothing":[]}],"imagePrompt":"portrait"}
            """);
        executor.execute(
                executor.pending().stream()
                        .filter(r -> r.getGroupId().toString().equals(id))
                        .findFirst()
                        .orElseThrow());
        var actor = records.detail(user, id).getParticipants().getFirst();
        assertThat(actor.getRealItems())
                .singleElement()
                .satisfies(
                        item -> {
                            assertThat(item.dressId()).isEqualTo("7813");
                            assertThat(item.ownerPersonId()).isEqualTo(owner.toString());
                            assertThat(item.name()).isEqualTo("借来的裙子");
                        });
        assertThat(records.designs(user, null, null, owner.toString(), null).getTotal()).isZero();
        assertThat(records.designs(user, null, null, person.toString(), null).getTotal()).isOne();
    }

    @Test
    void evaluationNeedsNeitherPhotoNorShotAndTryOnProducesOne() throws Exception {
        file(7812, "DRESS");
        db.update(
                "INSERT INTO outfit(id,user_id,person_id,name,created_at,updated_at) VALUES(7821,?,?,'通勤',NOW(3),NOW(3))",
                user,
                person);
        db.update(
                """
            INSERT INTO outfit_item(user_id,person_id,outfit_id,dress_id,position,snapshot,created_at,updated_at)
            VALUES(?,?,7821,7812,0,'{"dressId":"7812","dressName":"裙子","imageFileIds":["7812"],"categoryCode":"DRESS"}',NOW(3),NOW(3))
            """,
                user,
                person);
        config.setMinFreeBytes(Long.MAX_VALUE);
        var evaluation =
                (String)
                        submissions
                                .submit(user, key, body(input("OUTFIT_EVALUATION")))
                                .get("groupId");
        assertThat(records.detail(user, evaluation).getShots()).isEmpty();
        assertThat(
                        db.queryForList(
                                "SELECT file_id FROM file_reference WHERE user_id=?",
                                Long.class,
                                user))
                .containsExactly(7812L);
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenReturn(
                        """
            {"schemaVersion":3,"summary":"评价","participants":[{"roleKey":"p1","dressIds":["7812"],"virtualClothing":[]}],"imagePrompt":""}
            """);
        executor.execute(
                executor.pending().stream()
                        .filter(r -> r.getGroupId().toString().equals(evaluation))
                        .findFirst()
                        .orElseThrow());
        assertThat(records.detail(user, evaluation).getSummary()).isEqualTo("评价");
        assertThat(submissions.byKey(user, key)).containsEntry("status", "SUCCEEDED");
        verify(gateway, never()).generate(anyMap(), anyString(), anyList());
        config.setMinFreeBytes(0);
        error("PERSON_PHOTO_REQUIRED", () -> body(input("OUTFIT_TRY_ON")));
        photo();
        error("WARDROBE_INCOMPLETE", () -> body(input("OUTFIT_TRY_ON")));
        db.update(
                """
            INSERT INTO dress(id,user_id,person_id,category_id,name,created_at,updated_at)
            SELECT 7812,?,?,id,'裙子',NOW(3),NOW(3) FROM dress_category WHERE code='DRESS'
            """,
                user,
                person);
        db.update(
                "INSERT INTO dress_image(user_id,person_id,dress_id,asset_id,sort_order,created_at,updated_at) VALUES(?,?,7812,7812,0,NOW(3),NOW(3))",
                user,
                person);
        var original = body(input("OUTFIT_TRY_ON"));
        db.update("UPDATE outfit SET revision=revision+1 WHERE user_id=?", user);
        error(
                "OUTFIT_CHANGED",
                () -> submissions.submit(user, UUID.randomUUID().toString(), original));
        var updated = input("OUTFIT_TRY_ON");
        var actor = GenerationService.list(updated.get("participants")).getFirst();
        actor.put("clothing", Map.of("mode", "FIXED", "outfitId", "7821", "revision", "1"));
        var image =
                (String)
                        submissions
                                .submit(user, UUID.randomUUID().toString(), body(updated))
                                .get("groupId");
        assertThat(records.detail(user, image).getShots()).hasSize(1);
        assertThat(
                        records.designs(user, "1", "1", person.toString(), null)
                                .getItems()
                                .getFirst()
                                .getGroupId())
                .isEqualTo(image);
        mvc.perform(
                        get("/api/designs?page=2&pageSize=1&personId=" + person)
                                .requestAttr(AuthGuardFilter.ACCOUNT, account))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items[0].groupId").value(evaluation))
                .andExpect(jsonPath("$.data.items[0].participants[0].realItems").doesNotExist());
        assertThat(records.designs(user, null, null, null, "OUTFIT_EVALUATION").getTotal()).isOne();
        assertThat(records.designs(user, null, null, null, "STUDIO").getTotal()).isZero();
        error("INVALID_REQUEST", () -> records.designs(user, null, "101", null, null));
        error("INVALID_REQUEST", () -> records.designs(user, null, null, null, "NOT_A_KIND"));
    }

    @Test
    void submittedSettingsOnlyExposeFrozenLabelsForEachRoleAndFallbackForOlderSnapshots() {
        var owner = createOwner();
        var input = pair(owner);
        dresses(owner, owner);
        var actors = GenerationService.list(input.get("participants"));
        actors.getFirst()
                .put(
                        "clothing",
                        Map.of(
                                "mode",
                                "WARDROBE",
                                "inspiration",
                                Map.of("key", "minimal-gray-layers", "version", "v1")));
        actors.getLast()
                .put("hair", Map.of("mode", "CATALOG", "key", "classic-bob", "version", "v2"));
        input.put(
                "frame",
                Map.of("scene", Map.of("mode", "CATALOG", "key", "WUGONG", "version", "v2")));
        var group = (String) submissions.submit(user, key, body(input)).get("groupId");
        var settings = records.detail(user, group).getSettings();
        var scene = studio.detail("SCENE", "WUGONG");
        assertThat(settings)
                .contains(
                        new Setting("我 · 发型", "齐刘海波波头"),
                        new Setting("借衣人 · 穿搭", "灰白层次通勤"),
                        new Setting("场景", scene.name()));
        assertThat(settings.toString())
                .doesNotContain("classic-bob", "minimal-gray-layers", "WUGONG", key);
        db.update(
                """
            UPDATE design_group SET input_snapshot=JSON_REMOVE(input_snapshot,
                '$.participants[1].hairstyle.name', '$.participants[0].outfitInspiration.name',
                '$.catalogSources.scene.name')
            WHERE user_id=? AND id=?
            """,
                user,
                group);
        assertThat(records.detail(user, group).getSettings())
                .contains(
                        new Setting("我 · 发型", "图库"),
                        new Setting("借衣人 · 穿搭", "衣橱搭配"),
                        new Setting("场景", scene.presets().get("scene")));
    }

    @Test
    void pairUsesOneFrozenSceneAlongsideBothIdentitiesInPlanningAndGeneration() throws Exception {
        var input = pair(createOwner());
        input.put(
                "frame",
                Map.of("scene", Map.of("mode", "CATALOG", "key", "WUGONG", "version", "v2")));
        var scene = studio.detail("SCENE", "WUGONG");
        byte[] photo = studio.reference(scene);
        var group = (String) submissions.submit(user, key, body(input)).get("groupId");
        assertThat(submissions.submit(user, key, Map.of("input", input, "previewToken", "expired")))
                .containsEntry("groupId", group);
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenReturn(
                        """
            {"schemaVersion":3,"summary":"双人徒步","imagePrompt":"portrait","participants":[
                {"roleKey":"p1","dressIds":[],"virtualClothing":[]},
                {"roleKey":"p2","dressIds":[],"virtualClothing":[]}]}
            """);
        when(gateway.generate(anyMap(), anyString(), anyList()))
                .thenReturn(ImageProcessorTest.png(15, 20));
        advanceGroup(group, 2);
        var inputs = org.mockito.ArgumentCaptor.<List<GenerationGateway.Image>>captor();
        var prompts = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(gateway)
                .plan(anyMap(), contains("environment only"), prompts.capture(), inputs.capture());
        verify(gateway).generate(anyMap(), prompts.capture(), inputs.capture());
        assertThat(prompts.getAllValues())
                .allSatisfy(
                        prompt ->
                                assertThat(prompt)
                                        .contains(scene.presets().get("scene"))
                                        .doesNotContain(
                                                scene.image().filename(),
                                                "imageSha256",
                                                "referenceBytes"));
        assertThat(inputs.getAllValues())
                .allSatisfy(
                        images -> {
                            assertThat(images)
                                    .extracting(GenerationGateway.Image::getImageId)
                                    .containsExactlyInAnyOrder(
                                            "person:p1:PORTRAIT:1",
                                            "person:p2:PORTRAIT:1",
                                            "catalog-scene uses=SCENE");
                            assertThat(images.getLast().getBytes()).isEqualTo(photo);
                        });
    }

    @Test
    void variantSeriesKeepsBothSubjectsAndSceneButAppliesCatalogPoseOnlyToFirstShot()
            throws Exception {
        var input = pair(createOwner());
        var pose = studio.detail("POSE", "RIDGE_PAIR");
        input.put(
                "frame",
                Map.of(
                        "scene",
                        Map.of("mode", "CATALOG", "key", "WUGONG", "version", "v2"),
                        "pose",
                        Map.of(
                                "mode",
                                "CATALOG",
                                "key",
                                pose.key(),
                                "version",
                                pose.version(),
                                "roleOrder",
                                List.of("p2", "p1"))));
        input.put("output", Map.of("count", 2, "variation", "POSE_VARIANTS"));
        var group = (String) submissions.submit(user, key, body(input)).get("groupId");
        assertThat(records.detail(user, group).getSettings())
                .contains(
                        new Setting("动作", pose.name()),
                        new Setting("场景", studio.detail("SCENE", "WUGONG").name()));
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenReturn(
                        """
            {"schemaVersion":3,"summary":"双人徒步","imagePrompt":"portrait","participants":[
                {"roleKey":"p1","dressIds":[],"virtualClothing":[]},
                {"roleKey":"p2","dressIds":[],"virtualClothing":[]}],
                "shots":[{"position":1,"imagePrompt":"walking"},{"position":2,"imagePrompt":"resting"}]}
            """);
        when(gateway.generate(anyMap(), anyString(), anyList()))
                .thenReturn(ImageProcessorTest.png(15, 20));
        advanceGroup(group, 5);
        assertThat(records.detail(user, group).getShots())
                .allSatisfy(shot -> assertThat(shot.getStatus()).isEqualTo("SUCCEEDED"));
        var inputs = org.mockito.ArgumentCaptor.<List<GenerationGateway.Image>>captor();
        var prompts = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(gateway)
                .plan(anyMap(), contains("shot 1 only"), prompts.capture(), inputs.capture());
        verify(gateway, times(2)).generate(anyMap(), prompts.capture(), inputs.capture());
        for (int i = 0; i < 3; i++) {
            var prompt = prompts.getAllValues().get(i);
            var images = inputs.getAllValues().get(i);
            assertThat(prompt)
                    .contains(studio.detail("SCENE", "WUGONG").presets().get("scene"))
                    .doesNotContain(
                            "imageSha256", "referenceBytes", "sceneCategories", "originalPosition");
            if (i < 2)
                assertThat(prompt).contains(pose.presets().get("pose"), "左前领路（p2）", "右后跟随（p1）");
            else
                assertThat(prompt)
                        .contains("resting")
                        .doesNotContain(pose.presets().get("pose"), "左前领路", "walking");
            var expected =
                    new ArrayList<>(
                            List.of(
                                    "person:p1:PORTRAIT:1",
                                    "person:p2:PORTRAIT:1",
                                    "catalog-scene uses=SCENE"));
            if (i < 2 && pose.image() != null) {
                expected.add("catalog-pose uses=POSE");
                assertThat(images.getLast().getBytes()).isEqualTo(studio.reference(pose));
            }
            assertThat(images)
                    .extracting(GenerationGateway.Image::getImageId)
                    .containsExactlyInAnyOrderElementsOf(expected);
        }
    }

    @Test
    void templateOverrideFollowsRoleAndOnlyEffectivePresetsReachBothModels() throws Exception {
        var owner = createOwner();
        var input = pair(owner);
        input.put("origin", "TEMPLATE");
        input.put("template", Map.of("key", "SUNSET_PAIR", "version", "v1"));
        var p1 = GenerationService.list(input.get("participants")).getLast();
        var initial = previews.preview(user, input);
        p1.put("hair", Map.of("mode", "KEEP"));
        var request = body(input);
        error(
                "PREVIEW_STALE",
                () ->
                        submissions.submit(
                                user,
                                key,
                                Map.of(
                                        "input",
                                        input,
                                        "previewToken",
                                        initial.get("previewToken"))));
        db.update("UPDATE person SET status='ARCHIVED' WHERE id=?", owner);
        error("ACTION_NOT_ALLOWED", () -> submissions.submit(user, key, request));
        db.update("UPDATE person SET status='ACTIVE' WHERE id=?", owner);
        var group = (String) submissions.submit(user, key, request).get("groupId");
        assertThat(records.detail(user, group).getSettings())
                .contains(
                        new Setting("写真模板", studio.detail("TEMPLATE", "SUNSET_PAIR").name()),
                        new Setting("我 · 发型", "保留原样"));
        var snapshot =
                db.queryForObject(
                        "SELECT input_snapshot FROM design_group WHERE id=? AND origin='TEMPLATE'",
                        String.class,
                        group);
        assertThat(snapshot)
                .contains("SUNSET_PAIR", "imageSha256", "presetDigest", "短发")
                .doesNotContain("长卷发");
        assertThat(submissions.submit(user, key, Map.of("input", input, "previewToken", "expired")))
                .containsEntry("groupId", group);
        p1.remove("hair");
        error("IDEMPOTENCY_CONFLICT", () -> submissions.submit(user, key, request));
        var reopened = previews.preview(user, input);
        assertThat(reopened.get("participants")).isEqualTo(initial.get("participants"));
        assertThat(reopened.get("participants").toString()).contains("长卷发", "短发");
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenReturn(
                        """
            {"schemaVersion":3,"summary":"合影","imagePrompt":"portrait","participants":[
                {"roleKey":"p1","dressIds":[],"virtualClothing":["长裙"]},
                {"roleKey":"p2","dressIds":[],"virtualClothing":["衬衫"]}]}
            """);
        when(gateway.generate(anyMap(), anyString(), anyList()))
                .thenReturn(ImageProcessorTest.png(15, 20));
        for (int i = 0; i < 2; i++)
            executor.execute(
                    executor.pending().stream()
                            .filter(row -> row.getGroupId().toString().equals(group))
                            .findFirst()
                            .orElseThrow());
        var prompts = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(gateway)
                .plan(
                        anyMap(),
                        anyString(),
                        prompts.capture(),
                        argThat(images -> images.size() == 2));
        verify(gateway)
                .generate(anyMap(), prompts.capture(), argThat(images -> images.size() == 2));
        assertThat(prompts.getAllValues())
                .allSatisfy(
                        prompt ->
                                assertThat(prompt)
                                        .contains(
                                                "牵手",
                                                "沙滩",
                                                "短发",
                                                "浅蓝色",
                                                "吊带长裙",
                                                "暖色夕阳",
                                                "FULL_BODY",
                                                "KEEP")
                                        .doesNotContain(
                                                "SUNSET_PAIR",
                                                "长卷发",
                                                "imageSha256",
                                                "catalogSources"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "2,SAME_PLAN",
        "4,POSE_VARIANTS",
        "6,FREE_SERIES"
    })
    void seriesAdmissionIsAtomicBoundToPreviewAndReplayableAfterLimitsFall(
            int count, String variation) {
        photo();
        var input = input("STUDIO");
        var output = Map.of("count", count, "variation", variation);
        input.put("output", output);
        var initial = previews.preview(user, input);
        assertThat(initial).containsEntry("output", output);
        var request = Map.of("input", input, "previewToken", initial.get("previewToken"));
        config.setMaxShots(count - 1);
        error("INVALID_ARGUMENT", () -> previews.preview(user, input));
        error("INVALID_ARGUMENT", () -> submissions.submit(user, key, request));
        assertThat(previews.capabilities())
                .containsEntry(
                        "outputCounts",
                        List.of(1, 2, 4, 6).stream().filter(n -> n < count).toList());
        config.setMaxShots(6);
        input.remove("output");
        error("PREVIEW_STALE", () -> submissions.submit(user, key, request));
        input.put("output", output);
        config.setPendingShotLimit(count - 1);
        error("TASK_CAPACITY_EXCEEDED", () -> submissions.submit(user, key, request));
        error("DESIGN_NOT_FOUND", () -> submissions.byKey(user, key));
        config.setPendingShotLimit(count);
        var receipt = submissions.submit(user, key, request);
        var group = receipt.get("groupId");
        assertThat(
                        db.queryForObject(
                                "SELECT variation FROM design_group WHERE id=? AND shot_count=?",
                                String.class,
                                group,
                                count))
                .isEqualTo(variation);
        assertThat(
                        db.queryForList(
                                "SELECT position FROM design_shot WHERE group_id=? AND status='WAITING_PLAN' ORDER BY position",
                                Integer.class,
                                group))
                .containsExactlyElementsOf(
                        java.util.stream.IntStream.rangeClosed(1, count).boxed().toList());
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM file_reference WHERE user_id=?",
                                Integer.class,
                                user))
                .isOne();
        config.setMaxShots(1);
        assertThat(submissions.submit(user, key, request)).isEqualTo(receipt);
        input.put(
                "output",
                Map.of(
                        "count",
                        count,
                        "variation",
                        "FREE_SERIES".equals(variation) ? "SAME_PLAN" : "FREE_SERIES"));
        error("IDEMPOTENCY_CONFLICT", () -> submissions.submit(user, key, request));
        verifyNoInteractions(gateway);
    }

    @Test
    void resumeKeyCanFindTheGroupButNeverReplaysItsOriginalCreation() {
        photo();
        var request = body(input("STUDIO"));
        var receipt = submissions.submit(user, key, request);
        var resumeKey = UUID.randomUUID().toString();
        db.update(
                "UPDATE design_group SET resume_request_id=?,resume_hash=UNHEX(SHA2('resume',256)) WHERE id=?",
                resumeKey,
                receipt.get("groupId"));
        assertThat(submissions.byKey(user, resumeKey)).isEqualTo(receipt);
        error("IDEMPOTENCY_CONFLICT", () -> submissions.submit(user, resumeKey, request));
        assertThat(submissions.submit(user, key, request)).isEqualTo(receipt);
    }

    private Map<String, Object> extendThird() throws Exception {
        photo();
        var input = input("STUDIO");
        input.put("output", Map.of("count", 4, "variation", "POSE_VARIANTS"));
        GenerationService.list(input.get("participants"))
                .getFirst()
                .put("clothing", Map.of("mode", "AI"));
        String source = (String) submissions.submit(user, key, body(input)).get("groupId");
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenReturn(
                        """
            {"schemaVersion":3,"summary":"设计","imagePrompt":"shared","participants":[
            {"roleKey":"p1","dressIds":[],"virtualClothing":["羊毛衫"]}],"shots":[
            {"position":1,"imagePrompt":"first pose"},{"position":2,"imagePrompt":"second pose"},
            {"position":3,"imagePrompt":"third pose"},{"position":4,"imagePrompt":"fourth pose"}]}
            """);
        when(gateway.generate(anyMap(), anyString(), anyList()))
                .thenReturn(ImageProcessorTest.png(15, 20));
        advanceGroup(source, 9);
        var shots = records.detail(user, source).getShots();
        assertThat(shots)
                .hasSize(4)
                .allSatisfy(shot -> assertThat(shot.getStatus()).isEqualTo("SUCCEEDED"));
        var edit = input("STUDIO");
        edit.put("origin", "CONTINUE");
        edit.put("source", Map.of("groupId", source, "shotId", shots.get(2).getShotId()));
        GenerationService.list(edit.get("participants")).getFirst().put("gaze", "看向左侧");
        return edit;
    }

    private void advanceGroup(String group, int count) {
        for (int i = 0; i < count; i++)
            executor.execute(
                    executor.pending().stream()
                            .filter(row -> row.getGroupId().toString().equals(group))
                            .findFirst()
                            .orElseThrow());
    }

    @Test
    void selectedShotRetainedIndependentlyAfterDeletion() throws Exception {
        var edit = extendThird();
        var source = GenerationService.map(edit.get("source"));
        var preview = previews.preview(user, edit);
        var file = GenerationService.map(preview.get("source")).get("outputFileId");
        var original = records.detail(user, (String) source.get("groupId"));
        assertThat(file).isEqualTo(original.getShots().get(2).getOutputFileId());
        assertThat(preview.get("participants").toString()).contains("SOURCE", "看向左侧");
        assertThat(preview.toString()).doesNotContain("third pose");
        String retry = UUID.randomUUID().toString();
        var request = body(edit);
        String child = (String) submissions.submit(user, retry, request).get("groupId");
        assertThat(
                        db.queryForObject(
                                "select count(*) from file_reference where owner_type='DESIGN_GROUP' and owner_id=? and role='OUTPUT' and file_id=?",
                                Integer.class,
                                child,
                                file))
                .isOne();
        assertThat(
                        db.queryForObject(
                                "select input_snapshot from design_group where id=?",
                                String.class,
                                child))
                .contains("third pose", "羊毛衫")
                .doesNotContain("first pose", "fourth pose");
        assertThat(
                        db.queryForObject(
                                "select count(distinct series_id) from design_group where user_id=?",
                                Integer.class,
                                user))
                .isOne();
        db.update(
                "update design_shot set deleted_at=now(3),output_file_id=null where id=?",
                source.get("shotId"));
        db.update(
                "delete from file_reference where owner_type='DESIGN_SHOT' and owner_id=?",
                source.get("shotId"));
        error("SOURCE_NOT_FOUND", () -> previews.preview(user, edit));
        assertThat(submissions.submit(user, retry, request).get("groupId")).isEqualTo(child);
        reset(gateway);
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenReturn(
                        """
            {"schemaVersion":3,"summary":"转头","imagePrompt":"altered gaze","participants":[
            {"roleKey":"p1","dressIds":[],"virtualClothing":[]}]}
            """);
        when(gateway.generate(anyMap(), anyString(), anyList()))
                .thenReturn(ImageProcessorTest.png(15, 20));
        advanceGroup(child, 3);
        assertThat(records.detail(user, child).getShots().getFirst().getStatus())
                .isEqualTo("SUCCEEDED");
        verify(gateway)
                .plan(
                        anyMap(),
                        anyString(),
                        contains("羊毛衫"),
                        argThat(images -> images.size() == 2));
        verify(gateway).generate(anyMap(), contains("看向左侧"), argThat(images -> images.size() == 2));
    }

    @Autowired StudioSeriesService series;

    @Test
    void seriesPagesCoverConflictAndChangedOutfitStartsNewSeries() throws Exception {
        var edit = extendThird();
        var ids = GenerationService.map(edit.get("source"));
        var seriesId =
                db.queryForObject(
                        "SELECT CAST(series_id AS CHAR) FROM design_group WHERE id=?",
                        String.class,
                        ids.get("groupId"));
        var originals = records.detail(user, (String) ids.get("groupId")).getShots();
        var page = series.pageOf(user, seriesId, "2", "2");
        assertThat(page)
                .doesNotContainKey("coverShot")
                .containsEntry("total", 4L)
                .containsEntry("version", "0")
                .containsEntry("coverShotId", originals.getFirst().getShotId());
        assertThat(series.pageOf(user, seriesId, "1", "2").get("coverShot"))
                .isEqualTo(((List<?>) page.get("items")).getLast());
        assertThat(((List<?>) page.get("items"))).hasSize(2);
        assertThat(
                        json.readTree(json.writeValueAsString(page))
                                .path("items")
                                .get(0)
                                .path("shotId")
                                .asString())
                .isEqualTo(originals.get(1).getShotId());
        error("SERIES_NOT_FOUND", () -> series.pageOf(user + 1, seriesId, "1", "1"));
        mvc.perform(
                        put("/api/design-series/" + seriesId + "/cover")
                                .requestAttr(AuthGuardFilter.ACCOUNT, account)
                                .contentType("application/json")
                                .content(
                                        json.writeValueAsString(
                                                Map.of(
                                                        "shotId",
                                                        ids.get("shotId"),
                                                        "version",
                                                        "0"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value("1"))
                .andExpect(jsonPath("$.data.coverShotId").value(ids.get("shotId")));
        error(
                "VERSION_CONFLICT",
                () ->
                        series.cover(
                                user,
                                seriesId,
                                Map.of("shotId", ids.get("shotId"), "version", "0")));
        error(
                "SERIES_NOT_FOUND",
                () -> series.cover(user, seriesId, Map.of("shotId", "99999999", "version", "1")));
        mvc.perform(
                        get("/api/design-series/" + seriesId + "/shots?page=1&pageSize=1")
                                .requestAttr(AuthGuardFilter.ACCOUNT, account))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.total").value(4))
                .andExpect(jsonPath("$.data.version").value("1"))
                .andExpect(jsonPath("$.data.coverShot.groupId").value(ids.get("groupId")))
                .andExpect(jsonPath("$.data.coverShot.shotId").value(ids.get("shotId")))
                .andExpect(jsonPath("$.data.coverShot.position").value(3))
                .andExpect(
                        jsonPath("$.data.coverShot.outputFileId")
                                .value(originals.get(2).getOutputFileId()))
                .andExpect(
                        jsonPath("$.data.items[0].shotId").value(originals.getLast().getShotId()))
                .andExpect(jsonPath("$.data.coverShotId").value(ids.get("shotId")));
        GenerationService.list(edit.get("participants"))
                .getFirst()
                .put("clothing", Map.of("mode", "KEEP"));
        var child =
                submissions.submit(user, UUID.randomUUID().toString(), body(edit)).get("groupId");
        assertThat(
                        db.queryForObject(
                                "SELECT CAST(series_id AS CHAR) FROM design_group WHERE id=?",
                                String.class,
                                child))
                .isNotNull()
                .isNotEqualTo(seriesId);
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM design_shot WHERE group_id=?",
                                Integer.class,
                                ids.get("groupId")))
                .isEqualTo(4);
    }

    @Test
    void sourceVersionOwnershipBudgetAndSameRoleNewPerson() throws Exception {
        var edit = extendThird();
        error("SOURCE_NOT_FOUND", () -> previews.preview(user + 1, edit));
        var changed = new LinkedHashMap<>(edit);
        changed.put(
                "source",
                Map.of(
                        "groupId",
                        "99999999",
                        "shotId",
                        GenerationService.map(edit.get("source")).get("shotId")));
        error("SOURCE_NOT_FOUND", () -> previews.preview(user, changed));
        config.setImageMaxImages(1);
        error("REFERENCE_BUDGET_EXCEEDED", () -> previews.preview(user, edit));
        config.setImageMaxImages(10);
        var original = body(edit);
        var source = GenerationService.map(edit.get("source"));
        String g = (String) source.get("groupId");
        String shot = records.detail(user, g).getShots().getFirst().getShotId();
        changed.put("source", Map.of("groupId", g, "shotId", shot));
        error(
                "PREVIEW_STALE",
                () ->
                        submissions.submit(
                                user,
                                UUID.randomUUID().toString(),
                                Map.of(
                                        "input",
                                        changed,
                                        "previewToken",
                                        original.get("previewToken"))));
        var other = createOwner();
        db.update("UPDATE person SET photo_consent_at=NOW(3) WHERE id=?", other);
        file(7808, "PERSON_PHOTO");
        db.update("UPDATE file_asset SET person_id=? WHERE id=7808", other);
        db.update(
                """
            INSERT INTO person_photo(user_id,person_id,file_id,angle,position,created_at,updated_at)
            VALUES(?,?,7808,'PORTRAIT',1,NOW(3),NOW(3))
            """,
                user,
                other);
        GenerationService.list(edit.get("participants"))
                .getFirst()
                .put("personId", other.toString());
        var preview = previews.preview(user, edit);
        assertThat(preview.get("participants").toString())
                .contains("KEEP")
                .doesNotContain("SOURCE", "羊毛衫");
        var child =
                submissions.submit(user, UUID.randomUUID().toString(), body(edit)).get("groupId");
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(DISTINCT series_id) FROM design_group WHERE id IN (?,?)",
                                Integer.class,
                                child,
                                g))
                .isEqualTo(2);
    }

    private String submitGroup(Map<String, Object> input) {
        return (String)
                submissions.submit(user, UUID.randomUUID().toString(), body(input)).get("groupId");
    }

    @Test
    void tasksAreOrderedAndWaitingCancellationIsIdempotentAndCannotCancelPromotedGroup()
            throws Exception {
        photo();
        var input = input("STUDIO");
        String first = submitGroup(input);
        input.put("requirements", "换成日落背景");
        String second = submitGroup(input);
        String third = submitGroup(input);
        String last = submitGroup(input);
        config.setPendingLimit(4);
        error("TASK_CAPACITY_EXCEEDED", () -> submitGroup(input));
        config.setPendingLimit(100);
        config.setPendingShotLimit(4);
        error("TASK_CAPACITY_EXCEEDED", () -> submitGroup(input));
        config.setPendingShotLimit(100);
        assertThat(executor.pending()).filteredOn(a -> a.getUserId().equals(user)).hasSize(1);
        mvc.perform(
                        get("/api/designs/tasks?pageSize=3")
                                .requestAttr(AuthGuardFilter.ACCOUNT, account))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(4))
                .andExpect(jsonPath("$.data.items[0].waitingCount").value(3))
                .andExpect(jsonPath("$.data.items[0].groupId").value(first))
                .andExpect(jsonPath("$.data.items[1].groupId").value(second))
                .andExpect(jsonPath("$.data.items[2].groupId").value(third))
                .andExpect(jsonPath("$.data.items[2].requirements").value("换成日落背景"));
        var path = "/api/designs/" + second + "/cancel";
        mvc.perform(post(path).requestAttr(AuthGuardFilter.ACCOUNT, account))
                .andExpect(status().isBadRequest());
        mvc.perform(
                        post(path + "?expected=WAITING")
                                .requestAttr(AuthGuardFilter.ACCOUNT, account)
                                .content("{}"))
                .andExpect(status().isBadRequest());
        for (int i = 0; i < 2; i++) {
            mvc.perform(
                            post(path + "?expected=WAITING")
                                    .requestAttr(AuthGuardFilter.ACCOUNT, account))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("CANCELLED"))
                    .andExpect(jsonPath("$.data.shots[0].status").value("CANCELLED"))
                    .andExpect(jsonPath("$.data.waitingCount").value(2));
        }
        queue.cancel(user, first, "ACTIVE");
        mvc.perform(
                        post("/api/designs/" + third + "/cancel?expected=WAITING")
                                .requestAttr(AuthGuardFilter.ACCOUNT, account))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ACTION_NOT_ALLOWED"));
        assertThat(records.detail(user, third).getStatus()).isEqualTo("QUEUED");
        assertThat(records.detail(user, last).getStatus()).isEqualTo("WAITING");
        queue.cancel(user, third, "ACTIVE");
        assertThat(records.detail(user, last).getStatus()).isEqualTo("QUEUED");
        queue.cancel(user, last, "ACTIVE");
        assertThat(workspace.workspace(user, null).getActiveGroup()).isNull();
        assertThat(records.tasks(user, null, null).getTotal()).isEqualTo(4);
        assertThat(records.designs(user, null, null, null, null).getTotal()).isZero();
        verifyNoInteractions(gateway);
    }

    @Test
    void visibleRoundTreeIncludesBranchesAndCancelledSlotsUntilParentDeleted() throws Exception {
        var edit = extendThird();
        String root = (String) GenerationService.map(edit.get("source")).get("groupId");
        String first = submitGroup(edit);
        String second = submitGroup(edit);
        queue.cancel(user, second, "WAITING");
        String unrelated = submitGroup(input("STUDIO"));
        String path = "/api/designs/" + first + "/rounds";
        mvc.perform(get(path + "?pageSize=2").requestAttr(AuthGuardFilter.ACCOUNT, account))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items[0].groupId").value(second))
                .andExpect(jsonPath("$.data.items[0].roundNumber").value(3))
                .andExpect(jsonPath("$.data.items[0].status").value("CANCELLED"))
                .andExpect(jsonPath("$.data.items[1].sourceRoundNumber").value(1))
                .andExpect(jsonPath("$.data.items[1].sourcePosition").value(3))
                .andExpect(jsonPath("$.data.items[1].groupId").value(first));
        mvc.perform(get("/api/designs/" + first).requestAttr(AuthGuardFilter.ACCOUNT, account))
                .andExpect(jsonPath("$.data.settings").isNotEmpty());
        assertThat(records.rounds(user, second, "2", "2").getItems().getFirst().getGroupId())
                .isEqualTo(root);
        assertThat(records.rounds(user, unrelated, null, null).getTotal()).isOne();
        assertThat(records.rounds(user, root, "100", "2").getItems()).isEmpty();
        var other = new AccountDto("-789991", "other", null);
        mvc.perform(get(path).requestAttr(AuthGuardFilter.ACCOUNT, other))
                .andExpect(status().isNotFound());
        mvc.perform(get(path + "?page=0").requestAttr(AuthGuardFilter.ACCOUNT, account))
                .andExpect(status().isBadRequest());
        mvc.perform(
                        get("/api/designs/tasks?pageSize=101")
                                .requestAttr(AuthGuardFilter.ACCOUNT, account))
                .andExpect(status().isBadRequest());
        db.update("UPDATE design_group SET hidden_at=NOW(3) WHERE id=?", second);
        error("DESIGN_NOT_FOUND", () -> records.rounds(user, second, null, null));
        error("DESIGN_NOT_FOUND", () -> queue.cancel(user, second, "WAITING"));
        assertThat(records.rounds(user, root, null, null).getTotal()).isEqualTo(2);
        lifecycle.remove(user, root);
        assertThat(records.rounds(user, first, null, null).getTotal()).isOne();
        assertThat(records.detail(user, first).getSourceGroupId()).isNull();
    }

    @Test
    void queuedPersonCannotBeArchivedAndInputFilesAreRetained() {
        Long owner = createOwner();
        var pair = pair(owner);
        submitGroup(input("STUDIO"));
        String waiting = submitGroup(pair);
        error("ACTION_NOT_ALLOWED", () -> people.archive(user, owner, "{\"version\":\"0\"}"));
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM file_reference WHERE user_id=? AND owner_id=? AND file_id=7815",
                                Integer.class,
                                user,
                                waiting))
                .isOne();
        queue.cancel(user, waiting, "WAITING");
        people.archive(user, owner, "{\"version\":\"0\"}");
    }

    private String runningGroup() throws Exception {
        photo();
        var input = input("STUDIO");
        input.put("output", Map.of("count", 2, "variation", "POSE_VARIANTS"));
        GenerationService.list(input.get("participants"))
                .getFirst()
                .put("clothing", Map.of("mode", "AI"));
        String id = submitGroup(input);
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList())).thenReturn(validPlan());
        when(gateway.generate(anyMap(), anyString(), anyList()))
                .thenReturn(ImageProcessorTest.png(15, 20));
        return id;
    }

    private static String validPlan() {
        return """
            {"schemaVersion":3,"summary":"设计","imagePrompt":"shared","participants":[
            {"roleKey":"p1","dressIds":[],"virtualClothing":["羊毛衫"]}],"shots":[
            {"position":1,"imagePrompt":"first pose"},{"position":2,"imagePrompt":"second pose"}]}
            """;
    }

    @Test
    void cancellationBetweenClaimAndBindingPreventsSending() throws Exception {
        String id = runningGroup();
        advanceGroup(id, 1);
        String next = submitGroup(input("STUDIO"));
        when(storage.signedUrl(anyString(), anyString(), anyLong()))
                .thenAnswer(
                        call -> {
                            assertThat(queue.cancel(user, id, "ACTIVE").getStatus())
                                    .isEqualTo("CANCELLED");
                            return "https://image.invalid/";
                        });
        advanceGroup(id, 1);
        verify(gateway, never()).generate(anyMap(), anyString(), anyList());
        assertThat(records.detail(user, next).getStatus()).isEqualTo("QUEUED");
        assertThat(records.detail(user, id).getShots())
                .allSatisfy(shot -> assertThat(shot.getStatus()).isEqualTo("CANCELLED"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void cancellationDuringPlanningDiscardsImageWorkEvenAfterLeaseRecovery(boolean expired)
            throws Exception {
        String id = runningGroup();
        String next = submitGroup(input("STUDIO"));
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenAnswer(
                        call -> {
                            assertThat(queue.cancel(user, id, "ACTIVE").getStatus())
                                    .isEqualTo("CANCELLING");
                            assertThat(records.detail(user, next).getStatus()).isEqualTo("WAITING");
                            if (expired) expireClaim(id);
                            return validPlan();
                        });
        advanceGroup(id, 1);
        assertThat(records.detail(user, id).getStatus()).isEqualTo("CANCELLED");
        assertThat(records.detail(user, next).getStatus()).isEqualTo("QUEUED");
        verify(gateway, never()).generate(anyMap(), anyString(), anyList());
    }

    private void expireClaim(String group) {
        db.update(
                "UPDATE design_group SET lease_until=UTC_TIMESTAMP(3)-INTERVAL 2 SECOND WHERE id=?",
                group);
        executor.recover();
        assertThat(records.detail(user, group).getStatus()).isEqualTo("UNKNOWN");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void cancellationWaitsForSentImageThenSavesOnlyThatImage(boolean expired) throws Exception {
        String id = runningGroup();
        String next = submitGroup(input("STUDIO"));
        String after = submitGroup(input("STUDIO"));
        advanceGroup(id, 1);
        when(gateway.generate(anyMap(), anyString(), anyList()))
                .thenAnswer(
                        call -> {
                            assertThat(queue.cancel(user, id, "ACTIVE").getStatus())
                                    .isEqualTo("CANCELLING");
                            assertThat(queue.cancel(user, id, "ACTIVE").getStatus())
                                    .isEqualTo("CANCELLING");
                            assertThat(records.detail(user, next).getStatus()).isEqualTo("WAITING");
                            if (expired) expireClaim(id);
                            return ImageProcessorTest.png(15, 20);
                        });
        advanceGroup(id, 1);
        assertThat(records.detail(user, id).getStatus()).isEqualTo("CANCELLING");
        assertThat(records.detail(user, next).getStatus())
                .isEqualTo(expired ? "QUEUED" : "WAITING");
        advanceGroup(id, 1);
        var saved = records.detail(user, id);
        assertThat(saved.getStatus()).isEqualTo("CANCELLED");
        assertThat(saved.getSucceeded()).isOne();
        assertThat(saved.getShots().getFirst().getActions()).contains("CONTINUE");
        assertThat(saved.getShots().getLast().getStatus()).isEqualTo("CANCELLED");
        assertThat(records.detail(user, next).getStatus()).isEqualTo("QUEUED");
        assertThat(records.detail(user, after).getStatus()).isEqualTo("WAITING");
        verify(gateway).generate(anyMap(), anyString(), anyList());
        lifecycle.remove(user, id);
    }

    @Test
    void lastImageSavedDuringCancellationCompletesGroupAndAdvancesQueue() throws Exception {
        String id = runningGroup();
        String next = submitGroup(input("STUDIO"));
        advanceGroup(id, 4);
        assertThat(queue.cancel(user, id, "ACTIVE").getStatus()).isEqualTo("CANCELLING");
        advanceGroup(id, 1);
        assertThat(records.detail(user, id).getStatus()).isEqualTo("SUCCEEDED");
        assertThat(records.detail(user, next).getStatus()).isEqualTo("QUEUED");
        error("ACTION_NOT_ALLOWED", () -> queue.cancel(user, id, "ACTIVE"));
    }

    @Test
    void queueRoutesRequireLoginAndCheckOwnedGroupUnderLock() throws Exception {
        var secured =
                MockMvcBuilders.webAppContextSetup(context)
                        .addFilters(
                                context.getBean(
                                        cc.riskswap.lookmate.common.filter.RequestBoundaryFilter
                                                .class),
                                context.getBean(
                                        "springSecurityFilterChain", jakarta.servlet.Filter.class))
                        .build();
        String rounds = "/api/designs/1/rounds";
        String tasks = "/api/designs/tasks";
        String cancel = "/api/designs/1/cancel";
        for (var call :
                List.of(
                        get(rounds).servletPath(rounds),
                        get(tasks).servletPath(tasks),
                        post(cancel).servletPath(cancel)))
            secured.perform(call).andExpect(status().isUnauthorized());
        photo();
        String id = submitGroup(input("STUDIO"));
        db.update(
                "INSERT INTO user(id,username,created_at,updated_at) VALUES(?, ?, NOW(),NOW())",
                -user,
                "other_" + user);
        try {
            error("DESIGN_NOT_FOUND", () -> queue.cancel(-user, id, "ACTIVE"));
            assertThat(records.tasks(-user, null, null).getTotal()).isZero();
            assertThat(records.detail(user, id).getStatus()).isEqualTo("QUEUED");
        } finally {
            db.update("DELETE FROM user WHERE id=?", -user);
        }
    }

    @Test
    void concurrentCancellationAndSuccessorAdmissionPreserveSingleActiveSlot() throws Exception {
        photo();
        String id = submitGroup(input("STUDIO"));
        String next = submitGroup(input("STUDIO"));
        var request = body(input("STUDIO"));
        try (var pool = Executors.newFixedThreadPool(3)) {
            var barrier = new CyclicBarrier(3);
            Callable<String> cancel =
                    () -> {
                        barrier.await(5, TimeUnit.SECONDS);
                        return queue.cancel(user, id, "ACTIVE").getStatus();
                    };
            var a = pool.submit(cancel);
            var b = pool.submit(cancel);
            var c =
                    pool.submit(
                            () -> {
                                barrier.await(5, TimeUnit.SECONDS);
                                return submissions.submit(user, key, request);
                            });
            assertThat(a.get(10, TimeUnit.SECONDS)).isEqualTo("CANCELLED");
            assertThat(b.get(10, TimeUnit.SECONDS)).isEqualTo("CANCELLED");
            assertThat(c.get(10, TimeUnit.SECONDS)).containsEntry("status", "WAITING");
        }
        var active = records.tasks(user, "1", "1").getItems().getFirst();
        assertThat(active.getGroupId()).isEqualTo(next);
        assertThat(active.getWaitingCount()).isOne();
        assertThat(executor.pending()).filteredOn(row -> row.getUserId().equals(user)).hasSize(1);
        verifyNoInteractions(gateway);
    }

    @Test
    void saveInProgressKeepsClaimAndSuccessfulEarlierShotAfterCancellation() throws Exception {
        String id = runningGroup();
        String next = submitGroup(input("STUDIO"));
        advanceGroup(id, 2);
        doAnswer(
                        call -> {
                            assertThat(queue.cancel(user, id, "ACTIVE").getStatus())
                                    .isEqualTo("CANCELLING");
                            assertThat(records.detail(user, next).getStatus()).isEqualTo("WAITING");
                            return null;
                        })
                .when(storage)
                .put(anyString(), anyString(), any(), anyString());
        advanceGroup(id, 1);
        assertThat(records.detail(user, id).getStatus()).isEqualTo("CANCELLED");
        assertThat(records.detail(user, id).getSucceeded()).isOne();
        assertThat(records.detail(user, next).getStatus()).isEqualTo("QUEUED");
        verify(gateway).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void cancellingAfterFirstShotPreservesItAndAllowsContinuingWhileAnotherTaskRuns()
            throws Exception {
        String id = runningGroup();
        advanceGroup(id, 3);
        var first = records.detail(user, id).getShots().getFirst();
        var edit = input("STUDIO");
        edit.put("origin", "CONTINUE");
        edit.put("source", Map.of("groupId", id, "shotId", first.getShotId()));
        String child = submitGroup(edit);
        assertThat(records.detail(user, child).getStatus()).isEqualTo("WAITING");
        var cancelled = queue.cancel(user, id, "ACTIVE");
        assertThat(cancelled.getStatus()).isEqualTo("CANCELLED");
        assertThat(cancelled.getShots().getFirst().getOutputFileId())
                .isEqualTo(first.getOutputFileId());
        assertThat(cancelled.getShots().getFirst().getActions()).contains("CONTINUE");
        assertThat(records.detail(user, child).getStatus()).isEqualTo("QUEUED");
        String sibling = submitGroup(edit);
        assertThat(records.rounds(user, sibling, null, null).getTotal()).isEqualTo(3);
        verify(gateway).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void failedPlanReleasesExactlyOneWaitingGroup() throws Exception {
        String id = runningGroup();
        String next = submitGroup(input("STUDIO"));
        String third = submitGroup(input("STUDIO"));
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenThrow(
                        new cc.riskswap.lookmate.integration.ai.GenerationFailure(
                                "PLAN_FAILED", false));
        advanceGroup(id, 1);
        assertThat(records.detail(user, id).getStatus()).isEqualTo("FAILED");
        assertThat(records.detail(user, next).getStatus()).isEqualTo("QUEUED");
        assertThat(records.detail(user, third).getStatus()).isEqualTo("WAITING");
        verify(gateway, never()).generate(anyMap(), anyString(), anyList());
    }
}
