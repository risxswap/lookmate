package cc.riskswap.lookmate;

import static cc.riskswap.lookmate.service.GenerationService.list;
import static cc.riskswap.lookmate.service.GenerationService.map;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.config.GenerationProperties;
import cc.riskswap.lookmate.integration.ai.GenerationGateway;
import cc.riskswap.lookmate.integration.storage.ObjectStorage;
import cc.riskswap.lookmate.scheduler.*;
import cc.riskswap.lookmate.service.StudioCatalogService;
import cc.riskswap.lookmate.service.StudioPreviewService;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@EnabledIfEnvironmentVariable(named = "LOOKMATE_INTEGRATION", matches = "true")
@MockitoBean(types = {AssetScheduler.class, RecognitionScheduler.class, GenerationScheduler.class})
@Transactional
class StudioPreviewIntegrationTest {
    private static final long USER = -7440L;
    private static final long PERSON = 9007199254799051L;
    private static final long OTHER = PERSON + 1;
    @Autowired StudioPreviewService preview;
    @Autowired StudioCatalogService catalog;
    @Autowired GenerationProperties config;
    @Autowired JdbcTemplate db;
    @Autowired org.apache.ibatis.session.SqlSession session;
    @MockitoBean ObjectStorage storage;
    @MockitoBean GenerationGateway gateway;

    @BeforeEach
    void setUp() {
        when(storage.available()).thenReturn(true);
        config.setPreviewSecret("local-test-preview-secret-32-characters");
        config.setPlanApiKey("test");
        config.setImageApiKey("test");
        config.setImageMaxImages(10);
        config.setPlanningMaxImages(10);
        config.setMaxInputBytes(20000000);
        config.setImageModel("gpt-image-2");
        db.update(
                "INSERT INTO user(id,username,password_hash,created_at,updated_at) VALUES(?,'studio_preview','x',NOW(3),NOW(3))",
                USER);
        for (long person : List.of(PERSON, OTHER)) {
            db.update(
                    "INSERT INTO person(id,user_id,client_request_id,create_hash,name,photo_consent_at,created_at,updated_at) VALUES(?,?,UUID(),UNHEX(SHA2('x',256)),'我',NOW(3),NOW(3),NOW(3))",
                    person,
                    USER);
        }
    }

    @AfterEach
    void noGeneration() {
        verifyNoMoreInteractions(gateway);
    }

    private void file(long id, Long person, String scope) {
        db.update(
                "INSERT INTO file_asset(id,user_id,person_id,scope,bucket,storage_key,mime_type,size_bytes,status,created_at,updated_at) VALUES(?,?,?,?,'test',?,'image/jpeg',100,'READY',NOW(3),NOW(3))",
                id,
                USER,
                person,
                scope,
                "studio-preview-" + id);
    }

    private void photo(long id, String angle) {
        photo(PERSON, id, angle);
    }

    private void photo(long person, long id, String angle) {
        file(id, person, "PERSON_PHOTO");
        db.update(
                "INSERT INTO person_photo(user_id,person_id,file_id,angle,position,created_at,updated_at) VALUES(?,?,?,?,1,NOW(3),NOW(3))",
                USER,
                person,
                id,
                angle);
        session.clearCache();
    }

    private void garment(long id, long person, String category) {
        file(id, person, "DRESS");
        db.update(
                "INSERT INTO dress(id,user_id,person_id,category_id,name,created_at,updated_at) SELECT ?,?,?,id,'单品',NOW(3),NOW(3) FROM dress_category WHERE code=?",
                id,
                USER,
                person,
                category);
        db.update(
                "INSERT INTO dress_image(user_id,person_id,dress_id,asset_id,sort_order,created_at,updated_at) VALUES(?,?,?,?,0,NOW(3),NOW(3))",
                USER,
                person,
                id,
                id);
        session.clearCache();
    }

    private Map<String, Object> input() {
        Map<String, Object> actor =
                new HashMap<>(Map.of("personId", "" + PERSON, "version", "0", "roleKey", "p1"));
        return new HashMap<>(
                Map.of("kind", "STUDIO", "origin", "FREE", "participants", List.of(actor)));
    }

    private Map<String, Object> actor(Map<String, Object> input) {
        return list(input.get("participants")).getFirst();
    }

    private String token(Map<String, Object> body) {
        return (String) preview.preview(USER, body).get("previewToken");
    }

