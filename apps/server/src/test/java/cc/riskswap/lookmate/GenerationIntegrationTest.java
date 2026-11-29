package cc.riskswap.lookmate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.config.GenerationProperties;
import cc.riskswap.lookmate.dao.mapper.GenerationMapper;
import cc.riskswap.lookmate.integration.ai.*;
import cc.riskswap.lookmate.integration.storage.ObjectStorage;
import cc.riskswap.lookmate.service.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.ObjectMapper;

@EnabledIfEnvironmentVariable(named = "LOOKMATE_INTEGRATION", matches = "true")
@SpringBootTest
@org.springframework.test.context.bean.override.mockito.MockitoBean(
        types = {
            cc.riskswap.lookmate.scheduler.AssetScheduler.class,
            cc.riskswap.lookmate.scheduler.RecognitionScheduler.class,
            cc.riskswap.lookmate.scheduler.GenerationScheduler.class
        })
class GenerationIntegrationTest {
    static final long USER = -2101, OTHER = -2102, FILE = 9007199254790000L;
    @Autowired GenerationService service;
    @Autowired ProfileService profileService;
    @Autowired GenerationExecutor executor;
    @Autowired GenerationMapper mapper;
    @Autowired WorkspaceService workspace;
    @Autowired GenerationProperties p;

    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    HairstyleCatalogService hairstyles;

    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    OutfitInspirationCatalogService inspirations;

    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @MockitoBean GenerationGateway gateway;
    @MockitoBean ObjectStorage storage;

    @BeforeEach
    void setup() throws Exception {
        clean();
        for (long u : new long[] {USER, OTHER})
            jdbc.update(
                    "INSERT INTO `user`(id,username,password_hash,created_at,updated_at) VALUES(?,?,'TEST',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                    u,
                    "generation_test_" + -u);
        for (int n = 0; n < 3; n++)
            jdbc.update(
                    "INSERT INTO file_asset(id,user_id,bucket,storage_key,mime_type,size_bytes,width,height,status,expires_at,created_at,updated_at) VALUES(?,?,'test',?,'image/jpeg',100,NULL,NULL,'TEMP',DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 1 HOUR),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                    FILE + n,
                    n == 2 ? OTHER : USER,
                    "generation/" + n);
        p.setPreviewSecret("test-secret-is-at-least-thirty-two-characters");
        p.setPlanModel("test-plan");
        p.setPlanApiKey("test");
        p.setImageModel("test-image");
        p.setImageApiKey("test");
        p.setImageProtocol("openai-edits");
        p.setImageEndpoint("https://image.invalid/edits");
        p.setPlanningMaxImages(8);
        p.setImageMaxImages(8);
        p.setMaxInputBytes(1000000);
        p.setMaxTextChars(50000);
        p.setStagingDirectory(
                java.nio.file.Files.createTempDirectory("lookmate-generation-test-").toString());
        p.setMinFreeBytes(0);
        p.setMaxResponseBytes(20 * 1024 * 1024);
        when(storage.available()).thenReturn(true);
        when(storage.bucket()).thenReturn("test");
        when(storage.signedUrl(anyString(), anyString(), anyLong()))
                .thenReturn("https://test.invalid/image.jpg");
        when(storage.read(anyString(), anyString(), anyInt()))
                .thenThrow(new java.io.IOException("missing"));
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenAnswer(inv -> json.writeValueAsString(plan()));
        when(gateway.generate(anyMap(), anyString(), anyList())).thenReturn(image());
    }

    @AfterEach
    void clean() {
        for (String t :
                List.of(
                        "design_task_asset",
                        "design_result_hairstyle",
                        "design_result_item",
                        "design_result",
                        "model_call",
                        "design_task",
                        "dress_image",
                        "dress",
                        "file_asset",
                        "user_preference"))
            jdbc.update("DELETE FROM " + t + " WHERE user_id IN (?,?)", USER, OTHER);
        jdbc.update("DELETE FROM `user` WHERE id IN (?,?)", USER, OTHER);
    }

    static byte[] image() throws Exception {
        var out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(
                new java.awt.image.BufferedImage(20, 20, java.awt.image.BufferedImage.TYPE_INT_RGB),
                "png",
                out);
        return out.toByteArray();
    }

    static Map<String, Object> plan() {
        var hair = new LinkedHashMap<String, Object>();
        for (String k :
                List.of(
                        "hairstyleName",
                        "lengthAdvice",
                        "bangsAdvice",
                        "partingAdvice",
                        "textureAdvice",
                        "hairColorAdvice",
                        "careAdvice")) hair.put(k, "自然发型");
        var plan = new LinkedHashMap<String, Object>();
        for (String k :
                List.of(
                        "title",
                        "summary",
                        "style",
                        "occasion",
                        "designReason",
                        "colorAdvice",
                        "wearingAdvice")) plan.put(k, "自然日常");
        plan.put("inspirationAdaptation", null);
        plan.put("matchLevel", "EXACT");
        plan.put("hairstyle", hair);
        plan.put("items", List.of());
        plan.put("limitations", List.of());
        plan.put("interpretations", List.of());
        plan.put("illustrativeShoes", null);
        plan.put("novelty", null);
        plan.put("imageDirection", Map.of("wearingDetails", "保留原服饰", "composition", "保留本人特征"));
        var output = new LinkedHashMap<String, Object>();
        output.put("schemaVersion", 2);
        output.put("kind", "READY");
        output.put("plan", plan);
        output.put("constraintChecks", List.of());
        output.put("requestConstraints", List.of());
        output.put("noMatch", null);
        return output;
    }

