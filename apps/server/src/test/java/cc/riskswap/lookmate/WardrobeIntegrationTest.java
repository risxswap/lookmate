package cc.riskswap.lookmate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.dao.mapper.DressMapper;
import cc.riskswap.lookmate.scheduler.*;
import cc.riskswap.lookmate.service.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.*;

@EnabledIfEnvironmentVariable(named = "LOOKMATE_INTEGRATION", matches = "true")
@SpringBootTest
@org.springframework.test.context.bean.override.mockito.MockitoBean(
        types = {
            cc.riskswap.lookmate.scheduler.AssetScheduler.class,
            cc.riskswap.lookmate.scheduler.RecognitionScheduler.class,
            cc.riskswap.lookmate.scheduler.GenerationScheduler.class
        })
class WardrobeIntegrationTest {
    private static final long USER = -901, OTHER = -902, FILE = 9007199254760000L;
    @Autowired WardrobeService service;
    @Autowired PersonService people;
    private Long person, sibling, foreign;

    private Long person(long user) {
        return Long.valueOf(
                people.create(
                                user,
                                "{\"clientRequestId\":\""
                                        + UUID.randomUUID()
                                        + "\",\"name\":\"同名\"}")
                        .getId());
    }

    @Autowired cc.riskswap.lookmate.config.RecognitionProperties recognitionProperties;
    @Autowired JdbcTemplate jdbc;
    @Autowired org.springframework.web.context.WebApplicationContext webContext;
    @MockitoSpyBean DressMapper mapper;
    @MockitoBean RecognitionAvailability availability;

    @BeforeEach
    void setup() {
        clean();
        recognitionProperties.setPendingLimit(100);
        recognitionProperties.setUserPendingLimit(20);
        when(availability.available()).thenReturn(false);
        when(availability.configSnapshot()).thenReturn("{}");
        for (long user : new long[] {USER, OTHER})
            jdbc.update(
                    "INSERT INTO `user`(id,username,password_hash,created_at,updated_at) VALUES(?,?,'TEST',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                    user,
                    "wardrobe_test_" + -user);
        person = person(USER);
        sibling = person(USER);
        foreign = person(OTHER);
        for (int i = 0; i < 5; i++)
            jdbc.update(
                    "INSERT INTO file_asset(id,user_id,scope,person_id,bucket,storage_key,status,mime_type,size_bytes,width,height,expires_at,created_at,updated_at) VALUES(?,?,'DRESS',?,'test',?,'TEMP','image/jpeg',100,10,10,DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 1 HOUR),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                    FILE + i,
                    i == 4 ? OTHER : USER,
                    i == 4 ? foreign : person,
                    "wardrobe/" + i);
    }

    @AfterEach
    void clean() {
        reset(mapper);
        for (String table :
                List.of(
                        "model_call",
                        "person",
                        "file_reference",
                        "dress_recognition",
                        "dress_image",
                        "dress",
                        "design_group",
                        "file_asset"))
            jdbc.update("DELETE FROM " + table + " WHERE user_id IN (?,?)", USER, OTHER);
        jdbc.update("DELETE FROM `user` WHERE id IN (?,?)", USER, OTHER);
    }

    private Map<String, Object> createBody() {
        return Map.of(
                "name",
                "  通勤上衣  ",
                "categoryId",
                service.categories().getFirst().getId(),
                "images",
                List.of(Map.of("fileId", "" + FILE), Map.of("fileId", "" + (FILE + 1))));
    }

    private void error(Runnable op, String code) {
        assertThatThrownBy(op::run)
                .isInstanceOfSatisfying(
                        ApiException.class, e -> assertThat(e.getCode()).isEqualTo(code));
    }