    private Map<String, Object> verified(Map<String, Object> body) {
        return actor(preview.verify(USER, body, token(body)).snapshot());
    }

    private void error(String code, Runnable op) {
        assertThatThrownBy(op::run)
                .isInstanceOfSatisfying(
                        ApiException.class, ex -> assertThat(ex.getCode()).isEqualTo(code));
    }

    @Test
    void noWardrobeSinglePhotoAndBoundSignature() {
        var body = input();
        actor(body).put("clothing", Map.of("mode", "AI"));
        error("PERSON_PHOTO_REQUIRED", () -> token(body));
        photo(7101, "SIDE_BODY");
        var token = token(body);
        var verified = preview.verify(USER, body, token);
        assertThat(verified.config())
                .doesNotContainKeys("planApiKey", "imageApiKey", "previewSecret");
        assertThat(verified.snapshot()).containsEntry("schemaVersion", 4);
        assertThat(actor(verified.snapshot())).containsEntry("items", List.of());
        assertThat(map(actor(verified.snapshot()).get("person")))
                .containsEntry("id", "" + PERSON)
                .doesNotContainKeys("birthDate", "username", "measurements");
        assertThat(list(actor(verified.snapshot()).get("photos"))).hasSize(1);
        error("PREVIEW_STALE", () -> preview.verify(USER, body, token + "x"));
        error(
                "PREVIEW_STALE",
                () -> preview.verify(USER, body, "1" + token.substring(token.indexOf('.'))));
        body.put("requirements", "改动");
        error("PREVIEW_STALE", () -> preview.verify(USER, body, token));
        body.remove("requirements");
        config.setImageModel("another");
        error("PREVIEW_STALE", () -> preview.verify(USER, body, token));
        db.update("UPDATE person SET version=1 WHERE id=?", PERSON);
        session.clearCache();
        error("VERSION_CONFLICT", () -> preview.verify(USER, body, token));
        assertThat(
                        db.queryForObject(
                                "SELECT count(*) FROM dress WHERE user_id=?", Long.class, USER))
                .isZero();
    }

    @Test
    void imageDimensionsMatchThePreviewAndInvalidateChangedSettings() {
        photo(7101, "PORTRAIT");
        var body = input();
        var original = config.getImageParameters();
        var sizes = config.getImageSizesByType();
        try {
            config.setImageSizesByType(Map.of("HAIRSTYLE", "960x1280"));
            config.setImageParameters(Map.of("quality", "high"));
            var first = token(body);
            assertThat(map(preview.verify(USER, body, first).config().get("imageParameters")))
                    .containsEntry("size", "768x1024")
                    .containsEntry("quality", "high");
            assertThat(config.getImageParameters()).doesNotContainKey("size");
            config.setImageParameters(Map.of("size", "1152x1536"));
            error("PREVIEW_STALE", () -> preview.verify(USER, body, first));
            body.put("frame", Map.of("composition", "PORTRAIT"));
            assertThat(map(preview.verify(USER, body, token(body)).config().get("imageParameters")))
                    .containsEntry("size", "1152x1536");
            config.setImageParameters(Map.of());
            assertThat(map(preview.verify(USER, body, token(body)).config().get("imageParameters")))
                    .containsEntry("size", "960x1280");
            for (var bad :
                    List.of("1024x1024", "1024x768", "auto", "0x0", "99999999999999999999x4")) {
                config.setImageParameters(Map.of("size", bad));
                error("GENERATION_UNAVAILABLE", () -> token(body));
            }
        } finally {
            config.setImageParameters(original);
            config.setImageSizesByType(sizes);
        }
    }

    @Test
    void photoOrderAndBeauty() {
        photo(7101, "FULL_BODY");
        photo(7102, "LEFT_FACE");
        photo(7103, "PORTRAIT");
        var body = input();
        config.setImageMaxImages(2);
        var full = preview.preview(USER, body);
        assertThat(list(actor(full).get("photos")))
                .extracting(p -> p.get("angle"))
                .containsExactly("PORTRAIT", "FULL_BODY");
        assertThat((List<?>) full.get("warnings")).isNotEmpty();
        body.put("frame", Map.of("composition", "PORTRAIT"));
        for (String mode : List.of("NATURAL", "REAL", "RETOUCH")) {
            actor(body).put("beauty", Map.of("mode", mode));
            var p = actor(preview.preview(USER, body));
            assertThat(list(p.get("photos")))
                    .extracting(photo -> photo.get("angle"))
                    .containsExactly("PORTRAIT", "LEFT_FACE");
            assertThat(map(p.get("beauty"))).containsEntry("mode", mode);
        }
        actor(body).put("beauty", Map.of("mode", "CUSTOM"));
        error("INVALID_ARGUMENT", () -> token(body));
        actor(body).put("beauty", Map.of("mode", "CUSTOM", "description", "保留雀斑"));
        assertThat(token(body)).isNotBlank();
    }

