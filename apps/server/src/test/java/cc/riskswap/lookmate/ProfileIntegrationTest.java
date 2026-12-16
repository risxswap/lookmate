package cc.riskswap.lookmate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.param.ProfileParameters;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@EnabledIfEnvironmentVariable(named = "LOOKMATE_INTEGRATION", matches = "true")
@SpringBootTest
@org.springframework.test.context.bean.override.mockito.MockitoBean(
        types = {
            cc.riskswap.lookmate.scheduler.AssetScheduler.class,
            cc.riskswap.lookmate.scheduler.RecognitionScheduler.class,
            cc.riskswap.lookmate.scheduler.GenerationScheduler.class
        })
class ProfileIntegrationTest {
    private static final long USER = -1101, OTHER = -1102, FILE = 9007199254780000L;
    @Autowired cc.riskswap.lookmate.service.PersonPhotoService photos;
    @Autowired cc.riskswap.lookmate.service.PersonProfileService profiles;
    @Autowired cc.riskswap.lookmate.service.PersonService persons;
    @MockitoSpyBean cc.riskswap.lookmate.dao.mapper.PersonMapper people;
    private Long person;
    private Long sibling;
    private Long other;

    private Long person(Long user) {
        return Long.valueOf(
                persons.create(
                                user,
                                "{\"name\":\"我\",\"clientRequestId\":\""
                                        + UUID.randomUUID()
                                        + "\"}")
                        .getId());
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired org.springframework.web.context.WebApplicationContext webContext;
    @Autowired cc.riskswap.lookmate.service.FileService fileService;

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    cc.riskswap.lookmate.integration.storage.ObjectStorage storage;

    @BeforeEach
    void setup() {
        clean();
        for (long user : new long[] {USER, OTHER})
            jdbc.update(
                    "INSERT INTO `user`(id,username,password_hash,created_at,updated_at) VALUES(?,?,'TEST',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                    user,
                    "profile_test_" + -user);
        person = person(USER);
        sibling = person(USER);
        other = person(OTHER);
        jdbc.update("UPDATE person SET photo_consent_at=UTC_TIMESTAMP(3) WHERE id=?", sibling);
        for (int i = 0; i < 5; i++)
            jdbc.update(
                    "INSERT INTO file_asset(id,user_id,person_id,scope,bucket,storage_key,status,mime_type,size_bytes,width,height,expires_at,created_at,updated_at) VALUES(?,?,?,'PERSON_PHOTO','test',?,'TEMP','image/jpeg',100,10,10,DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 1 HOUR),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                    FILE + i,
                    i == 4 ? OTHER : USER,
                    i == 4 ? other : sibling,
                    "profile/" + i);
    }

    @AfterEach
    void clean() {
        reset(people);
        for (String table :
                List.of(
                        "person_preference",
                        "person",
                        "person_photo",
                        "file_reference",
                        "body_measurement",
                        "design_group",
                        "file_asset"))
            jdbc.update("DELETE FROM " + table + " WHERE user_id IN (?,?)", USER, OTHER);
        jdbc.update("DELETE FROM `user` WHERE id IN (?,?)", USER, OTHER);
    }

    private void error(Runnable op, String code) {
        assertThatThrownBy(op::run)
                .isInstanceOfSatisfying(
                        ApiException.class, e -> assertThat(e.getCode()).isEqualTo(code));
    }

    private Map<String, Object> body(String json) {
        return ProfileParameters.parse(json);
    }

    private long count(String table) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM "
                        + table
                        + " WHERE user_id=?"
                        + (table.equals("body_measurement") ? " AND record_kind='HISTORY'" : ""),
                Long.class,
                USER);
    }

    @Test
    void nameRequiredUnicodeAndVersionBounds() {
        var form = completeForm("0");
        form.put("displayName", "　 名称 \n");
        var profile = profiles.saveForm(USER, person, form);
        assertThat(profile.getDisplayName()).isEqualTo("名称");
        assertThat(profile.getVersion()).isEqualTo("1");
        form.put("version", "1");
        for (Object value : Arrays.asList(null, "", " ", "😀".repeat(65), 12, false)) {
            form.put("displayName", value);
            error(() -> profiles.saveForm(USER, person, form), "INVALID_ARGUMENT");
        }
        form.put("displayName", "😀".repeat(64));
        for (Object value : List.of(4, "-1", "9223372036854775808", true)) {
            form.put("version", value);
            error(() -> profiles.saveForm(USER, person, form), "INVALID_ARGUMENT");
        }
        form.put("version", "1");
        assertThat(profiles.saveForm(USER, person, form).getDisplayName())
                .isEqualTo("😀".repeat(64));
        jdbc.update("UPDATE person SET version=? WHERE id=?", Long.MAX_VALUE, person);
        error(
                () -> profiles.saveForm(USER, person, completeForm(Long.toString(Long.MAX_VALUE))),
                "VERSION_CONFLICT");
    }

    @Test
    void allMeasurementsPersistPreciselyAndHistoryIsImmutable() throws Exception {
        var input = new HashMap<String, Object>();
        input.put("version", "0");
        input.put("gender", "FEMALE");
        for (String field : ProfileParameters.MEASUREMENTS)
            input.put(field, new BigDecimal("123.45"));
        var first = profiles.createMeasurement(USER, person, input);
        for (String field : ProfileParameters.MEASUREMENTS)
            assertThat(
                            (BigDecimal)
                                    first.getMeasurement()
                                            .getClass()
                                            .getMethod(
                                                    "get"
                                                            + Character.toUpperCase(field.charAt(0))
                                                            + field.substring(1))
                                            .invoke(first.getMeasurement()))
                    .isEqualByComparingTo("123.45");
        var second =
                profiles.createMeasurement(
                        USER, person, Map.of("gender", "FEMALE", "version", "1"));
        assertThat(second.getMeasurement().getHeight()).isNull();
        assertThat(profiles.measurements(USER, person, "1", "1").getItems())
                .extracting(i -> i.getId())
                .containsExactly(second.getMeasurement().getId());
        assertThat(profiles.measurements(USER, person, "2", "1").getItems().getFirst().getCurrent())
                .isFalse();
        var switched =
                profiles.currentMeasurement(
                        USER,
                        person,
                        Map.of("version", "2", "measurementId", first.getMeasurement().getId()));
        assertThat(switched.getCurrentMeasurement().getHeight()).isEqualByComparingTo("123.45");
        profiles.deleteMeasurement(
                USER, person, second.getMeasurement().getId(), Map.of("version", "3"));
        assertThat(profiles.get(USER, person).getCurrentMeasurementId())
                .isEqualTo(switched.getCurrentMeasurementId());
        profiles.deleteMeasurement(
                USER, person, first.getMeasurement().getId(), Map.of("version", "4"));
        assertThat(profiles.get(USER, person).getCurrentMeasurement().getHeight())
                .isEqualByComparingTo("123.45");
        assertThat(count("body_measurement")).isZero();
        assertThat(profiles.measurements(USER, person, "2147483647", "100").getItems()).isEmpty();
        error(() -> profiles.measurements(USER, person, "0", "100"), "INVALID_REQUEST");
        error(() -> profiles.measurements(USER, person, "1", "101"), "INVALID_REQUEST");
    }

    @Test
    void currentEditsKeepHistoryIndependentAndRespectVersionAndRollback() {
        var first =
                profiles.saveCurrentMeasurement(
                        USER, person, Map.of("version", "0", "gender", "FEMALE", "waist", 68));
        String currentId = first.getCurrentMeasurementId();
        assertThat(profiles.measurements(USER, person, null, null).getTotal()).isZero();
        var history =
                profiles.createMeasurement(
                        USER, person, Map.of("version", "1", "gender", "FEMALE", "waist", 68));
        String historyId = history.getMeasurement().getId();
        assertThat(historyId).isNotEqualTo(currentId);
        var edited =
                profiles.saveCurrentMeasurement(
                        USER, person, Map.of("version", "2", "gender", "MALE", "waist", 69));
        assertThat(edited.getCurrentMeasurementId()).isEqualTo(currentId);
        assertThat(edited.getCurrentMeasurement().getWaist()).isEqualByComparingTo("69");
        assertThat(profiles.measurements(USER, person, null, null).getItems().getFirst().getWaist())
                .isEqualByComparingTo("68");
        error(
                () ->
                        profiles.saveCurrentMeasurement(
                                USER,
                                person,
                                Map.of("version", "2", "gender", "FEMALE", "waist", 70)),
                "VERSION_CONFLICT");
        error(
                () -> profiles.deleteMeasurement(USER, person, currentId, Map.of("version", "3")),
                "MEASUREMENT_NOT_FOUND");
        error(
                () ->
                        profiles.currentMeasurement(
                                OTHER, other, Map.of("version", "0", "measurementId", currentId)),
                "MEASUREMENT_NOT_FOUND");
        doReturn(0).when(people).update(any());
        error(
                () ->
                        profiles.saveCurrentMeasurement(
                                USER,
                                person,
                                Map.of("version", "3", "gender", "FEMALE", "waist", 70)),
                "VERSION_CONFLICT");
        assertThat(profiles.get(USER, person).getCurrentMeasurement().getWaist())
                .isEqualByComparingTo("69");
        assertThat(profiles.get(USER, person).getGender()).isEqualTo("MALE");
        reset(people);
        profiles.currentMeasurement(
                USER, person, Map.of("version", "3", "measurementId", historyId));
        profiles.saveCurrentMeasurement(
                USER, person, Map.of("version", "4", "gender", "FEMALE", "waist", 71));
        assertThat(profiles.measurements(USER, person, null, null).getItems().getFirst().getWaist())
                .isEqualByComparingTo("68");
        profiles.currentMeasurement(
                USER, person, body("{\"version\":\"5\",\"measurementId\":null}"));
        assertThat(profiles.get(USER, person).getCurrentMeasurement()).isNull();
        assertThat(profiles.measurements(USER, person, null, null).getTotal()).isEqualTo(1);
        profiles.saveCurrentMeasurement(USER, person, Map.of("version", "6", "gender", "FEMALE"));
        assertThat(profiles.get(USER, person).getCurrentMeasurement().getWaist()).isNull();
        assertThat(profiles.measurements(USER, person, null, null).getTotal()).isEqualTo(1);
        profiles.deleteMeasurement(USER, person, historyId, Map.of("version", "7"));
        assertThat(profiles.get(USER, person).getCurrentMeasurement()).isNotNull();
    }

    @Test
    void strictMeasurementValuesAndCrossAccountAccess() {
        for (Object value :
                List.of(
                        "12",
                        false,
                        new BigDecimal("0"),
                        new BigDecimal("-1"),
                        new BigDecimal("10000"),
                        new BigDecimal("1.001")))
            error(
                    () ->
                            profiles.createMeasurement(
                                    USER,
                                    person,
                                    Map.of("gender", "FEMALE", "version", "0", "height", value)),
                    "VALIDATION_ERROR");
        var result =
                profiles.createMeasurement(
                        USER,
                        person,
                        body(
                                "{\"gender\":\"MALE\",\"version\":\"0\",\"height\":9999.99,\"weight\":0.01}"));
        assertThat(result.getMeasurement().getHeight()).isEqualByComparingTo("9999.99");
        String id = result.getMeasurement().getId();
        error(
                () ->
                        profiles.currentMeasurement(
                                OTHER, other, Map.of("version", "0", "measurementId", id)),
                "MEASUREMENT_NOT_FOUND");
        error(
                () -> profiles.deleteMeasurement(OTHER, other, id, Map.of("version", "0")),
                "MEASUREMENT_NOT_FOUND");
        assertThat(profiles.measurements(OTHER, other, null, null).getItems()).isEmpty();
        error(
                () -> profiles.currentMeasurement(USER, person, Map.of("version", "1")),
                "VALIDATION_ERROR");
        profiles.currentMeasurement(
                USER, person, body("{\"version\":\"1\",\"measurementId\":null}"));
        assertThat(profiles.get(USER, person).getCurrentMeasurementId()).isNull();
        assertThat(count("body_measurement")).isEqualTo(1);
    }

    @Test
    void personalAttributesAndPreferencesRoundTrip() {
        assertThat(profiles.get(USER, person).getPreferences()).isNull();
        persons.patch(
                USER,
                person,
                """
            {"version":"0","gender":"MALE","birthDate":"2000-02-29"}
            """);
        assertThat(profiles.get(USER, person).getBirthDate()).isEqualTo("2000-02-29");
        var form = completeForm("1");
        form.put("birthDate", "2000-02-29");
        var preferences = formGroup(form, "preferences");
        preferences.put("interests", List.of(Map.of("type", "CUSTOM", "text", " 徒步 ")));
        preferences.put("preferredColors", List.of(Map.of("type", "PRESET", "code", "BLUE")));
        preferences.put("outfitNote", "hello");
        var pref = profiles.saveForm(USER, person, form);
        assertThat(pref.getPreferences()).hasSize(13).containsEntry("outfitNote", "hello");
        assertThat(pref.getGender()).isEqualTo("MALE");
        assertThat(pref.getBirthDate()).isEqualTo("2000-02-29");
        form.put("version", "2");
        preferences.put("avoidedColors", List.of(Map.of("type", "CUSTOM", "text", "蓝")));
        error(() -> profiles.saveForm(USER, person, form), "VALIDATION_ERROR");
        assertThat(profiles.get(USER, person).getVersion()).isEqualTo("2");
        preferences.put("avoidedColors", List.of());
        preferences.put("interests", null);
        preferences.put("outfitNote", null);
        var cleared = profiles.saveForm(USER, person, form);
        assertThat(cleared.getPreferences())
                .containsEntry("interests", List.of())
                .containsEntry("outfitNote", null);
        assertThat((List<?>) cleared.getPreferences().get("preferredColors")).hasSize(1);
        assertThat(count("person_preference")).isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT interests IS NULL FROM person_preference WHERE user_id=? AND person_id=?",
                                Boolean.class,
                                USER,
                                person))
                .isTrue();
        assertThat(profiles.get(OTHER, other).getPreferences()).isNull();
        persons.patch(
                USER,
                person,
                """
          {"version":"3","gender":null,"birthDate":null}
          """);
        var basic = profiles.get(USER, person);
        assertThat(basic.getGender()).isNull();
        assertThat(basic.getBirthDate()).isNull();
    }

    @Test
    void emptyFirstPreferenceSaveAndLateRollback() {
        var form = completeForm("0");
        var prefs = formGroup(form, "preferences");
        prefs.put("fits", null);
        prefs.put("outfitNote", null);
        doReturn(0).when(people).update(any());
        error(() -> profiles.saveForm(USER, person, form), "VERSION_CONFLICT");
        assertThat(count("person_preference")).isZero();
        assertThat(profiles.get(USER, person).getVersion()).isEqualTo("0");
        reset(people);
        var first = profiles.saveForm(USER, person, form);
        assertThat(first.getPreferences()).hasSize(13).containsEntry("fits", List.of());
        assertThat(first.getVersion()).isEqualTo("1");
        form.put("version", "1");
        prefs.put("fits", List.of("SLIM"));
        doReturn(0).when(people).update(any());
        error(() -> profiles.saveForm(USER, person, form), "VERSION_CONFLICT");
        assertThat(profiles.get(USER, person).getPreferences()).containsEntry("fits", List.of());
    }

    @Test
    void measurementGenderAndLostResponseRetryAreAtomic() {
        error(
                () -> profiles.createMeasurement(USER, person, Map.of("version", "0")),
                "VALIDATION_ERROR");
        doReturn(0).when(people).update(any());
        error(
                () ->
                        profiles.createMeasurement(
                                USER, person, Map.of("version", "0", "gender", "MALE")),
                "VERSION_CONFLICT");
        assertThat(profiles.get(USER, person).getGender()).isNull();
        assertThat(count("body_measurement")).isZero();
        reset(people);
        var request = Map.<String, Object>of("version", "0", "gender", "FEMALE", "height", 160);
        profiles.createMeasurement(USER, person, request);
        error(() -> profiles.createMeasurement(USER, person, request), "VERSION_CONFLICT");
        assertThat(count("body_measurement")).isEqualTo(1);
        assertThat(profiles.get(USER, person).getGender()).isEqualTo("FEMALE");
        profiles.createMeasurement(
                USER, person, Map.of("version", "1", "gender", "FEMALE", "height", 160));
        assertThat(count("body_measurement")).isEqualTo(2);
    }

    @Test
    void concurrentFirstPreferenceSaveCreatesOneRow() throws Exception {
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var jobs = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < 2; i++)
                jobs.add(
                        pool.submit(
                                () -> {
                                    ready.countDown();
                                    start.await();
                                    try {
                                        var form = completeForm("0");
                                        formGroup(form, "preferences")
                                                .put("fits", List.of("REGULAR"));
                                        profiles.saveForm(USER, person, form);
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
        assertThat(count("person_preference")).isEqualTo(1);
        assertThat(profiles.get(USER, person).getVersion()).isEqualTo("1");
    }

    private Long addPortrait(long fileId, int version) {
        var result =
                photos.save(
                        USER,
                        sibling,
                        """
                {"fileId":"%d","angle":"PORTRAIT","position":1,"version":"%d"}
                """
                                .formatted(fileId, version));
        var saved = result.getPhotos().getFirst();
        assertThat(saved.getFileId()).isEqualTo(Long.toString(fileId));
        return Long.valueOf(saved.getId());
    }

    @Test
    void personPhotoValidatesFileStateAndOwnership() {
        var portrait = addPortrait(FILE, 0);
        assertThat(jdbc.queryForMap("SELECT status,expires_at FROM file_asset WHERE id=?", FILE))
                .containsEntry("status", "READY")
                .containsEntry("expires_at", null);
        assertThat(photos.list(USER, person).getPhotos()).isEmpty();
        error(() -> photos.delete(OTHER, other, portrait, 0L), "PERSON_PHOTO_NOT_FOUND");
        photos.delete(USER, sibling, portrait, 1L);
        assertThat(photos.list(USER, sibling).getPhotos()).isEmpty();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT cleanup_after IS NOT NULL FROM file_asset WHERE id=?",
                                Boolean.class,
                                FILE))
                .isTrue();
        error(() -> addPortrait(FILE, 2), "FILE_NOT_USABLE");
        error(() -> addPortrait(FILE + 4, 2), "FILE_NOT_FOUND");
        jdbc.update(
                "UPDATE file_asset SET expires_at=DATE_SUB(UTC_TIMESTAMP(3),INTERVAL 1 SECOND) WHERE id=?",
                FILE + 2);
        error(() -> addPortrait(FILE + 2, 2), "FILE_NOT_USABLE");
        jdbc.update("UPDATE file_asset SET size_bytes=0 WHERE id=?", FILE + 3);
        error(() -> addPortrait(FILE + 3, 2), "FILE_NOT_USABLE");
        assertThat(count("person_photo")).isZero();
        assertThat(count("file_reference")).isZero();
    }

    @Test
    void savesRawPhotoWithUnknownDimensions() {
        jdbc.update("UPDATE file_asset SET width=NULL,height=NULL WHERE id=?", FILE);
        addPortrait(FILE, 0);
        assertThat(photos.list(USER, sibling).getPhotos()).hasSize(1);
        assertThat(
                        jdbc.queryForMap(
                                "SELECT status,width,height,expires_at FROM file_asset WHERE id=?",
                                FILE))
                .containsEntry("status", "READY")
                .containsEntry("width", null)
                .containsEntry("height", null)
                .containsEntry("expires_at", null);
    }

    @Test
    void lateFailureRollsBackMeasurementAndPhotoDeletePreservesSnapshots() {
        doReturn(0).when(people).update(any());
        error(
                () ->
                        profiles.createMeasurement(
                                USER,
                                person,
                                Map.of("gender", "FEMALE", "version", "0", "height", 180)),
                "VERSION_CONFLICT");
        assertThat(count("body_measurement")).isZero();
        assertThat(profiles.get(USER, person).getVersion()).isEqualTo("0");
        reset(people);
        var photo = addPortrait(FILE, 0);
        jdbc.update(
                "INSERT INTO design_group(id,user_id,client_request_id,kind,origin,shot_count,status,request_hash,config_snapshot,input_snapshot,created_at,updated_at) VALUES(?,?,'profile-history','STUDIO','FREE',1,'FAILED',UNHEX(SHA2('test',256)),'{}','{\"height\":180}',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                FILE,
                USER);
        jdbc.update(
                "INSERT INTO file_reference(user_id,owner_id,file_id,owner_type,role,position,created_at,updated_at) VALUES(?,?,?,'DESIGN_GROUP','PERSON_PHOTO',1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                USER,
                FILE,
                FILE);
        doReturn(0).when(people).bumpVersion(USER, sibling, 1L);
        error(() -> photos.delete(USER, sibling, photo, 1L), "VERSION_CONFLICT");
        assertThat(count("person_photo")).isEqualTo(1);
        assertThat(count("file_reference")).isEqualTo(2);
        reset(people);
        photos.delete(USER, sibling, photo, 1L);
        assertThat(count("person_photo")).isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT cleanup_after IS NULL FROM file_asset WHERE id=?",
                                Boolean.class,
                                FILE))
                .isTrue();
        assertThat(count("file_reference")).isEqualTo(1);
        var historical =
                profiles.createMeasurement(
                        USER, person, Map.of("gender", "FEMALE", "version", "0", "height", 180));
        var newest =
                profiles.createMeasurement(
                        USER, person, Map.of("gender", "FEMALE", "version", "1", "height", 181));
        profiles.currentMeasurement(
                USER,
                person,
                Map.of("version", "2", "measurementId", historical.getMeasurement().getId()));
        profiles.deleteMeasurement(
                USER, person, historical.getMeasurement().getId(), Map.of("version", "3"));
        assertThat(profiles.get(USER, person).getCurrentMeasurement().getHeight())
                .isEqualByComparingTo("180");
        profiles.saveCurrentMeasurement(
                USER, person, Map.of("version", "4", "gender", "FEMALE", "height", 182));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT JSON_EXTRACT(input_snapshot,'$.height') FROM design_group WHERE id=?",
                                String.class,
                                FILE))
                .isEqualTo("180");
    }

    @Test
    void cleanupKeepsOtherPhotosAndHistoricalAssets() throws Exception {
        when(storage.available()).thenReturn(true);
        var portrait = addPortrait(FILE, 0);
        jdbc.update("UPDATE file_asset SET cleanup_after=UTC_TIMESTAMP(3) WHERE id=?", FILE);
        fileService.cleanup();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT status FROM file_asset WHERE id=?", String.class, FILE))
                .isEqualTo("READY");
        verify(storage, never()).delete(any(), any());
        jdbc.update(
                "INSERT INTO design_group(id,user_id,client_request_id,kind,origin,shot_count,status,request_hash,config_snapshot,input_snapshot,created_at,updated_at) VALUES(?,?,'profile-cleanup','STUDIO','FREE',1,'FAILED',UNHEX(SHA2('test',256)),'{}','{}',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                FILE,
                USER);
        jdbc.update(
                "INSERT INTO file_reference(user_id,owner_id,file_id,owner_type,role,position,created_at,updated_at) VALUES(?,?,?,'DESIGN_GROUP','PERSON_PHOTO',1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                USER,
                FILE,
                FILE);
        photos.delete(USER, sibling, portrait, 1L);
        fileService.cleanup();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT status FROM file_asset WHERE id=?", String.class, FILE))
                .isEqualTo("READY");
        verify(storage, never()).delete(any(), any());
        jdbc.update("DELETE FROM file_reference WHERE user_id=?", USER);
        // Simulate the last task reference removal scheduling its now-unreferenced file.
        jdbc.update("UPDATE file_asset SET cleanup_after=UTC_TIMESTAMP(3) WHERE id=?", FILE);
        fileService.cleanup();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM file_asset WHERE id=?", Long.class, FILE))
                .isZero();
    }

    @Test
    void concurrentVersionsOnlyOneCommits() throws Exception {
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
                                        profiles.createMeasurement(
                                                USER,
                                                person,
                                                Map.of(
                                                        "gender", "FEMALE", "version", "0",
                                                        "height", 180));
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
        assertThat(count("body_measurement")).isEqualTo(1);
        assertThat(profiles.get(USER, person).getVersion()).isEqualTo("1");
    }

    @Test
    void httpExactDecimalTypesAndJsonShape() throws Exception {
        var mvc =
                org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(
                                webContext)
                        .build();
        var account =
                new cc.riskswap.lookmate.common.model.dto.AccountDto(
                        Long.toString(USER), "profile_test_1101", null);
        for (String raw :
                List.of(
                        "[]",
                        "null",
                        "true",
                        "{} {}",
                        "{\"version\":0}",
                        "{\"version\":\"0\",\"height\":170,\"height\":171}",
                        "{\"version\":\"0\",\"height\":true}",
                        "{\"version\":\"0\",\"height\":\"1\"}",
                        "{\"version\":\"0\",\"height\":1.00000000000000001}",
                        "{\"version\":\"0\",\"height\":9999.990000000000001}",
                        "{\"version\":\"0\",\"extra\":null}"))
            mvc.perform(
                            post("/api/people/" + person + "/measurements")
                                    .requestAttr(
                                            cc.riskswap.lookmate.common.filter.AuthGuardFilter
                                                    .ACCOUNT,
                                            account)
                                    .contentType("application/json")
                                    .content(
                                            raw.startsWith("{\"version\":\"0\"")
                                                    ? raw.replace(
                                                            "{\"version\":",
                                                            "{\"gender\":\"FEMALE\",\"version\":")
                                                    : raw))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(
                        post("/api/people/" + person + "/measurements")
                                .requestAttr(
                                        cc.riskswap.lookmate.common.filter.AuthGuardFilter.ACCOUNT,
                                        account)
                                .contentType("application/json")
                                .content(
                                        "{\"gender\":\"FEMALE\",\"version\":\"0\",\"height\":170.12}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profile.version").value("1"))
                .andExpect(jsonPath("$.data.measurement.height").value(170.12));
        mvc.perform(
                        patch("/api/people/" + person + "/current-measurement")
                                .requestAttr(
                                        cc.riskswap.lookmate.common.filter.AuthGuardFilter.ACCOUNT,
                                        account)
                                .contentType("application/json")
                                .content(
                                        "{\"gender\":\"FEMALE\",\"version\":\"1\",\"height\":171.25}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value("2"))
                .andExpect(jsonPath("$.data.currentMeasurement.height").value(171.25));
        mvc.perform(
                        patch("/api/people/" + person + "/current-measurement")
                                .requestAttr(
                                        cc.riskswap.lookmate.common.filter.AuthGuardFilter.ACCOUNT,
                                        account)
                                .contentType("application/json")
                                .content(
                                        "{\"gender\":\"FEMALE\",\"version\":\"2\",\"recordKind\":\"HISTORY\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        assertThat(profiles.measurements(USER, person, null, null).getTotal()).isEqualTo(1);
        assertThat(
                        profiles.measurements(USER, person, null, null)
                                .getItems()
                                .getFirst()
                                .getHeight())
                .isEqualByComparingTo("170.12");
    }

    private Map<String, Object> completeForm(String version) {
        var form = new LinkedHashMap<String, Object>();
        form.put("version", version);
        form.put("displayName", "整页资料");
        form.put("gender", "MALE");
        form.put("birthDate", "1995-03-12");
        var sizes = new LinkedHashMap<String, Object>();
        for (String field : ProfileParameters.MEASUREMENTS) sizes.put(field, null);
        sizes.put("height", new BigDecimal("172.35"));
        form.put("measurements", sizes);
        var prefs = new LinkedHashMap<String, Object>();
        for (String field : cc.riskswap.lookmate.common.model.param.PreferenceParameters.ARRAYS)
            prefs.put(field, List.of());
        for (String field : cc.riskswap.lookmate.common.model.param.PreferenceParameters.TEXTS)
            prefs.put(field, null);
        prefs.put("outfitNote", "方便走动");
        form.put("preferences", prefs);
        return form;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> formGroup(Map<String, Object> form, String key) {
        return (Map<String, Object>) form.get(key);
    }

    @Test
    void fullFormSavesAndClearsTogetherWithoutHistory() {
        var saved = profiles.saveForm(USER, person, completeForm("0"));
        assertThat(saved.getVersion()).isEqualTo("1");
        assertThat(saved.getDisplayName()).isEqualTo("整页资料");
        assertThat(saved.getGender()).isEqualTo("MALE");
        assertThat(saved.getBirthDate()).isEqualTo("1995-03-12");
        assertThat(saved.getCurrentMeasurement().getHeight()).isEqualByComparingTo("172.35");
        assertThat(saved.getPreferences()).containsEntry("outfitNote", "方便走动");
        assertThat(count("body_measurement")).isZero();
        assertThat(profiles.get(OTHER, other).getVersion()).isEqualTo("0");
        assertThat(profiles.get(OTHER, other).getCurrentMeasurement()).isNull();
        var clear = completeForm("1");
        clear.put("displayName", null);
        error(() -> profiles.saveForm(USER, person, clear), "INVALID_ARGUMENT");
        clear.put("displayName", "我");
        clear.put("gender", null);
        clear.put("birthDate", null);
        formGroup(clear, "measurements").replaceAll((key, value) -> null);
        formGroup(clear, "preferences").put("outfitNote", null);
        var cleared = profiles.saveForm(USER, person, clear);
        assertThat(cleared.getVersion()).isEqualTo("2");
        assertThat(cleared.getDisplayName()).isEqualTo("我");
        assertThat(cleared.getGender()).isNull();
        assertThat(profiles.get(USER, person).getGender()).isNull();
        assertThat(cleared.getBirthDate()).isNull();
        assertThat(cleared.getCurrentMeasurement().getId())
                .isEqualTo(saved.getCurrentMeasurement().getId());
        assertThat(cleared.getCurrentMeasurement().getHeight()).isNull();
        assertThat(cleared.getPreferences()).containsEntry("outfitNote", null);
        var missingGender = body("{\"version\":\"2\",\"gender\":null,\"height\":170}");
        error(() -> profiles.createMeasurement(USER, person, missingGender), "VALIDATION_ERROR");
        error(
                () -> profiles.saveCurrentMeasurement(USER, person, missingGender),
                "VALIDATION_ERROR");
        assertThat(profiles.get(USER, person).getVersion()).isEqualTo("2");
        assertThat(count("body_measurement")).isZero();
    }

    @Test
    void fullFormRejectsMissingUnknownAndInvalidFieldsBeforeWriting() {
        for (String field : completeForm("0").keySet()) {
            var missing = completeForm("0");
            missing.remove(field);
            error(() -> profiles.saveForm(USER, person, missing), "VALIDATION_ERROR");
        }
        for (String group : List.of("measurements", "preferences")) {
            for (String field : formGroup(completeForm("0"), group).keySet()) {
                var missing = completeForm("0");
                formGroup(missing, group).remove(field);
                error(() -> profiles.saveForm(USER, person, missing), "VALIDATION_ERROR");
            }
            for (String extra : List.of("version", "userId", "unknown")) {
                var unknown = completeForm("0");
                formGroup(unknown, group).put(extra, "0");
                error(() -> profiles.saveForm(USER, person, unknown), "VALIDATION_ERROR");
            }
            var nullGroup = completeForm("0");
            nullGroup.put(group, null);
            error(() -> profiles.saveForm(USER, person, nullGroup), "VALIDATION_ERROR");
        }
        var unknown = completeForm("0");
        unknown.put("userId", Long.toString(OTHER));
        error(() -> profiles.saveForm(USER, person, unknown), "VALIDATION_ERROR");
        var badGender = completeForm("0");
        badGender.put("gender", "UNKNOWN");
        error(() -> profiles.saveForm(USER, person, badGender), "VALIDATION_ERROR");
        var badNumber = completeForm("0");
        formGroup(badNumber, "measurements").put("height", "172.35");
        error(() -> profiles.saveForm(USER, person, badNumber), "VALIDATION_ERROR");
        var badPreferences = completeForm("0");
        var color = List.of(Map.of("type", "PRESET", "code", "BLACK"));
        formGroup(badPreferences, "preferences").put("preferredColors", color);
        formGroup(badPreferences, "preferences").put("avoidedColors", color);
        error(() -> profiles.saveForm(USER, person, badPreferences), "VALIDATION_ERROR");
        assertThat(profiles.get(USER, person).getVersion()).isEqualTo("0");
        assertThat(profiles.get(USER, person).getDisplayName()).isEqualTo("我");
        assertThat(profiles.get(USER, person).getCurrentMeasurement()).isNull();
        assertThat(profiles.get(USER, person).getPreferences()).isNull();
    }

    @Test
    void fullFormVersionConflictDoesNotPartiallySave() {
        persons.patch(USER, person, "{\"version\":\"0\",\"name\":\"其他窗口\"}");
        error(() -> profiles.saveForm(USER, person, completeForm("0")), "VERSION_CONFLICT");
        assertThat(profiles.get(USER, person).getVersion()).isEqualTo("1");
        assertThat(profiles.get(USER, person).getDisplayName()).isEqualTo("其他窗口");
        assertThat(profiles.get(USER, person).getCurrentMeasurement()).isNull();
        assertThat(profiles.get(USER, person).getPreferences()).isNull();
        error(() -> profiles.saveForm(-999999L, person, completeForm("0")), "UNAUTHORIZED");
    }

    @Test
    void fullFormRollsBackInsertedAndUpdatedRowsWhenLastWriteFails() {
        doThrow(new IllegalStateException("injected final write failure"))
                .when(people)
                .update(any());
        assertThatThrownBy(() -> profiles.saveForm(USER, person, completeForm("0")))
                .isInstanceOf(IllegalStateException.class);
        assertThat(profiles.get(USER, person).getVersion()).isEqualTo("0");
        assertThat(profiles.get(USER, person).getDisplayName()).isEqualTo("我");
        assertThat(profiles.get(USER, person).getCurrentMeasurement()).isNull();
        assertThat(profiles.get(USER, person).getPreferences()).isNull();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM body_measurement WHERE user_id=?",
                                Long.class,
                                USER))
                .isZero();
        reset(people);
        profiles.saveForm(USER, person, completeForm("0"));
        var changed = completeForm("1");
        changed.put("displayName", "不能保存");
        formGroup(changed, "measurements").put("height", 180);
        formGroup(changed, "preferences").put("outfitNote", "不能保存");
        doReturn(0).when(people).update(any());
        error(() -> profiles.saveForm(USER, person, changed), "VERSION_CONFLICT");
        var original = profiles.get(USER, person);
        assertThat(original.getVersion()).isEqualTo("1");
        assertThat(original.getDisplayName()).isEqualTo("整页资料");
        assertThat(original.getCurrentMeasurement().getHeight()).isEqualByComparingTo("172.35");
        assertThat(original.getPreferences()).containsEntry("outfitNote", "方便走动");
    }

    @Test
    void fullFormHttpReturnsCompleteProfileAndRejectsReplay() throws Exception {
        var mvc =
                org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(
                                webContext)
                        .build();
        var account =
                new cc.riskswap.lookmate.common.model.dto.AccountDto(
                        Long.toString(USER), "profile_test_1101", null);
        var form = completeForm("0");
        form.put("gender", "MALE");
        formGroup(form, "preferences").put("restrictions", List.of("NO_SHORTS", "NO_BANGS"));
        String payload = new tools.jackson.databind.json.JsonMapper().writeValueAsString(form);
        mvc.perform(
                        put("/api/people/" + person + "/profile/form")
                                .requestAttr(
                                        cc.riskswap.lookmate.common.filter.AuthGuardFilter.ACCOUNT,
                                        account)
                                .contentType("application/json")
                                .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(person.toString()))
                .andExpect(jsonPath("$.data.version").value("1"))
                .andExpect(jsonPath("$.data.displayName").value("整页资料"))
                .andExpect(jsonPath("$.data.currentMeasurement.height").value(172.35))
                .andExpect(jsonPath("$.data.preferences.restrictions[0]").value("NO_SHORTS"))
                .andExpect(jsonPath("$.data.preferences.restrictions[1]").value("NO_BANGS"))
                .andExpect(jsonPath("$.data.preferences.outfitNote").value("方便走动"));
        mvc.perform(
                        put("/api/people/" + person + "/profile/form")
                                .requestAttr(
                                        cc.riskswap.lookmate.common.filter.AuthGuardFilter.ACCOUNT,
                                        account)
                                .contentType("application/json")
                                .content(payload))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        var securedMvc =
                org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(
                                webContext)
                        .addFilters(
                                webContext.getBean(
                                        cc.riskswap.lookmate.common.filter.RequestBoundaryFilter
                                                .class),
                                webContext.getBean(
                                        "springSecurityFilterChain", jakarta.servlet.Filter.class))
                        .build();
        securedMvc
                .perform(
                        put("/api/people/" + person + "/profile/form")
                                .servletPath("/api/people/" + person + "/profile/form")
                                .contentType("application/json")
                                .content(payload))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void sameNamePeopleKeepPrivateVersionsSizesAndPreferences() {
        var saved = profiles.saveForm(USER, person, completeForm("0"));
        assertThat(saved.getId()).isEqualTo(person.toString());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT display_name FROM `user` WHERE id=?", String.class, USER))
                .isNull();
        assertThat(profiles.get(USER, sibling).getDisplayName()).isEqualTo("我");
        assertThat(profiles.get(USER, sibling).getVersion()).isEqualTo("0");
        assertThat(profiles.get(USER, sibling).getCurrentMeasurement()).isNull();
        assertThat(profiles.get(USER, sibling).getPreferences()).isNull();

        var snapshot =
                profiles.createMeasurement(
                        USER, person, Map.of("version", "1", "gender", "FEMALE", "height", 169));
        var id = snapshot.getMeasurement().getId();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT person_id FROM body_measurement WHERE id=?",
                                Long.class,
                                Long.parseLong(id)))
                .isEqualTo(person);
        assertThat(profiles.measurements(USER, sibling, null, null).getTotal()).isZero();
        error(
                () ->
                        profiles.currentMeasurement(
                                USER, sibling, Map.of("version", "0", "measurementId", id)),
                "MEASUREMENT_NOT_FOUND");
        error(
                () -> profiles.deleteMeasurement(USER, sibling, id, Map.of("version", "0")),
                "MEASUREMENT_NOT_FOUND");
        error(() -> profiles.get(OTHER, person), "PERSON_NOT_FOUND");
        error(() -> profiles.saveForm(OTHER, person, completeForm("2")), "PERSON_NOT_FOUND");
        error(() -> profiles.measurements(OTHER, person, null, null), "PERSON_NOT_FOUND");
        var siblingForm = completeForm("0");
        formGroup(siblingForm, "preferences").put("outfitNote", "另一人");
        profiles.saveForm(USER, sibling, siblingForm);
        profiles.currentMeasurement(
                USER, sibling, body("{\"version\":\"1\",\"measurementId\":null}"));
        var first = profiles.get(USER, person);
        assertThat(first.getCurrentMeasurement().getHeight()).isEqualByComparingTo("169");
        assertThat(first.getPreferences()).containsEntry("outfitNote", "方便走动");
        assertThat(profiles.measurements(USER, person, null, null).getTotal()).isEqualTo(1);
        persons.archive(USER, person, "{\"version\":\"2\"}");
        error(() -> profiles.saveForm(USER, person, completeForm("3")), "ACTION_NOT_ALLOWED");
        error(
                () -> profiles.deleteMeasurement(USER, person, id, Map.of("version", "3")),
                "ACTION_NOT_ALLOWED");
        persons.restore(USER, person, "{\"version\":\"3\"}");
        assertThat(profiles.get(USER, person).getCurrentMeasurement().getHeight())
                .isEqualByComparingTo("169");
    }

    @Test
    void partialCurrentPatchPreservesOmittedValuesAndClearsOnlyExplicitNulls() {
        var all = new HashMap<String, Object>();
        all.put("version", "0");
        all.put("gender", "MALE");
        for (var field : ProfileParameters.MEASUREMENTS) all.put(field, 111);
        profiles.createMeasurement(USER, person, all);
        var result =
                profiles.saveCurrentMeasurement(
                        USER,
                        person,
                        body(
                                """
                {"version":"1","gender":"MALE","waist":75,"rightFootWidth":null}
                """));
        var current = result.getCurrentMeasurement();
        assertThat(result.getVersion()).isEqualTo("2");
        assertThat(current.getHeight()).isEqualByComparingTo("111");
        assertThat(current.getLeftFootWidth()).isEqualByComparingTo("111");
        assertThat(current.getWaist()).isEqualByComparingTo("75");
        assertThat(current.getRightFootWidth()).isNull();
        var old = profiles.measurements(USER, person, null, null).getItems().getFirst();
        assertThat(old.getRightFootWidth()).isEqualByComparingTo("111");
        assertThat(old.getWaist()).isEqualByComparingTo("111");
    }
}