    @Test
    void savesOnceReordersIdentityAndTextDoesNotRecognize() {
        var d = service.create(USER, person, createBody());
        assertThat(d.getName()).isEqualTo("通勤上衣");
        assertThat(d.getRecognition().getStatus()).isEqualTo("FAILED");
        assertThat(d.getRecognition().getErrorCode()).isEqualTo("RECOGNITION_UNAVAILABLE");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT status FROM file_asset WHERE id=?", String.class, FILE))
                .isEqualTo("READY");
        var ids = d.getImages().stream().map(i -> i.getId()).toList();
        d =
                service.patch(
                        USER,
                        person,
                        d.getId(),
                        Map.of(
                                "version",
                                d.getVersion(),
                                "notes",
                                "test",
                                "seasons",
                                List.of("SPRING", "WINTER")));
        assertThat(d.getImageRevision()).isEqualTo("1");
        assertThat(count("dress_recognition")).isEqualTo(1);
        d =
                service.patch(
                        USER,
                        person,
                        d.getId(),
                        Map.of(
                                "version",
                                d.getVersion(),
                                "images",
                                List.of(
                                        Map.of("imageId", ids.get(1)),
                                        Map.of("imageId", ids.get(0)))));
        assertThat(d.getImageRevision()).isEqualTo("2");
        assertThat(count("dress_recognition")).isEqualTo(2);
        assertThat(d.getImages())
                .extracting(i -> i.getId())
                .containsExactly(ids.get(1), ids.get(0));
        String id = d.getId();
        error(
                () -> service.patch(USER, person, id, Map.of("version", "2", "images", List.of())),
                "VALIDATION_ERROR");
        assertThat(service.detail(USER, person, id).getImages()).hasSize(2);
        assertThat(service.list(USER, person, "2147483647", "100", null).getItems()).isEmpty();
        error(() -> service.detail(OTHER, foreign, id), "DRESS_NOT_FOUND");
        error(() -> service.delete(OTHER, foreign, id, "0"), "DRESS_NOT_FOUND");
    }

    @Test
    void rejectsForeignExpiredInvalidMetadataAndRollsBackCreate() {
        var body = new HashMap<>(createBody());
        for (long file : new long[] {FILE + 4, FILE + 99}) {
            body.put("images", List.of(Map.of("fileId", "" + file)));
            error(() -> service.create(USER, person, body), "FILE_NOT_FOUND");
        }
        jdbc.update(
                "UPDATE file_asset SET expires_at=DATE_SUB(UTC_TIMESTAMP(3),INTERVAL 1 SECOND) WHERE id=?",
                FILE);
        body.put("images", List.of(Map.of("fileId", "" + FILE)));
        error(() -> service.create(USER, person, body), "FILE_NOT_USABLE");
        jdbc.update("UPDATE file_asset SET mime_type='text/plain' WHERE id=?", FILE + 1);
        body.put("images", List.of(Map.of("fileId", "" + (FILE + 1))));
        error(() -> service.create(USER, person, body), "FILE_NOT_USABLE");
        assertThat(count("dress")).isZero();
        assertThat(count("dress_image")).isZero();
    }