    @Test
    void sessionAndBorrowing() {
        photo(7101, "PORTRAIT");
        garment(7212, OTHER, "COAT");
        var body = input();
        var clothing =
                new HashMap<String, Object>(
                        Map.of(
                                "mode",
                                "WARDROBE",
                                "requiredItems",
                                List.of(
                                        Map.of(
                                                "dressId",
                                                "7212",
                                                "version",
                                                "0",
                                                "ownerPersonId",
                                                "" + OTHER))));
        actor(body).put("clothing", clothing);
        error("WARDROBE_INCOMPLETE", () -> token(body));
        clothing.put("fillMode", "AI");
        var snapshot = verified(body);
        assertThat(list(snapshot.get("items")).getFirst())
                .containsEntry("ownerPersonId", "" + OTHER)
                .containsEntry("required", true);
        clothing.put("fillMode", "WARDROBE");
        garment(7213, PERSON, "DRESS");
        var token = token(body);
        assertThat(list(actor(preview.verify(USER, body, token).snapshot()).get("items")))
                .hasSize(2);
        db.update("UPDATE dress SET version=version+1 WHERE id=7213");
        session.clearCache();
        error("PREVIEW_STALE", () -> preview.verify(USER, body, token));
        db.update("UPDATE dress SET version=version+1 WHERE id=7212");
        session.clearCache();
        error("VERSION_CONFLICT", () -> preview.verify(USER, body, token));
        db.update("UPDATE person SET user_id=? WHERE id=?", USER - 1, OTHER);
        session.clearCache();
        error("DRESS_NOT_FOUND", () -> token(body));
    }

    @Test
    void referencesAreScopedAndMandatoryBeforeSupplementaryPhotos() {
        var body = input();
        photo(7101, "FULL_BODY");
        photo(7102, "PORTRAIT");
        actor(body).put("clothing", Map.of("mode", "REFERENCE"));
        actor(body).put("hair", Map.of("mode", "REFERENCE"));
        file(7301, null, "REFERENCE");
        file(7302, null, "REFERENCE");
        body.put(
                "references",
                List.of(
                        Map.of("fileId", "7301", "uses", List.of("HAIR")),
                        Map.of("fileId", "7302", "uses", List.of("CLOTHING"))));
        config.setPlanningMaxImages(3);
        assertThat(list(verified(body).get("photos"))).hasSize(1);
        config.setMaxInputBytes(299);
        error("REFERENCE_BUDGET_EXCEEDED", () -> token(body));
        db.update("UPDATE file_asset SET scope='AVATAR' WHERE id=7302");
        session.clearCache();
        error("FILE_NOT_FOUND", () -> token(body));
    }

    @Test
    void evaluationWorksEvenAfterDressWasRemoved() {
        var body = input();
        file(7301, PERSON, "DRESS");
        db.update(
                "INSERT INTO outfit(id,user_id,person_id,name,created_at,updated_at) VALUES(7401,?,?,'通勤',NOW(3),NOW(3))",
                USER,
                PERSON);
        db.update(
                """
        INSERT INTO outfit_item(user_id,person_id,outfit_id,dress_id,position,snapshot,created_at,updated_at)
        VALUES(?,?,7401,7301,0,'{"dressId":"7301","dressName":"裙子","imageFileIds":["7301"],"categoryCode":"DRESS"}',NOW(3),NOW(3))
        """,
                USER,
                PERSON);
        body.put("kind", "OUTFIT_EVALUATION");
        actor(body).put("clothing", Map.of("mode", "FIXED", "outfitId", "7401", "revision", "0"));
        var original = config.getImageParameters();
        try {
            config.setImageParameters(Map.of("size", "1024x1024"));
            assertThat(token(body)).isNotBlank();
        } finally {
            config.setImageParameters(original);
        }
        var snapshot = verified(body);
        assertThat(list(snapshot.get("photos"))).isEmpty();
        assertThat(list(snapshot.get("items")).getFirst()).containsEntry("missing", true);
        body.put("kind", "OUTFIT_TRY_ON");
        photo(7101, "PORTRAIT");
        error("WARDROBE_INCOMPLETE", () -> token(body));
        garment(7303, PERSON, "DRESS");
        db.update(
                "UPDATE outfit_item SET dress_id=7303,snapshot=JSON_SET(snapshot,'$.dressId','7303','$.imageFileIds[0]','7303') WHERE outfit_id=7401");
        session.clearCache();
        assertThat(list(verified(body).get("items"))).hasSize(1);
    }