    Map<String, Object> input() {
        return new LinkedHashMap<>(
                Map.of(
                        "designType",
                        "HAIRSTYLE",
                        "personFileId",
                        Long.toString(FILE),
                        "profileVersion",
                        "0"));
    }

    Map<String, Object> submit(String key) {
        var input = input();
        var preview = service.preview(USER, input);
        return service.submit(
                USER, key, Map.of("input", input, "previewToken", preview.get("previewToken")));
    }

    long task(Map<String, Object> result) {
        return Long.parseLong((String) result.get("taskId"));
    }

    void run(long id) {
        var candidate = mapper.get(USER, id);
        boolean startingModelWork = "QUEUED".equals(candidate.getStatus());
        executor.execute(candidate);
        var next = mapper.get(USER, id);
        if (startingModelWork && "SAVING".equals(next.getStatus())) executor.execute(next);
    }

    void error(Runnable call, String code) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(
                        ApiException.class, e -> assertThat(e.getCode()).isEqualTo(code));
    }

    @Test
    void requiredWardrobeImagesStayOrderedAndAccountScopedWhenLoadedTogether() {
        jdbc.update(
                "INSERT INTO dress (id,user_id,name,category_id,image_revision,created_at,updated_at) SELECT 920001,?,'穿搭',id,1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3) FROM dress_category WHERE code='TOP'",
                USER);
        for (int n = 0; n < 3; n++)
            jdbc.update(
                    "INSERT INTO dress_image(id,user_id,dress_id,asset_id,sort_order,created_at,updated_at) VALUES(?,?,920001,?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                    920011 + n,
                    USER,
                    FILE + n,
                    2 - n);
        var input = input();
        input.put("designType", "OUTFIT");
        input.put("requiredDressIds", List.of("920001"));
        var preview = service.preview(USER, input);
        assertThat(GenerationService.list(preview.get("requiredDresses")))
                .singleElement()
                .satisfies(
                        item ->
                                assertThat(item)
                                        .containsEntry(
                                                "imageFileIds",
                                                List.of(
                                                        Long.toString(FILE + 1),
                                                        Long.toString(FILE))));
        jdbc.update(
                "UPDATE file_asset SET expires_at=DATE_SUB(UTC_TIMESTAMP(3),INTERVAL 1 HOUR) WHERE id=?",
                FILE + 1);
        assertThat(GenerationService.list(service.preview(USER, input).get("requiredDresses")))
                .singleElement()
                .satisfies(
                        item ->
                                assertThat(item)
                                        .containsEntry(
                                                "imageFileIds", List.of(Long.toString(FILE))));
        input.put("requiredDressIds", List.of("920001", "920002"));
        error(() -> service.preview(USER, input), "RESOURCE_NOT_FOUND");
    }

    @Test
    void inspirationIsPlanningOnlyAndAcceptedTaskSurvivesDelisting() throws Exception {
        p.setMaxInputBytes(10_000_000);
        jdbc.update(
                "INSERT INTO dress(id,user_id,name,category_id,image_revision,created_at,updated_at) SELECT 920001,?,'上衣',id,1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3) FROM dress_category WHERE code='TOP'",
                USER);
        jdbc.update(
                "INSERT INTO dress(id,user_id,name,category_id,image_revision,created_at,updated_at) SELECT 920002,?,'下装',id,1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3) FROM dress_category WHERE code='BOTTOM'",
                USER);
        for (int n = 0; n < 2; n++)
            jdbc.update(
                    "INSERT INTO dress_image(id,user_id,dress_id,asset_id,sort_order,created_at,updated_at) VALUES(?,?,?,?,0,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                    920011 + n,
                    USER,
                    920001 + n,
                    FILE + n);
        var in = input();
        in.put("designType", "OUTFIT");
        in.put("outfitInspirationId", "minimal-gray-layers");
        in.put("outfitInspirationVersion", "v1");
        var preview = service.preview(USER, in);
        String key = UUID.randomUUID().toString();
        var accepted =
                service.submit(
                        USER,
                        key,
                        Map.of("input", in, "previewToken", preview.get("previewToken")));
        long taskId = task(accepted);
        doThrow(new ApiException(409, "OUTFIT_INSPIRATION_UNAVAILABLE", "下架"))
                .when(inspirations)
                .requireAvailable("minimal-gray-layers");
        assertThat(
                        service.submit(
                                USER,
                                key,
                                Map.of("input", in, "previewToken", preview.get("previewToken"))))
                .isEqualTo(accepted);
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenAnswer(
                        inv -> {
                            List<GenerationGateway.Image> images = inv.getArgument(3);
                            assertThat(
                                            images.stream()
                                                    .filter(
                                                            image ->
                                                                    image.getImageId()
                                                                            .startsWith(
                                                                                    "inspiration:"))
                                                    .count())
                                    .isEqualTo(1);
                            var output = plan();
                            var text = GenerationService.map(output.get("plan"));
                            text.put("hairstyle", null);
                            text.put(
                                    "items",
                                    List.of(
                                            Map.of(
                                                    "dressId",
                                                    "920001",
                                                    "referenceImageIds",
                                                    List.of("920011"),
                                                    "role",
                                                    "TOP",
                                                    "matchReason",
                                                    "参考比较语句",
                                                    "wearingMethod",
                                                    "自然穿着"),
                                            Map.of(
                                                    "dressId",
                                                    "920002",
                                                    "referenceImageIds",
                                                    List.of("920012"),
                                                    "role",
                                                    "BOTTOM",
                                                    "matchReason",
                                                    "协调",
                                                    "wearingMethod",
                                                    "自然穿着")));
                            text.put(
                                    "inspirationAdaptation",
                                    Map.of(
                                            "borrowedElements",
                                            List.of("参考配色"),
                                            "differences",
                                            List.of()));
                            return json.writeValueAsString(output);
                        });
        when(gateway.generate(anyMap(), anyString(), anyList()))
                .thenAnswer(
                        inv -> {
                            List<GenerationGateway.Image> images = inv.getArgument(2);
                            assertThat(images)
                                    .noneMatch(
                                            image -> image.getImageId().startsWith("inspiration:"));
                            assertThat((String) inv.getArgument(1))
                                    .doesNotContain("参考比较语句", "参考配色", "minimal-gray-layers");
                            return image();
                        });
        run(taskId);
        assertThat(mapper.get(USER, taskId).getStatus()).isEqualTo("SUCCEEDED");
        var detail = workspace.detail(USER, Long.toString(taskId));
        assertThat(detail.getResult().getInspirationAdaptation()).containsKey("borrowedElements");
        assertThat(detail.getActions()).doesNotContain("RETRY_FULL", "RETRY_IMAGE");
        jdbc.update(
                "UPDATE design_task SET status='FAILED',error_code='IMAGE_PROVIDER_FAILED' WHERE id=?",
                taskId);
        error(
                () ->
                        service.retry(
                                USER,
                                Long.toString(taskId),
                                UUID.randomUUID().toString(),
                                Map.of("mode", "FULL")),
                "OUTFIT_INSPIRATION_UNAVAILABLE");
    }

    @Test
    void inspirationPreviewValidatesPairModeVersionAndPlanningBudget() {
        var in = input();
        in.put("outfitInspirationId", "minimal-gray-layers");
        error(() -> service.preview(USER, in), "VALIDATION_ERROR");
        in.put("outfitInspirationVersion", "v1");
        error(() -> service.preview(USER, in), "VALIDATION_ERROR");
        in.put("designType", "OUTFIT");
        in.put("outfitInspirationVersion", "v2");
        error(() -> service.preview(USER, in), "OUTFIT_INSPIRATION_CHANGED");
        in.put("outfitInspirationVersion", "v1");
        p.setMaxInputBytes(10_000_000);
        var preview = service.preview(USER, in);
        assertThat(
                        GenerationService.map(
                                GenerationService.map(preview.get("outfitInspirationReference"))
                                        .get("image")))
                .containsOnlyKeys("id", "url", "width", "height");
        assertThat(GenerationService.map(preview.get("request"))).doesNotContainKey("occasion");
        p.setPlanningMaxImages(1);
        error(() -> service.preview(USER, in), "INPUT_BUDGET_EXCEEDED");
    }

    private Map<String, Object> catalogInput() {
        p.setMaxInputBytes(20 * 1024 * 1024);
        var in = input();
        in.put("hairstyleId", "classic-bob");
        in.put("hairstyleVersion", "v2");
        return in;
    }

    @Test
    void catalogReferencesTravelThroughBothStagesAndRemainInHistory() throws Exception {
        var in = catalogInput();
        var preview = service.preview(USER, in);
        assertThat(GenerationService.map(preview.get("hairstyleReference")))
                .containsEntry("id", "classic-bob");
        long id =
                task(
                        service.submit(
                                USER,
                                UUID.randomUUID().toString(),
                                Map.of("input", in, "previewToken", preview.get("previewToken"))));
        run(id);
        assertThat(mapper.get(USER, id).getStatus()).isEqualTo("SUCCEEDED");
        var planImages = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(gateway)
                .plan(anyMap(), anyString(), contains("hairstyleReference"), planImages.capture());
        var images = (List<GenerationGateway.Image>) planImages.getValue();
        assertThat(images).hasSize(4);
        assertThat(images.getFirst().getImageId()).startsWith("person:");
        assertThat(images.subList(1, 4))
                .allSatisfy(
                        image -> {
                            assertThat(image.getImageId()).startsWith("hairstyle:classic-bob:v2:");
                            assertThat(image.getBytes()).isNotEmpty();
                        });
        var generated = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(gateway)
                .generate(
                        anyMap(),
                        contains("Preserve the person's original hair color"),
                        generated.capture());
        assertThat(((List<GenerationGateway.Image>) generated.getValue()))
                .extracting(GenerationGateway.Image::getImageId)
                .containsExactlyElementsOf(
                        images.stream().map(GenerationGateway.Image::getImageId).toList());
        var saved = workspace.detail(USER, Long.toString(id)).getInputSummary();
        assertThat(GenerationService.map(saved.get("hairstyleReference")))
                .containsEntry("id", "classic-bob");
        assertThat(
                        GenerationService.list(
                                GenerationService.map(saved.get("hairstyleReference"))
                                        .get("images")))
                .hasSize(3);
    }

    @Test
    void referenceColorNeedsExplicitExceptionWithoutChangingPreferences() {
        jdbc.update(
                "INSERT INTO user_preference(user_id,dye_acceptance,created_at,updated_at) VALUES(?, 'REJECT', UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                USER);
        var in = catalogInput();
        in.put("useReferenceHairColor", true);
        var blocked = service.preview(USER, in);
        assertThat(blocked).containsEntry("canSubmit", false).containsEntry("previewToken", null);
        assertThat(GenerationService.list(blocked.get("conflicts")))
                .extracting(row -> row.get("restrictionId"))
                .containsExactly("DYE_REJECT");
        error(
                () ->
                        service.submit(
                                USER,
                                UUID.randomUUID().toString(),
                                Map.of("input", in, "previewToken", "invalid")),
                "REQUIREMENT_CONFLICT");
        in.put("constraintOverrides", List.of("DYE_REJECT"));
        assertThat(service.preview(USER, in)).containsEntry("canSubmit", true);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT dye_acceptance FROM user_preference WHERE user_id=?",
                                String.class,
                                USER))
                .isEqualTo("REJECT");
    }

    @Test
    void newHairstyleRestrictionsReachTheTaskSnapshotAndKeepOneTimeExceptions() {
        var codes = List.of("NO_SHORTS", "NO_BANGS", "NO_SHAVED_SIDES");
        var profile =
                profileService.preferences(USER, Map.of("version", "0", "restrictions", codes));
        var in = input();
        in.put("profileVersion", profile.getVersion());
        in.put("constraintOverrides", List.of("NO_BANGS"));
        var preview = service.preview(USER, in);
        assertThat(GenerationService.list(preview.get("restrictions")))
                .extracting(row -> row.get("id"))
                .containsExactly("NO_BANGS", "NO_SHAVED_SIDES");
        long id =
                task(
                        service.submit(
                                USER,
                                UUID.randomUUID().toString(),
                                Map.of("input", in, "previewToken", preview.get("previewToken"))));
        var snapshot = service.read(mapper.get(USER, id).getInputSnapshot());
        assertThat(GenerationService.list(snapshot.get("effectiveConstraints")))
                .containsExactly(Map.of("id", "NO_SHAVED_SIDES", "text", "两侧不剃光"));
        assertThat(
                        GenerationService.list(
                                GenerationService.map(snapshot.get("inputSummary"))
                                        .get("constraintOverrides")))
                .containsExactly(Map.of("id", "NO_BANGS", "originalText", "不剪刘海"));
        assertThat(profileService.get(USER).getPreferences()).containsEntry("restrictions", codes);
    }

    @Test
    void catalogVersionAndBudgetsRejectBeforeProviderCalls() {
        var in = catalogInput();
        in.put("hairstyleVersion", "v1");
        error(() -> service.preview(USER, in), "HAIRSTYLE_CHANGED");
        in.put("hairstyleVersion", "v2");
        p.setImageMaxImages(3);
        error(() -> service.preview(USER, in), "INPUT_BUDGET_EXCEEDED");
        p.setImageMaxImages(4);
        p.setPlanningMaxImages(3);
        error(() -> service.preview(USER, in), "INPUT_BUDGET_EXCEEDED");
        p.setPlanningMaxImages(4);
        assertThat(service.preview(USER, in)).containsEntry("canSubmit", true);
        p.setImageMaxImages(8);
        p.setMaxInputBytes(1000);
        error(() -> service.preview(USER, in), "INPUT_BUDGET_EXCEEDED");
        p.setMaxInputBytes(20 * 1024 * 1024);
        p.setImageProtocol("siliconflow-images");
        error(() -> service.preview(USER, in), "GENERATION_UNAVAILABLE");
        verifyNoInteractions(gateway);
    }

    @Test
    void optionalFieldsRejectInvalidCombinationsAndKeepOldIdempotency() {
        var in = input();
        var preview = service.preview(USER, in);
        String key = UUID.randomUUID().toString();
        var original =
                service.submit(
                        USER,
                        key,
                        Map.of("input", in, "previewToken", preview.get("previewToken")));
        in.put("hairstyleId", null);
        in.put("hairstyleVersion", null);
        in.put("useReferenceHairColor", false);
        assertThat(
                        service.submit(
                                USER,
                                key,
                                Map.of("input", in, "previewToken", preview.get("previewToken"))))
                .isEqualTo(original);
        in.put("useReferenceHairColor", true);
        error(() -> service.preview(USER, in), "VALIDATION_ERROR");
        in.put("hairstyleId", "classic-bob");
        in.put("hairstyleVersion", "v2");
        in.put("designType", "OUTFIT");
        error(() -> service.preview(USER, in), "VALIDATION_ERROR");
    }

    @Test
    void imageRetryKeepsCatalogSnapshotAndRechecksReferenceBudget() {
        var in = catalogInput();
        var preview = service.preview(USER, in);
        long id =
                task(
                        service.submit(
                                USER,
                                UUID.randomUUID().toString(),
                                Map.of("input", in, "previewToken", preview.get("previewToken"))));
        when(gateway.generate(anyMap(), anyString(), anyList()))
                .thenThrow(new GenerationFailure("IMAGE_PROVIDER_FAILED", false));
        run(id);
        assertThat(mapper.get(USER, id).getStatus()).isEqualTo("FAILED");
        p.setImageMaxImages(2);
        error(
                () ->
                        service.retry(
                                USER,
                                Long.toString(id),
                                UUID.randomUUID().toString(),
                                Map.of("mode", "IMAGE_ONLY")),
                "RETRY_INPUT_INCOMPATIBLE");
        p.setImageMaxImages(8);
        long retry =
                task(
                        service.retry(
                                USER,
                                Long.toString(id),
                                UUID.randomUUID().toString(),
                                Map.of("mode", "IMAGE_ONLY")));
        assertThat(mapper.get(USER, retry).getInputSnapshot())
                .isEqualTo(mapper.get(USER, id).getInputSnapshot());
        assertThat(mapper.get(USER, retry).getResumeStage()).isEqualTo("IMAGE");
    }

    @Test
    void unavailableStyleBlocksNewRetriesButAcceptedRequestsKeepTheirSnapshots() throws Exception {
        var input = catalogInput();
        String key = UUID.randomUUID().toString();
        var preview = service.preview(USER, input);
        var body =
                Map.<String, Object>of("input", input, "previewToken", preview.get("previewToken"));
        long id = task(service.submit(USER, key, body));
        when(gateway.generate(anyMap(), anyString(), anyList()))
                .thenThrow(new GenerationFailure("IMAGE_PROVIDER_FAILED", false));
        run(id);
        String retryKey = UUID.randomUUID().toString();
        long retry =
                task(
                        service.retry(
                                USER, Long.toString(id), retryKey, Map.of("mode", "IMAGE_ONLY")));
        doThrow(new ApiException(409, "HAIRSTYLE_UNAVAILABLE", "下架"))
                .when(hairstyles)
                .requireAvailable("classic-bob");
        assertThat(task(service.submit(USER, key, body))).isEqualTo(id);
        assertThat(
                        task(
                                service.retry(
                                        USER,
                                        Long.toString(id),
                                        retryKey,
                                        Map.of("mode", "IMAGE_ONLY"))))
                .isEqualTo(retry);
        for (String mode : List.of("FULL", "IMAGE_ONLY"))
            error(
                    () ->
                            service.retry(
                                    USER,
                                    Long.toString(id),
                                    UUID.randomUUID().toString(),
                                    Map.of("mode", mode)),
                    "HAIRSTYLE_UNAVAILABLE");
        assertThat(workspace.detail(USER, Long.toString(id)).getActions())
                .doesNotContain("RETRY_FULL", "RETRY_IMAGE");
        error(() -> service.preview(USER, input), "HAIRSTYLE_UNAVAILABLE");
        doReturn(image()).when(gateway).generate(anyMap(), anyString(), anyList());
        run(retry);
        assertThat(mapper.get(USER, retry).getStatus()).isEqualTo("SUCCEEDED");
        assertThat(mapper.get(USER, retry).getInputSnapshot())
                .isEqualTo(mapper.get(USER, id).getInputSnapshot());
        assertThat(workspace.detail(USER, Long.toString(retry)).getOutputFileId()).isNotBlank();
    }

    @Test
    void catalogFailureDoesNotHideHistoricalDetailOrPretendStyleWasRemoved() throws Exception {
        var input = catalogInput();
        var preview = service.preview(USER, input);
        long id =
                task(
                        service.submit(
                                USER,
                                UUID.randomUUID().toString(),
                                Map.of(
                                        "input",
                                        input,
                                        "previewToken",
                                        preview.get("previewToken"))));
        when(gateway.generate(anyMap(), anyString(), anyList()))
                .thenThrow(new GenerationFailure("IMAGE_PROVIDER_FAILED", false));
        run(id);
        doThrow(new ApiException(503, "HAIRSTYLE_CATALOG_UNAVAILABLE", "目录不可用"))
                .when(hairstyles)
                .requireAvailable("classic-bob");
        assertThat(workspace.detail(USER, Long.toString(id)).getInputSummary())
                .containsKey("hairstyleReference");
        assertThat(workspace.detail(USER, Long.toString(id)).getActions())
                .doesNotContain("RETRY_FULL", "RETRY_IMAGE");
        error(
                () ->
                        service.retry(
                                USER,
                                Long.toString(id),
                                UUID.randomUUID().toString(),
                                Map.of("mode", "FULL")),
                "HAIRSTYLE_CATALOG_UNAVAILABLE");
    }

    @Test
    void legacyV1TaskCanExecuteAndRetryAfterCatalogUpgrade() throws Exception {
        var in = catalogInput();
        var preview = service.preview(USER, in);
        long id =
                task(
                        service.submit(
                                USER,
                                UUID.randomUUID().toString(),
                                Map.of("input", in, "previewToken", preview.get("previewToken"))));
        // Reconstruct a stored pre-upgrade task. New submissions must still select v2.
        var snapshot = service.read(mapper.get(USER, id).getInputSnapshot());
        var legacy = new HairstyleCatalogService("v1").detail("classic-bob");
        snapshot.put("hairstyleReference", legacy);
        GenerationService.map(snapshot.get("normalizedRequest")).put("hairstyleVersion", "v1");
        var summary = GenerationService.map(snapshot.get("inputSummary"));
        summary.put("hairstyleReference", legacy);
        GenerationService.map(summary.get("request")).put("hairstyleVersion", "v1");
        jdbc.update(
                "UPDATE design_task SET input_snapshot=? WHERE id=?",
                json.writeValueAsString(snapshot),
                id);
        when(gateway.generate(anyMap(), anyString(), anyList()))
                .thenThrow(new GenerationFailure("IMAGE_PROVIDER_FAILED", false));
        run(id);
        assertThat(mapper.get(USER, id).getStatus()).isEqualTo("FAILED");
        long retry =
                task(
                        service.retry(
                                USER,
                                Long.toString(id),
                                UUID.randomUUID().toString(),
                                Map.of("mode", "IMAGE_ONLY")));
        assertThat(mapper.get(USER, retry).getInputSnapshot())
                .isEqualTo(mapper.get(USER, id).getInputSnapshot());
        doReturn(image()).when(gateway).generate(anyMap(), anyString(), anyList());
        run(retry);
        assertThat(mapper.get(USER, retry).getStatus()).isEqualTo("SUCCEEDED");
        var saved =
                GenerationService.map(
                        workspace
                                .detail(USER, Long.toString(retry))
                                .getInputSummary()
                                .get("hairstyleReference"));
        assertThat(saved).containsEntry("version", "v1");
        assertThat(GenerationService.list(saved.get("images"))).hasSize(2);
        var calls = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(gateway, times(2)).generate(anyMap(), anyString(), calls.capture());
        for (var call : calls.getAllValues()) {
            var images = (List<GenerationGateway.Image>) call;
            assertThat(images).hasSize(3);
            assertThat(images.subList(1, 3))
                    .allSatisfy(
                            ref ->
                                    assertThat(ref.getImageId())
                                            .startsWith("hairstyle:classic-bob:v1:"));
        }
    }

    @Test
    void completeAndReplayAndPrivateProjection() throws Exception {
        String key = UUID.randomUUID().toString();
        long id = task(submit(key));
        run(id);
        assertThat(mapper.get(USER, id).getStatus()).isEqualTo("SUCCEEDED");
        var output =
                jdbc.queryForMap(
                        "SELECT mime_type,thumbnail_key,storage_key FROM file_asset WHERE id=?",
                        workspace.detail(USER, Long.toString(id)).getOutputFileId());
        assertThat(output.get("mime_type")).isEqualTo("image/png");
        assertThat(output.get("thumbnail_key")).isNull();
        verify(storage, times(1))
                .put(
                        eq("test"),
                        eq((String) output.get("storage_key")),
                        eq(image()),
                        eq("image/png"));

        assertThat(workspace.detail(USER, Long.toString(id)).getOutputFileId()).isNotBlank();
        assertThat(workspace.detail(USER, Long.toString(id)).getInputSummary().toString())
                .doesNotContain("test-secret", "planApiKey", "birthDate");
        p.setPlanApiKey("");
        assertThat(
                        service.submit(
                                        USER,
                                        key,
                                        Map.of("input", input(), "previewToken", "expired"))
                                .get("taskId"))
                .isEqualTo(Long.toString(id));
        error(() -> service.byKey(OTHER, key), "DESIGN_REQUEST_NOT_FOUND");
        verify(gateway, times(1)).plan(anyMap(), anyString(), anyString(), anyList());
        verify(gateway, times(1)).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void concurrentSameKeyCreatesOnlyOne() throws Exception {
        String key = UUID.randomUUID().toString();
        var in = input();
        String token = (String) service.preview(USER, in).get("previewToken");
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a =
                    pool.submit(
                            () ->
                                    service.submit(
                                            USER, key, Map.of("input", in, "previewToken", token)));
            var b =
                    pool.submit(
                            () ->
                                    service.submit(
                                            USER, key, Map.of("input", in, "previewToken", token)));
            assertThat(a.get()).isEqualTo(b.get());
        }
        assertThat(mapper.userPending(USER)).isEqualTo(1);
    }

    @Test
    void previewChangesOwnership() {
        var in = input();
        String token = (String) service.preview(USER, in).get("previewToken");
        jdbc.update("UPDATE `user` SET version=1 WHERE id=?", USER);
        error(
                () ->
                        service.submit(
                                USER,
                                UUID.randomUUID().toString(),
                                Map.of("input", in, "previewToken", token)),
                "PROFILE_CHANGED");
        in.put("profileVersion", "1");
        in.put("personFileId", Long.toString(FILE + 2));
        error(() -> service.preview(USER, in), "RESOURCE_NOT_FOUND");
    }

    @Test
    void unknownDoesNotRetryAndReleasesSlot() throws Exception {
        when(gateway.generate(anyMap(), anyString(), anyList()))
                .thenThrow(new GenerationFailure("EXTERNAL_RESULT_UNKNOWN", true));
        long id = task(submit(UUID.randomUUID().toString()));
        run(id);
        assertThat(mapper.get(USER, id).getStatus()).isEqualTo("UNKNOWN");
        error(
                () ->
                        service.retry(
                                USER,
                                Long.toString(id),
                                UUID.randomUUID().toString(),
                                Map.of("mode", "FULL")),
                "ACTION_NOT_ALLOWED");
        assertThat(mapper.userPending(USER)).isZero();
        executor.recover();
        verify(gateway, times(1)).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void imageRetryPreservesPlan() throws Exception {
        when(gateway.generate(anyMap(), anyString(), anyList()))
                .thenThrow(new GenerationFailure("IMAGE_PROVIDER_FAILED", false))
                .thenReturn(image());
        long first = task(submit(UUID.randomUUID().toString()));
        run(first);
        p.setImageMaxImages(4);
        p.setPlanningMaxImages(4);
        long second =
                task(
                        service.retry(
                                USER,
                                Long.toString(first),
                                UUID.randomUUID().toString(),
                                Map.of("mode", "IMAGE_ONLY")));
        run(second);
        assertThat(mapper.get(USER, second).getStatus()).isEqualTo("SUCCEEDED");
        verify(gateway, times(1)).plan(anyMap(), anyString(), anyString(), anyList());
        verify(gateway, times(2)).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void stagedResultIsClaimedSeparatelyAndUsesTheAcceptedLimit() throws Exception {
        long id = task(submit(UUID.randomUUID().toString()));
        executor.execute(mapper.get(USER, id));
        var staged = mapper.get(USER, id);
        assertThat(staged.getStatus()).isEqualTo("SAVING");
        assertThat(staged.getAttemptToken()).isNull();
        assertThat(mapper.stagingTasks(Set.of(id, 0L)))
                .singleElement()
                .satisfies(
                        owner -> {
                            assertThat(owner.getId()).isEqualTo(id);
                            assertThat(owner.getUserId()).isEqualTo(USER);
                            assertThat(owner.getStatus()).isEqualTo("SAVING");
                        });
        assertThat(mapper.activeCount()).isPositive();
        verify(storage, never()).put(anyString(), anyString(), any(), anyString());
        error(() -> submit(UUID.randomUUID().toString()), "ACTIVE_TASK_EXISTS");

        p.setMaxResponseBytes(1);
        executor.execute(staged);
        assertThat(mapper.get(USER, id).getStatus()).isEqualTo("SUCCEEDED");
        assertThat(mapper.userPending(USER)).isZero();
        verify(gateway).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void diskWatermarkRejectsOnlyNewImageWork() {
        String key = UUID.randomUUID().toString();
        p.setMinFreeBytes(Long.MAX_VALUE);
        error(() -> submit(key), "TASK_CAPACITY_EXCEEDED");
        assertThat(mapper.userPending(USER)).isZero();
        p.setMinFreeBytes(0);
        long accepted = task(submit(key));
        p.setMinFreeBytes(Long.MAX_VALUE);
        assertThat(task(submit(key))).isEqualTo(accepted);
        verifyNoInteractions(gateway);
    }

    @Test
    void restartAfterImageWasStagedCompletesTheOriginalCallAndSavesOnce() throws Exception {
        long id = task(submit(UUID.randomUUID().toString()));
        var call =
                new HashMap<String, Object>(
                        Map.of(
                                "user",
                                USER,
                                "task",
                                id,
                                "stage",
                                "IMAGE",
                                "provider",
                                "test",
                                "model",
                                "test"));
        mapper.call(call);
        jdbc.update(
                "UPDATE design_task SET status='GENERATING',attempt_token='expired',current_call_id=?,lease_until=DATE_SUB(UTC_TIMESTAMP(3),INTERVAL 1 MINUTE) WHERE id=?",
                call.get("id"),
                id);
        java.nio.file.Files.write(
                java.nio.file.Path.of(p.getStagingDirectory(), USER + "-" + id + ".image"),
                image());
        executor.recover();
        var staged = mapper.get(USER, id);
        assertThat(staged.getStatus()).isEqualTo("SAVING");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT status FROM model_call WHERE id=?",
                                String.class,
                                call.get("id")))
                .isEqualTo("SUCCEEDED");
        executor.execute(staged);
        assertThat(mapper.get(USER, id).getStatus()).isEqualTo("SUCCEEDED");
        verify(storage).put(anyString(), anyString(), any(), anyString());
        verifyNoInteractions(gateway);
    }

    @Test
    void saveFailureRecoversWithoutCredentials() throws Exception {
        doThrow(new java.io.IOException("temporary outage"))
                .doNothing()
                .when(storage)
                .put(anyString(), anyString(), any(), anyString());
        long id = task(submit(UUID.randomUUID().toString()));
        run(id);
        assertThat(mapper.get(USER, id).getStatus()).isEqualTo("SAVING");
        p.setPlanApiKey("");
        p.setImageApiKey("");
        run(id);
        assertThat(mapper.get(USER, id).getStatus()).isEqualTo("SUCCEEDED");
        verify(gateway, times(1)).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void noMatchStopsImage() throws Exception {
        var no = new LinkedHashMap<String, Object>();
        no.put("schemaVersion", 2);
        no.put("kind", "NO_MATCH");
        no.put("plan", null);
        no.put("constraintChecks", List.of());
        no.put("requestConstraints", List.of());
        no.put(
                "noMatch",
                Map.of(
                        "reasonCode",
                        "PHOTO_INSUFFICIENT",
                        "message",
                        "请提供清晰照片",
                        "relatedConstraintIds",
                        List.of()));
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenReturn(json.writeValueAsString(no));
        long id = task(submit(UUID.randomUUID().toString()));
        run(id);
        assertThat(mapper.get(USER, id).getErrorCode()).isEqualTo("PERSON_PHOTO_INSUFFICIENT");
        verify(gateway, never()).generate(anyMap(), anyString(), anyList());
    }

    @Test
    void previewBlocksOnlyConfirmedManualConflictAndChecksBudget() {
        jdbc.update(
                "INSERT INTO dress(id,user_id,name,category_id,image_revision,created_at,updated_at) SELECT 920001,?,'上衣',id,1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3) FROM dress_category WHERE code='TOP'",
                USER);
        jdbc.update(
                "INSERT INTO dress(id,user_id,name,category_id,image_revision,created_at,updated_at) SELECT 920002,?,'下装',id,1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3) FROM dress_category WHERE code='BOTTOM'",
                USER);
        for (int n = 0; n < 2; n++)
            jdbc.update(
                    "INSERT INTO dress_image(id,user_id,dress_id,asset_id,sort_order,created_at,updated_at) VALUES(?,?,?,?,0,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                    920011 + n,
                    USER,
                    920001 + n,
                    FILE + n);
        var in = input();
        in.put("designType", "OUTFIT");
        in.put("requiredDressIds", List.of("920001"));
        jdbc.update(
                "INSERT INTO user_preference(user_id,restrictions,created_at,updated_at) VALUES(?, '[\"NO_TIGHT\"]',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                USER);
        jdbc.update("UPDATE dress_image SET fit='SLIM' WHERE id=920011");
        assertThat(service.preview(USER, in).get("canSubmit")).isEqualTo(true);
        jdbc.update("UPDATE dress_image SET manual_features='{\"fit\":\"SLIM\"}' WHERE id=920011");
        var blocked = service.preview(USER, in);
        assertThat(blocked.get("canSubmit")).isEqualTo(false);
        assertThat(blocked.get("previewToken")).isNull();
        assertThat(GenerationService.list(blocked.get("conflicts"))).hasSize(1);
        in.put("constraintOverrides", List.of("NO_TIGHT"));
        assertThat(service.preview(USER, in).get("canSubmit")).isEqualTo(true);
        p.setImageMaxImages(1);
        assertThatThrownBy(() -> service.preview(USER, in)).isInstanceOf(ApiException.class);
    }

    @Test
    void outfitSnapshotsSurviveSourceDeletionAndShowShoeNotice() throws Exception {
        jdbc.update(
                "INSERT INTO dress(id,user_id,name,category_id,image_revision,created_at,updated_at) SELECT 920001,?,'上衣',id,1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3) FROM dress_category WHERE code='TOP'",
                USER);
        jdbc.update(
                "INSERT INTO dress(id,user_id,name,category_id,image_revision,created_at,updated_at) SELECT 920002,?,'下装',id,1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3) FROM dress_category WHERE code='BOTTOM'",
                USER);
        for (int n = 0; n < 2; n++)
            jdbc.update(
                    "INSERT INTO dress_image(id,user_id,dress_id,asset_id,sort_order,created_at,updated_at) VALUES(?,?,?,?,0,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                    920011 + n,
                    USER,
                    920001 + n,
                    FILE + n);
        var in = input();
        in.put("designType", "OUTFIT");
        in.put("requiredDressIds", List.of("920001"));
        var ready = plan();
        var plan = GenerationService.map(ready.get("plan"));
        plan.put("hairstyle", null);
        plan.put(
                "items",
                List.of(
                        Map.of(
                                "dressId",
                                "920001",
                                "referenceImageIds",
                                List.of("920011"),
                                "role",
                                "TOP",
                                "matchReason",
                                "上衣",
                                "wearingMethod",
                                "自然穿着"),
                        Map.of(
                                "dressId",
                                "920002",
                                "referenceImageIds",
                                List.of("920012"),
                                "role",
                                "BOTTOM",
                                "matchReason",
                                "下装",
                                "wearingMethod",
                                "自然穿着")));
        plan.put("illustrativeShoes", Map.of("description", "浅色平底鞋"));
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenReturn(json.writeValueAsString(ready));
        var preview = service.preview(USER, in);
        long id =
                task(
                        service.submit(
                                USER,
                                UUID.randomUUID().toString(),
                                Map.of("input", in, "previewToken", preview.get("previewToken"))));
        jdbc.update(
                "UPDATE file_asset SET cleanup_after=UTC_TIMESTAMP(3) WHERE user_id=? AND id<>?",
                USER,
                FILE);
        jdbc.update("DELETE FROM dress_image WHERE user_id=?", USER);
        jdbc.update("DELETE FROM dress WHERE user_id=?", USER);
        run(id);
        assertThat(mapper.get(USER, id).getStatus()).isEqualTo("SUCCEEDED");
        var detail = workspace.detail(USER, Long.toString(id));
        assertThat(detail.getResult().getItems()).hasSize(2);
        assertThat(detail.getResult().getItems().getFirst().getDressName()).isEqualTo("上衣");
        assertThat(detail.getResult().getNotices())
                .anySatisfy(n -> assertThat(n.get("code")).isEqualTo("ILLUSTRATIVE_SHOES"));
    }

    @Test
    void lostStagingIsTerminalAndExpiredSentIsUnknown() {
        long id = task(submit(UUID.randomUUID().toString()));
        jdbc.update("UPDATE design_task SET status='SAVING',attempt_token=NULL WHERE id=?", id);
        run(id);
        assertThat(mapper.get(USER, id).getErrorCode()).isEqualTo("RESULT_SAVE_FAILED");
        long second = task(submit(UUID.randomUUID().toString()));
        jdbc.update(
                "UPDATE design_task SET status='GENERATING',attempt_token='old',current_call_id=9999999,lease_until=DATE_SUB(UTC_TIMESTAMP(3),INTERVAL 1 SECOND) WHERE id=?",
                second);
        executor.recover();
        assertThat(mapper.get(USER, second).getStatus()).isEqualTo("UNKNOWN");
    }
}