    @Test
    void savesRawImagesWithUnknownDimensionsAndQueuesRecognition() {
        jdbc.update(
                "UPDATE file_asset SET width=NULL,height=NULL WHERE id IN (?,?)", FILE, FILE + 1);
        when(availability.available()).thenReturn(true);
        var dress = service.create(USER, person, createBody());
        assertThat(dress.getImages()).hasSize(2);
        assertThat(dress.getRecognition().getStatus()).isEqualTo("PENDING");
        assertThat(count("dress_recognition")).isEqualTo(1);
        assertThat(count("model_call")).isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM file_asset WHERE id IN (?,?) AND status='READY' AND width IS NULL AND height IS NULL",
                                Long.class,
                                FILE,
                                FILE + 1))
                .isEqualTo(2L);
        assertThat(service.detail(USER, person, dress.getId()).getImages()).hasSize(2);
    }

    @Test
    void manualNullResetVersionAndHistoricalAi() {
        var d = service.create(USER, person, createBody());
        String id = d.getId(), image = d.getImages().getFirst().getId();
        jdbc.update(
                "UPDATE dress_recognition SET status='SUCCEEDED' WHERE id=?",
                d.getRecognition().getId());
        jdbc.update(
                "UPDATE dress_image SET pattern='AI',recognition_id=? WHERE id=?",
                d.getRecognition().getId(),
                image);
        var nullValue = new HashMap<String, Object>();
        nullValue.put("pattern", null);
        d =
                service.manual(
                        USER,
                        person,
                        id,
                        image,
                        Map.of("version", "0", "manualFeatures", nullValue));
        assertThat(d.getImages().getFirst().getEffectiveFeatures()).containsEntry("pattern", null);
        error(
                () ->
                        service.manual(
                                USER,
                                person,
                                id,
                                image,
                                Map.of(
                                        "version",
                                        "0",
                                        "manualFeatures",
                                        Map.of("pattern", "stale"))),
                "VERSION_CONFLICT");
        d =
                service.manual(
                        USER,
                        person,
                        id,
                        image,
                        Map.of("version", "1", "resetFeatureKeys", List.of("pattern")));
        assertThat(d.getImages().getFirst().getEffectiveFeatures()).containsEntry("pattern", "AI");
        d =
                service.patch(
                        USER,
                        person,
                        id,
                        Map.of(
                                "version",
                                d.getVersion(),
                                "images",
                                List.of(
                                        Map.of("imageId", d.getImages().get(1).getId()),
                                        Map.of("imageId", image))));
        assertThat(d.getImages().get(1).isAiCurrent()).isFalse();
        assertThat(d.getImages().get(1).getEffectiveFeatures()).doesNotContainKey("pattern");
        error(
                () ->
                        service.manual(
                                USER,
                                person,
                                id,
                                image,
                                Map.of(
                                        "version",
                                        "2",
                                        "manualFeatures",
                                        Map.of("unrecognized", "x"))),
                "VALIDATION_ERROR");
    }

    @Test
    void retryRequiresCurrentIdAndConfirmationAndPreservesTerminalHistory() {
        var d = service.create(USER, person, createBody());
        String id = d.getId(), recognition = d.getRecognition().getId();
        error(
                () -> service.retry(USER, person, id, Map.of("recognitionId", recognition)),
                "RECOGNITION_UNAVAILABLE");
        assertThat(count("dress_recognition")).isEqualTo(1);
        jdbc.update(
                "UPDATE dress_recognition SET status='UNKNOWN',holds_input_assets=1 WHERE id=?",
                recognition);
        when(availability.available()).thenReturn(true);
        error(
                () -> service.retry(USER, person, id, Map.of("recognitionId", recognition)),
                "UNKNOWN_CONFIRMATION_REQUIRED");
        var next =
                service.retry(
                        USER,
                        person,
                        id,
                        Map.of("recognitionId", recognition, "confirmUnknown", true));
        assertThat(next.getStatus()).isEqualTo("PENDING");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT status FROM dress_recognition WHERE id=?",
                                String.class,
                                recognition))
                .isEqualTo("SUPERSEDED");
        error(
                () ->
                        service.retry(
                                USER,
                                person,
                                id,
                                Map.of("recognitionId", recognition, "confirmUnknown", true)),
                "RECOGNITION_NOT_RETRYABLE");
    }

    @Test
    void successfulRecognitionCanRunAgainWithoutDeletingHistoryOrManualFeatures() {
        var dress = service.create(USER, person, createBody());
        String id = dress.getId();
        String previous = dress.getRecognition().getId();
        String image = dress.getImages().getFirst().getId();
        jdbc.update("UPDATE dress_recognition SET status='SUCCEEDED' WHERE id=?", previous);
        service.manual(
                USER,
                person,
                id,
                image,
                Map.of("version", "0", "manualFeatures", Map.of("pattern", "人工图案")));
        when(availability.available()).thenReturn(true);

        var next = service.retry(USER, person, id, Map.of("recognitionId", previous));

        assertThat(next.getId()).isNotEqualTo(previous);
        assertThat(next.getStatus()).isEqualTo("PENDING");
        assertThat(count("dress_recognition")).isEqualTo(2);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT status FROM dress_recognition WHERE id=?",
                                String.class,
                                previous))
                .isEqualTo("SUCCEEDED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT attempt_no FROM dress_recognition WHERE id=?",
                                Integer.class,
                                next.getId()))
                .isEqualTo(2);
        assertThat(service.detail(USER, person, id).getImages().getFirst().getManualFeatures())
                .containsEntry("pattern", "人工图案");
        assertThat(service.detail(USER, person, id).getImages().getFirst().getEffectiveFeatures())
                .containsEntry("pattern", "人工图案");
        error(
                () -> service.retry(USER, person, id, Map.of("recognitionId", previous)),
                "RECOGNITION_NOT_RETRYABLE");
        error(
                () -> service.retry(USER, person, id, Map.of("recognitionId", next.getId())),
                "RECOGNITION_NOT_RETRYABLE");
    }

    @Test
    void concurrentManualWritesOnlyOneWins() throws Exception {
        var d = service.create(USER, person, createBody());
        String id = d.getId(), image = d.getImages().getFirst().getId();
        var ready = new CountDownLatch(4);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(4)) {
            var jobs = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < 4; i++)
                jobs.add(
                        pool.submit(
                                () -> {
                                    ready.countDown();
                                    start.await();
                                    try {
                                        service.manual(
                                                USER,
                                                person,
                                                id,
                                                image,
                                                Map.of(
                                                        "version",
                                                        "0",
                                                        "manualFeatures",
                                                        Map.of("pattern", "manual")));
                                        return true;
                                    } catch (ApiException e) {
                                        assertThat(e.getCode()).isEqualTo("VERSION_CONFLICT");
                                        return false;
                                    }
                                }));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            int success = 0;
            for (var job : jobs) if (job.get(20, TimeUnit.SECONDS)) success++;
            assertThat(success).isEqualTo(1);
        }
        assertThat(service.detail(USER, person, id).getImages().getFirst().getVersion())
                .isEqualTo("1");
    }

    @Test
    void deleteRollsBackOnMidwayFailureAndPreservesHistoricalDesignReference() {
        var d = service.create(USER, person, createBody());
        jdbc.update(
                "INSERT INTO design_group(id,user_id,client_request_id,kind,origin,shot_count,status,request_hash,config_snapshot,input_snapshot,created_at,updated_at) VALUES(?,?,'wardrobe-history','STUDIO','FREE',1,'FAILED',UNHEX(SHA2('test',256)),'{}','{}',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                FILE,
                USER);
        jdbc.update(
                "INSERT INTO file_reference(user_id,owner_id,file_id,owner_type,role,position,created_at,updated_at) VALUES(?,?,?,'DESIGN_GROUP','DRESS',1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                USER,
                FILE,
                FILE);
        doThrow(new IllegalStateException("injected"))
                .when(mapper)
                .deleteDress(USER, person, Long.valueOf(d.getId()));
        assertThatThrownBy(() -> service.delete(USER, person, d.getId(), d.getVersion()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(count("dress_image")).isEqualTo(2);
        assertThat(count("dress_recognition")).isEqualTo(1);
        reset(mapper);
        service.delete(USER, person, d.getId(), d.getVersion());
        assertThat(count("dress")).isZero();
        assertThat(count("dress_image")).isZero();
        assertThat(count("dress_recognition")).isZero();
        assertThat(count("file_reference")).isEqualTo(1);
        assertThat(count("file_asset")).isEqualTo(4);
    }

    @Test
    void mvcRejectsUnknownFieldsAndStrictTypes() throws Exception {
        var mvc =
                org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(
                                webContext)
                        .build();
        var account =
                new cc.riskswap.lookmate.common.model.dto.AccountDto(
                        Long.toString(USER), "wardrobe_test_901", null);
        for (String body :
                List.of(
                        "{}",
                        "{\"name\":12}",
                        "{\"name\":\"x\",\"ownerId\":1}",
                        "{\"name\":null}",
                        "{\"name\":\"x\",\"categoryId\":1,\"images\":[]}"))
            mvc.perform(
                            org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                    .post("/api/people/" + person + "/dresses")
                                    .requestAttr(
                                            cc.riskswap.lookmate.common.filter.AuthGuardFilter
                                                    .ACCOUNT,
                                            account)
                                    .requestAttr(
                                            cc.riskswap.lookmate.common.api.ApiErrors.REQUEST_ID,
                                            "wardrobe-http-test")
                                    .contentType("application/json")
                                    .content(body))
                    .andExpect(
                            org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                    .status()
                                    .isBadRequest());
        var d = service.create(USER, person, createBody());
        for (String body :
                List.of(
                        "{\"seasons\":[null]}",
                        "{\"seasons\":[1]}",
                        "{\"images\":null}",
                        "{\"color\":false}",
                        "{\"notes\":[]}"))
            mvc.perform(
                            org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                    .patch("/api/people/" + person + "/dresses/" + d.getId())
                                    .requestAttr(
                                            cc.riskswap.lookmate.common.filter.AuthGuardFilter
                                                    .ACCOUNT,
                                            account)
                                    .requestAttr(
                                            cc.riskswap.lookmate.common.api.ApiErrors.REQUEST_ID,
                                            "wardrobe-http-test")
                                    .contentType("application/json")
                                    .content("{\"version\":\"0\"," + body.substring(1)))
                    .andExpect(
                            org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                    .status()
                                    .isBadRequest());
    }

    @Test
    void concurrentDifferentAccountsCannotExceedGlobalAdmission() throws Exception {
        when(availability.available()).thenReturn(true);
        recognitionProperties.setPendingLimit(1);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var jobs = new ArrayList<Future<cc.riskswap.lookmate.common.model.dto.DressDto>>();
            for (long owner : new long[] {USER, OTHER})
                jobs.add(
                        pool.submit(
                                () -> {
                                    ready.countDown();
                                    start.await();
                                    return service.create(
                                            owner,
                                            owner == USER ? person : foreign,
                                            Map.of(
                                                    "name",
                                                    "capacity",
                                                    "categoryId",
                                                    service.categories().getFirst().getId(),
                                                    "images",
                                                    List.of(
                                                            Map.of(
                                                                    "fileId",
                                                                    Long.toString(
                                                                            owner == USER
                                                                                    ? FILE
                                                                                    : FILE + 4)))));
                                }));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            var results = new ArrayList<cc.riskswap.lookmate.common.model.dto.DressDto>();
            for (var job : jobs) results.add(job.get(20, TimeUnit.SECONDS));
            assertThat(results)
                    .extracting(d -> d.getRecognition().getStatus())
                    .containsExactlyInAnyOrder("PENDING", "FAILED");
            var failed =
                    results.stream()
                            .filter(d -> "FAILED".equals(d.getRecognition().getStatus()))
                            .findFirst()
                            .orElseThrow();
            assertThat(failed.getRecognition().getErrorCode())
                    .isEqualTo("RECOGNITION_CAPACITY_EXCEEDED");
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT holds_input_assets FROM dress_recognition WHERE id=?",
                                    Integer.class,
                                    failed.getRecognition().getId()))
                    .isZero();
        }
    }

    @Test
    void accountCapacityAndRetryRollbackKeepUnknownReferences() {
        when(availability.available()).thenReturn(true);
        recognitionProperties.setUserPendingLimit(1);
        var pending = service.create(USER, person, createBody());
        var failed =
                service.create(
                        USER,
                        person,
                        Map.of(
                                "name",
                                "second",
                                "categoryId",
                                pending.getCategoryId(),
                                "images",
                                List.of(Map.of("fileId", "" + (FILE + 2)))));
        assertThat(failed.getRecognition().getErrorCode())
                .isEqualTo("RECOGNITION_CAPACITY_EXCEEDED");
        String recognition = failed.getRecognition().getId();
        jdbc.update(
                "UPDATE dress_recognition SET status='UNKNOWN',holds_input_assets=1,attempt_token='retain-me' WHERE id=?",
                recognition);
        error(
                () ->
                        service.retry(
                                USER,
                                person,
                                failed.getId(),
                                Map.of("recognitionId", recognition, "confirmUnknown", true)),
                "RECOGNITION_CAPACITY_EXCEEDED");
        assertThat(count("dress_recognition")).isEqualTo(2);
        assertThat(
                        jdbc.queryForMap(
                                "SELECT status,holds_input_assets,attempt_token FROM dress_recognition WHERE id=?",
                                recognition))
                .containsEntry("status", "UNKNOWN")
                .containsEntry("holds_input_assets", 1)
                .containsEntry("attempt_token", "retain-me");
        jdbc.update(
                "UPDATE dress_recognition SET status='FAILED',holds_input_assets=0 WHERE id=?",
                pending.getRecognition().getId());
        assertThat(
                        service.retry(
                                        USER,
                                        person,
                                        failed.getId(),
                                        Map.of(
                                                "recognitionId",
                                                recognition,
                                                "confirmUnknown",
                                                true))
                                .getStatus())
                .isEqualTo("PENDING");
    }

    @Test
    void isolatesPeopleAndVersionsAndReleasesReplacedImages() {
        var d = service.create(USER, person, createBody());
        assertThat(d.getPersonId()).isEqualTo(person.toString());
        assertThat(d.getVersion()).isEqualTo("0");
        assertThat(count("file_reference")).isEqualTo(2);
        var id = d.getId();
        assertThat(service.list(USER, sibling, null, null, null).getTotal()).isZero();
        error(() -> service.detail(USER, sibling, id), "DRESS_NOT_FOUND");
        error(() -> service.detail(OTHER, person, id), "PERSON_NOT_FOUND");
        error(
                () -> service.patch(USER, sibling, id, Map.of("name", "no", "version", "0")),
                "DRESS_NOT_FOUND");
        error(() -> service.delete(USER, sibling, id, "0"), "DRESS_NOT_FOUND");
        error(() -> service.create(USER, sibling, createBody()), "FILE_NOT_FOUND");
        jdbc.update("UPDATE file_asset SET person_id=? WHERE id=?", sibling, FILE + 3);
        var body = new HashMap<>(createBody());
        body.put("images", List.of(Map.of("fileId", "" + (FILE + 3))));
        var other = service.create(USER, sibling, body);
        assertThat(service.list(USER, sibling, null, null, null).getItems())
                .extracting(i -> i.getId())
                .containsExactly(other.getId());
        assertThat(service.list(USER, person, null, null, null).getItems())
                .extracting(i -> i.getId())
                .containsExactly(id);
        error(
                () ->
                        service.patch(
                                USER,
                                person,
                                id,
                                Map.of("version", "0", "images", body.get("images"))),
                "FILE_NOT_FOUND");
        var changed =
                service.patch(
                        USER,
                        person,
                        id,
                        Map.of(
                                "version",
                                "0",
                                "images",
                                List.of(Map.of("fileId", "" + (FILE + 2)))));
        assertThat(changed.getVersion()).isEqualTo("1");
        assertThat(count("file_reference")).isEqualTo(2);
        error(
                () -> service.patch(USER, person, id, Map.of("version", "0", "name", "stale")),
                "VERSION_CONFLICT");
        error(() -> service.delete(USER, person, id, "0"), "VERSION_CONFLICT");
        service.delete(USER, person, id, "1");
        assertThat(count("file_reference")).isEqualTo(1);
        assertThat(service.detail(USER, sibling, other.getId()).getImages()).hasSize(1);
        people.archive(USER, sibling, "{\"version\":\"0\"}");
        error(() -> service.detail(USER, sibling, other.getId()), "ACTION_NOT_ALLOWED");
        error(() -> service.delete(USER, sibling, other.getId(), "0"), "ACTION_NOT_ALLOWED");
    }

    private long count(String table) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE user_id=?", Long.class, USER);
    }
}