    @Test
    void catalogVersionsAreBound() {
        var body = input();
        photo(7101, "PORTRAIT");
        actor(body).put("hair", Map.of("mode", "CATALOG", "key", "classic-bob", "version", "v2"));
        assertThat(map(verified(body).get("hairstyle"))).containsEntry("id", "classic-bob");
        actor(body).put("hair", Map.of("mode", "CATALOG", "key", "classic-bob", "version", "v1"));
        error("HAIRSTYLE_CHANGED", () -> token(body));
    }

    @Test
    void sharesMeasurementsOnlyWhenRequested() {
        photo(7101, "PORTRAIT");
        var body = input();
        db.update(
                "INSERT INTO body_measurement(user_id,person_id,record_kind,height,created_at,updated_at) VALUES(?,?,'CURRENT',175.5,NOW(3),NOW(3))",
                USER,
                PERSON);
        assertThat(map(verified(body).get("person"))).doesNotContainKey("measurements");
        actor(body).put("useMeasurements", true);
        var sizes = map(map(verified(body).get("person")).get("measurements"));
        assertThat(sizes)
                .containsKey("height")
                .doesNotContainKeys("id", "createdAt", "updatedAt", "current");
        assertThat(((Number) sizes.get("height")).doubleValue()).isEqualTo(175.5);
    }

    @Test
    void exactFieldsAndTypes() {
        var body = input();
        actor(body).put("extra", true);
        error("INVALID_ARGUMENT", () -> preview.normalize(body));
        actor(body).remove("extra");
        actor(body).put("clothing", Map.of("mode", "AI", "requiredDressIds", List.of("12")));
        error("INVALID_ARGUMENT", () -> preview.normalize(body));
        actor(body)
                .put(
                        "clothing",
                        Map.of(
                                "mode",
                                "WARDROBE",
                                "requiredItems",
                                List.of(
                                        Map.of(
                                                "ownerPersonId",
                                                PERSON,
                                                "dressId",
                                                "12",
                                                "version",
                                                "0"))));
        error("INVALID_ARGUMENT", () -> preview.normalize(body));
        actor(body).put("clothing", Map.of("mode", "WARDROBE", "fillMode", "AI"));
        error("INVALID_ARGUMENT", () -> preview.normalize(body));
        actor(body).put("clothing", Map.of("mode", "KEEP"));
        body.put("output", Map.of("count", 2));
        error("INVALID_ARGUMENT", () -> preview.normalize(body));
        assertThat(preview.capabilities())
                .containsEntry("maxParticipants", 4)
                .containsEntry("outputCounts", List.of(1, 2, 4, 6));
    }

    @Test
    void wardrobeUsesOnlyWearersCandidatesAndReservesMandatorySlots() {
        photo(7101, "PORTRAIT");
        photo(7102, "FULL_BODY");
        photo(7103, "LEFT_FACE");
        garment(7401, PERSON, "TOP");
        garment(7402, OTHER, "BOTTOM");
        var body = input();
        actor(body)
                .put(
                        "clothing",
                        Map.of(
                                "mode",
                                "WARDROBE",
                                "requiredDressIds",
                                List.of("7401"),
                                "inspiration",
                                Map.of("key", "minimal-gray-layers", "version", "v1")));
        error("WARDROBE_INCOMPLETE", () -> token(body));
        garment(7403, PERSON, "BOTTOM");
        config.setPlanningMaxImages(4);
        config.setImageMaxImages(3);
        var snapshot = verified(body);
        assertThat(list(snapshot.get("photos"))).hasSize(1);
        assertThat(list(snapshot.get("items")))
                .extracting(i -> i.get("dressId"))
                .containsExactly("7401", "7403");
        assertThat(map(snapshot.get("outfitInspiration")))
                .containsEntry("id", "minimal-gray-layers");
        config.setPlanningMaxImages(3);
        error("REFERENCE_BUDGET_EXCEEDED", () -> token(body));
    }

    private Map<String, Object> duo() {
        var body = input();
        body.put(
                "participants",
                List.of(
                        actor(body),
                        new HashMap<>(
                                Map.of(
                                        "personId",
                                        "" + OTHER,
                                        "version",
                                        "0",
                                        "roleKey",
                                        "p2",
                                        "beauty",
                                        Map.of("mode", "RETOUCH")))));
        return body;
    }

    @Test
    void reservesAllIdentitiesAndSharedReferenceBeforeRotatingSpareCapacity() {
        var body = duo();
        photo(7101, "PORTRAIT");
        photo(7102, "LEFT_FACE");
        photo(7103, "FULL_BODY");
        error("PERSON_PHOTO_REQUIRED", () -> token(body));
        photo(OTHER, 7121, "PORTRAIT");
        photo(OTHER, 7122, "LEFT_FACE");
        photo(OTHER, 7123, "FULL_BODY");
        file(7301, null, "REFERENCE");
        body.put(
                "references",
                List.of(
                        Map.of(
                                "fileId",
                                "7301",
                                "uses",
                                List.of("SCENE", "LIGHT"),
                                "sceneMode",
                                "PRESERVE")));
        body.put("frame", Map.of("scene", Map.of("mode", "REFERENCE")));
        config.setImageMaxImages(5);
        var result = preview.preview(USER, body);
        var actors = list(result.get("participants"));
        assertThat(actors).hasSize(2);
        assertThat(list(actors.getFirst().get("photos")))
                .extracting(p -> p.get("fileId"))
                .containsExactly("7101", "7103");
        assertThat(list(actors.getLast().get("photos")))
                .extracting(p -> p.get("fileId"))
                .containsExactly("7121", "7123");
        assertThat(map(actors.getLast().get("beauty"))).containsEntry("mode", "RETOUCH");
        var snapshot = preview.verify(USER, body, (String) result.get("previewToken")).snapshot();
        assertThat(list(snapshot.get("participants")))
                .extracting(p -> map(p.get("person")).get("id"))
                .containsExactly("" + PERSON, "" + OTHER);
        assertThat(list(snapshot.get("references"))).hasSize(1);
        config.setImageMaxImages(2);
        error("REFERENCE_BUDGET_EXCEEDED", () -> token(body));
    }

    @Test
    void configuredLimitAndSecondParticipantVersion() {
        var body = duo();
        photo(7101, "PORTRAIT");
        photo(OTHER, 7121, "FULL_BODY");
        var token = token(body);
        db.update("UPDATE person SET version=1 WHERE id=?", OTHER);
        session.clearCache();
        error("VERSION_CONFLICT", () -> preview.verify(USER, body, token));
        config.setMaxParticipants(1);
        try {
            assertThat(preview.capabilities()).containsEntry("maxParticipants", 1);
            error("INVALID_ARGUMENT", () -> token(body));
        } finally {
            config.setMaxParticipants(4);
        }
    }

    @Test
    void firstPreviewResolvesRolesOutsideTransactionAndSignsTheConfirmedAssignment()
            throws Exception {
        var body = duo();
        body.put("frame", Map.of("pose", Map.of("mode", "REFERENCE")));
        for (var member : list(body.get("participants")))
            member.put("clothing", Map.of("mode", "REFERENCE"));
        var source = Map.of("fileId", "7301", "uses", List.of("POSE", "CLOTHING"));
        body.put("references", List.of(source));
        photo(7101, "PORTRAIT");
        photo(OTHER, 7121, "PORTRAIT");
        file(7301, null, "REFERENCE");
        when(storage.read("test", "studio-preview-7301", 100)).thenReturn(new byte[100]);
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenReturn(
                        """
            {"roles":[{"referenceRole":"r1","label":"窗边坐着的人"},{"referenceRole":"r2","label":"旁边站着的人"}]}
            """);
        // Commit this fixture so the mock gateway observes the real transaction boundary.
        TestTransaction.flagForCommit();
        TestTransaction.end();
        try {
            var first = preview.preview(USER, body);
            var ref = new LinkedHashMap<>(list(first.get("referenceSummary")).getFirst());
            assertThat(ref.remove("roles")).isNotNull();
            assertThat(ref).containsKeys("roleToken", "bindings");
            body.put("references", List.of(ref));
            TestTransaction.start();
            var previewToken = (String) first.get("previewToken");
            var frozen = preview.verify(USER, body, previewToken).snapshot();
            assertThat(frozen.toString()).doesNotContain("roleToken");
            assertThat(list(frozen.get("references")).getFirst()).containsKeys("roles", "bindings");
            ref.put(
                    "bindings",
                    List.of(
                            Map.of(
                                    "roleKey",
                                    "p1",
                                    "referenceRole",
                                    "r1",
                                    "uses",
                                    List.of("CLOTHING")),
                            Map.of("roleKey", "p1", "referenceRole", "r2", "uses", List.of("POSE")),
                            Map.of(
                                    "roleKey",
                                    "p2",
                                    "referenceRole",
                                    "r2",
                                    "uses",
                                    List.of("CLOTHING")),
                            Map.of(
                                    "roleKey",
                                    "p2",
                                    "referenceRole",
                                    "r1",
                                    "uses",
                                    List.of("POSE"))));
            error("PREVIEW_STALE", () -> preview.verify(USER, body, previewToken));
            var swapped = verified(body);
            assertThat(map(swapped.get("person"))).containsEntry("id", "" + PERSON);
            verify(gateway, times(1)).plan(anyMap(), anyString(), anyString(), anyList());
            verify(storage, times(1)).read("test", "studio-preview-7301", 100);
        } finally {
            if (TestTransaction.isActive()) TestTransaction.end();
            db.update("DELETE FROM person_photo WHERE user_id=?", USER);
            db.update("DELETE FROM file_asset WHERE user_id=?", USER);
            db.update("DELETE FROM person WHERE user_id=?", USER);
            db.update("DELETE FROM user WHERE id=?", USER);
        }
    }

    @Test
    void mandatoryWardrobeItemsDoNotConsumeAnExtraTurn() {
        var body = duo();
        for (var member : list(body.get("participants")))
            member.put("clothing", Map.of("mode", "WARDROBE"));
        photo(7101, "PORTRAIT");
        photo(OTHER, 7121, "PORTRAIT");
        garment(7501, PERSON, "DRESS");
        garment(7502, PERSON, "TOP");
        garment(7503, PERSON, "TOP");
        garment(7504, OTHER, "TOP");
        garment(7505, OTHER, "TOP");
        garment(7506, OTHER, "DRESS");
        config.setImageMaxImages(6);
        var people = list(preview.preview(USER, body).get("participants"));
        for (var member : people) assertThat(list(member.get("items"))).hasSize(2);
    }

    @Test
    void oneScenePhotoReservesBothStagesAndBytesForTheWholeGroup() {
        photo(7101, "PORTRAIT");
        photo(OTHER, 7102, "PORTRAIT");
        var body = duo();
        body.put(
                "frame",
                Map.of("scene", Map.of("mode", "CATALOG", "key", "WUGONG", "version", "v2")));
        var scene = catalog.detail("SCENE", "WUGONG");
        long bytes = scene.image().sizeBytes();
        config.setPlanningMaxImages(2);
        error("REFERENCE_BUDGET_EXCEEDED", () -> token(body));
        config.setPlanningMaxImages(3);
        config.setImageMaxImages(2);
        error("REFERENCE_BUDGET_EXCEEDED", () -> token(body));
        config.setImageMaxImages(3);
        config.setMaxInputBytes(bytes + 199);
        error("REFERENCE_BUDGET_EXCEEDED", () -> token(body));
        config.setMaxInputBytes(bytes + 200);
        var approved = token(body);
        var frozen = preview.verify(USER, body, approved).snapshot();
        assertThat(map(map(frozen.get("catalogSources")).get("scene")))
                .containsEntry("referenceBytes", bytes)
                .containsEntry("imageSha256", scene.image().sha256());
        body.put(
                "frame",
                Map.of("scene", Map.of("mode", "CATALOG", "key", "BEACH", "version", "v2")));
        error("PREVIEW_STALE", () -> preview.verify(USER, body, approved));
    }

    @Test
    void swappingPoseSlotsChangesThePreviewTokenAndKeepsTemplateLooksAndScene() {
        photo(7101, "PORTRAIT");
        photo(OTHER, 7102, "PORTRAIT");
        var body = duo();
        body.put("origin", "TEMPLATE");
        body.put("template", Map.of("key", "SUNSET_PAIR", "version", "v1"));
        var pose =
                new HashMap<String, Object>(
                        Map.of("mode", "CATALOG", "key", "RIDGE_PAIR", "version", "v3"));
        body.put(
                "frame",
                Map.of(
                        "scene",
                        Map.of("mode", "CATALOG", "key", "WUGONG", "version", "v2"),
                        "pose",
                        pose));
        var original = preview.preview(USER, body);
        assertThat(map(original.get("frame"))).containsEntry("layout", "左前领路（p1）、右后跟随（p2）");
        pose.put("roleOrder", List.of("p2", "p1"));
        error(
                "PREVIEW_STALE",
                () -> preview.verify(USER, body, (String) original.get("previewToken")));
        var swapped = preview.preview(USER, body);
        assertThat(swapped.get("participants")).isEqualTo(original.get("participants"));
        assertThat(map(swapped.get("frame")))
                .containsEntry("layout", "左前领路（p2）、右后跟随（p1）")
                .containsEntry("scene", map(original.get("frame")).get("scene"));
        var frozen = preview.verify(USER, body, (String) swapped.get("previewToken")).snapshot();
        var sources = map(frozen.get("catalogSources"));
        assertThat(map(sources.get("pose"))).containsEntry("roleOrder", List.of("p2", "p1"));
        assertThat(map(sources.get("template"))).containsEntry("roleOrder", List.of("p1", "p2"));
        var model = catalog.detail("POSE", "RIDGE_PAIR");
        var scene = catalog.detail("SCENE", "WUGONG");
        long bytes =
                200
                        + scene.image().sizeBytes()
                        + (model.image() == null ? 0 : model.image().sizeBytes());
        int slots = model.image() == null ? 3 : 4;
        config.setImageMaxImages(slots - 1);
        error("REFERENCE_BUDGET_EXCEEDED", () -> token(body));
        config.setImageMaxImages(slots);
        config.setPlanningMaxImages(slots - 1);
        error("REFERENCE_BUDGET_EXCEEDED", () -> token(body));
        config.setPlanningMaxImages(slots);
        config.setMaxInputBytes(bytes - 1);
        error("REFERENCE_BUDGET_EXCEEDED", () -> token(body));
        config.setMaxInputBytes(bytes);
        assertThat(token(body)).isNotBlank();
    }

    @Test
    void templatePreservesExplicitSelectionsAndResolvesLightingAndCatalogWithoutExtraImages() {
        photo(7101, "PORTRAIT");
        var body = input();
        body.put("origin", "TEMPLATE");
        body.put("template", Map.of("key", "WINDOW_SOLO", "version", "v1"));
        config.setPlanningMaxImages(1);
        config.setImageMaxImages(1);
        var original = preview.preview(USER, body);
        assertThat(map(original.get("template"))).containsEntry("adjusted", false);
        assertThat(map(original.get("template")).get("light").toString()).contains("日光");
        assertThat(map(actor(original).get("hair"))).containsEntry("mode", "AI");
        assertThat(actor(original).get("clothing").toString()).contains("鼠尾草");
        assertThat(map(original.get("frame"))).containsEntry("composition", "FULL_BODY");
        assertThat(actor(body)).doesNotContainKeys("hair", "clothing");
        body.put(
                "frame",
                Map.of(
                        "scene",
                        Map.of("mode", "CATALOG", "key", "BEACH", "version", "v2"),
                        "pose",
                        Map.of("mode", "CATALOG", "key", "SIT", "version", "v3"),
                        "composition",
                        "PORTRAIT"));
        file(7102, null, "REFERENCE");
        body.put("references", List.of(Map.of("fileId", "7102", "uses", List.of("LIGHT"))));
        error("REFERENCE_BUDGET_EXCEEDED", () -> token(body));
        var beach = catalog.detail("SCENE", "BEACH");
        var sit = catalog.detail("POSE", "SIT");
        int budget = 2 + (beach.image() == null ? 0 : 1) + (sit.image() == null ? 0 : 1);
        config.setPlanningMaxImages(budget);
        config.setImageMaxImages(budget);
        var custom = preview.preview(USER, body);
        assertThat(map(custom.get("template"))).containsEntry("light", "");
        assertThat(map(custom.get("frame"))).containsEntry("composition", "PORTRAIT");
        assertThat(custom.get("frame").toString())
                .contains(beach.presets().get("scene"), sit.presets().get("pose"))
                .doesNotContain("窗户照入");
        var frozen = preview.verify(USER, body, (String) custom.get("previewToken")).snapshot();
        assertThat(map(frozen.get("catalogSources"))).containsOnlyKeys("scene", "pose", "template");
        assertThat(frozen.toString()).doesNotContain("窗户照入", "自然站立");
        body.put("template", Map.of("key", "WINDOW_SOLO", "version", "v2"));
        error("PREVIEW_STALE", () -> token(body));
    }

    @Test
    void adjustedTemplateChangesOnlyInheritedFrameAndKeepsTheSelectedRole() {
        photo(7101, "PORTRAIT");
        var body = input();
        actor(body).put("roleKey", "p2");
        body.put("origin", "TEMPLATE");
        body.put("template", Map.of("key", "SUNSET_PAIR", "version", "v1"));
        var adjusted = preview.preview(USER, body);
        assertThat(map(adjusted.get("template"))).containsEntry("adjusted", true);
        assertThat((List<?>) adjusted.get("warnings")).isNotEmpty();
        assertThat(adjusted.get("frame").toString()).contains("单人", "居中").doesNotContain("牵手");
        assertThat(actor(adjusted).get("hair").toString())
                .contains("短发")
                .doesNotContain("长卷发", "右侧");
        body.put(
                "frame",
                Map.of(
                        "pose",
                        Map.of("mode", "TEXT", "description", "跳跃"),
                        "composition",
                        "PORTRAIT"));
        var custom = preview.preview(USER, body);
        assertThat(map(custom.get("frame"))).containsEntry("composition", "PORTRAIT");
        assertThat(custom.get("frame").toString()).contains("跳跃").doesNotContain("站立", "牵手");
        error(
                "PREVIEW_STALE",
                () -> preview.verify(USER, body, (String) adjusted.get("previewToken")));
    }

    @Test
    void standalonePresetsCheckVersionAndCountAndBindSourceEvenForIdenticalText() {
        photo(7101, "PORTRAIT");
        var body = input();
        body.put("frame", Map.of("pose", Map.of("mode", "CATALOG", "key", "SIT", "version", "v3")));
        var approved = preview.preview(USER, body);
        var pair = duo();
        pair.put("frame", body.get("frame"));
        error("CATALOG_PARTICIPANTS_MISMATCH", () -> token(pair));
        body.put("frame", Map.of("pose", map(approved.get("frame")).get("pose")));
        error(
                "PREVIEW_STALE",
                () -> preview.verify(USER, body, (String) approved.get("previewToken")));
        body.put(
                "frame",
                Map.of("scene", Map.of("mode", "CATALOG", "key", "GONE", "version", "v1")));
        error("PREVIEW_STALE", () -> token(body));
    }

    @Test
    void addedRoleUsesCoordinatedStyleAndCompositionReferenceDoesNotForceTemplateCrop() {
        photo(7101, "PORTRAIT");
        photo(OTHER, 7102, "PORTRAIT");
        file(7103, null, "REFERENCE");
        var body = duo();
        body.put("origin", "TEMPLATE");
        body.put("template", Map.of("key", "WINDOW_SOLO", "version", "v1"));
        body.put("references", List.of(Map.of("fileId", "7103", "uses", List.of("COMPOSITION"))));
        var adjusted = preview.preview(USER, body);
        var members = list(adjusted.get("participants"));
        assertThat(members.getFirst().get("clothing").toString()).contains("鼠尾草");
        assertThat(members.getLast().get("clothing").toString())
                .contains("同框")
                .doesNotContain("鼠尾草");
        assertThat(map(adjusted.get("frame"))).doesNotContainKeys("composition", "layout");
        assertThat(adjusted.get("frame").toString()).contains("2 人").doesNotContain("望向窗外");
        var verified = preview.verify(USER, body, (String) adjusted.get("previewToken"));
        assertThat(verified.config()).doesNotContainKey("compositionType");
        int max = config.getMaxTextChars();
        try {
            config.setMaxTextChars(300);
            error("REFERENCE_BUDGET_EXCEEDED", () -> token(body));
        } finally {
            config.setMaxTextChars(max);
        }
    }
}
