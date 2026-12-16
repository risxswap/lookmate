package cc.riskswap.lookmate;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cc.riskswap.lookmate.common.advice.ApiExceptionHandler;
import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.filter.AuthGuardFilter;
import cc.riskswap.lookmate.common.model.dto.AccountDto;
import cc.riskswap.lookmate.controller.PersonPhotoController;
import cc.riskswap.lookmate.dao.mapper.FileMapper;
import cc.riskswap.lookmate.service.PersonPhotoService;
import cc.riskswap.lookmate.service.PersonService;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@SpringBootTest
@EnabledIfEnvironmentVariable(named = "LOOKMATE_INTEGRATION", matches = "true")
class PersonPhotoIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired PersonService people;
    @Autowired PersonPhotoService photos;
    @Autowired PersonPhotoController controller;
    @Autowired FileMapper files;
    private Long user;
    private Long me;
    private Long other;
    private static final String SCOPE = "PERSON_PHOTO";

    @BeforeEach
    void setup() {
        String name = "p6_" + UUID.randomUUID().toString().substring(0, 16);
        jdbc.update(
                "INSERT INTO `user`(username,created_at,updated_at) VALUES (?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                name);
        user = jdbc.queryForObject("SELECT id FROM `user` WHERE username=?", Long.class, name);
        DefaultPersonFixture.create(jdbc, user);
        me =
                jdbc.queryForObject(
                        "SELECT default_person_id FROM `user` WHERE id=?", Long.class, user);
        other =
                Long.valueOf(
                        people.create(
                                        user,
                                        """
                {"name":"我","clientRequestId":"%s"}
                """
                                                .formatted(UUID.randomUUID()))
                                .getId());
    }

    @AfterEach
    void cleanup() {
        jdbc.update("DELETE FROM file_reference WHERE user_id=?", user);
        jdbc.update("DELETE FROM person_photo WHERE user_id=?", user);
        jdbc.update("DELETE FROM file_asset WHERE user_id=?", user);
        jdbc.update("DELETE FROM person WHERE user_id=?", user);
        jdbc.update("DELETE FROM `user` WHERE id=?", user);
    }

    private Long asset(Long personId, String scope) {
        String key = UUID.randomUUID().toString();
        jdbc.update(
                """
                INSERT INTO file_asset(user_id,person_id,scope,bucket,storage_key,mime_type,size_bytes,status,expires_at,created_at,updated_at)
                VALUES(?,?,?,'local',?,'image/jpeg',12,'TEMP',UTC_TIMESTAMP(3)+INTERVAL 1 HOUR,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """,
                user,
                personId,
                scope,
                key);
        return jdbc.queryForObject(
                "SELECT id FROM file_asset WHERE bucket='local' AND storage_key=?",
                Long.class,
                key);
    }

    private static String body(Long file, int version, String angle, int position, Long previous) {
        return """
                {"fileId":"%d","version":"%d","angle":"%s","position":%d%s}
                """
                .formatted(
                        file,
                        version,
                        angle,
                        position,
                        previous == null ? "" : ",\"replacePhotoId\":\"" + previous + "\"");
    }

    private void consent(Long personId) {
        people.consent(user, personId, "{\"version\":\"0\",\"accepted\":true}");
    }

    private static void rejects(int status, Runnable work) {
        assertThatExceptionOfType(ApiException.class)
                .isThrownBy(work::run)
                .extracting(ApiException::getStatus)
                .isEqualTo(status);
    }

    @Test
    void consentOwnershipAndVersionAreCheckedEvenWhenNamesMatch() {
        var file = asset(me, SCOPE);
        consent(other);
        rejects(409, () -> photos.save(user, me, body(file, 0, "PORTRAIT", 1, null)));
        assertThat(photos.list(user, me).getPhotoConsentAt()).isNull();
        consent(me);
        rejects(404, () -> photos.list(user + 1, me));
        rejects(404, () -> photos.save(user, other, body(file, 1, "PORTRAIT", 1, null)));
        rejects(409, () -> photos.save(user, me, body(file, 0, "PORTRAIT", 1, null)));
        var saved = photos.save(user, me, body(file, 1, "PORTRAIT", 1, null));
        assertThat(saved.getVersion()).isEqualTo("2");
        assertThat(files.find(user, file).getStatus()).isEqualTo("READY");
        assertThat(photos.list(user, other).getPhotos()).isEmpty();
        var id = Long.valueOf(saved.getPhotos().getFirst().getId());
        rejects(404, () -> photos.delete(user, other, id, 1L));
        rejects(404, () -> photos.save(user, other, body(file, 1, "PORTRAIT", 1, id)));
        rejects(409, () -> photos.delete(user, me, id, 1L));
        people.archive(user, other, "{\"version\":\"1\"}");
        rejects(409, () -> photos.list(user, other));
        rejects(409, () -> photos.save(user, other, body(file, 2, "PORTRAIT", 1, null)));
    }

    @Test
    void replacementIsAtomicAndOnlyTheLastReferenceSchedulesCleanup() {
        consent(me);
        var next = asset(me, SCOPE);
        var first = asset(me, SCOPE);
        var wrong = asset(me, "DRESS");
        var original = photos.save(user, me, body(first, 1, "LEFT_FACE", 1, null));
        var id = Long.valueOf(original.getPhotos().getFirst().getId());
        rejects(409, () -> photos.save(user, me, body(next, 2, "LEFT_FACE", 1, null)));
        rejects(409, () -> photos.save(user, me, body(next, 2, "RIGHT_FACE", 1, id)));
        rejects(409, () -> photos.save(user, me, body(first, 2, "SUPPLEMENT", 2, null)));
        rejects(409, () -> photos.save(user, me, body(wrong, 2, "LEFT_FACE", 1, id)));
        assertThat(photos.list(user, me)).usingRecursiveComparison().isEqualTo(original);
        assertThat(files.find(user, first).getCleanupAfter()).isNull();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT file_id FROM file_reference WHERE user_id=?",
                                Long.class,
                                user))
                .isEqualTo(first);
        files.addReference(user, first, "DESIGN_PARTICIPANT", 1L, "IDENTITY", 1);
        var updated = photos.save(user, me, body(next, 2, "LEFT_FACE", 1, id));
        assertThat(updated.getPhotos().getFirst().getFileId()).isEqualTo(next.toString());
        assertThat(files.find(user, first).getCleanupAfter()).isNull();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT owner_type FROM file_reference WHERE file_id=?",
                                String.class,
                                first))
                .isEqualTo("DESIGN_PARTICIPANT");
        var removed =
                photos.delete(user, me, Long.valueOf(updated.getPhotos().getFirst().getId()), 3L);
        assertThat(removed.getVersion()).isEqualTo("4");
        assertThat(removed.getPhotos()).isEmpty();
        assertThat(files.hasDirectReference(user, next)).isFalse();
        assertThat(files.find(user, next).getCleanupAfter()).isNotNull();
    }

    @Test
    void slotsHaveFiveFixedAnglesAndFiveSupplementPositions() {
        consent(me);
        int version = 1;
        for (String angle :
                new String[] {"PORTRAIT", "LEFT_FACE", "RIGHT_FACE", "FULL_BODY", "SIDE_BODY"})
            photos.save(user, me, body(asset(me, SCOPE), version++, angle, 1, null));
        for (int i = 1; i <= 5; i++)
            photos.save(user, me, body(asset(me, SCOPE), version++, "SUPPLEMENT", i, null));
        assertThat(photos.list(user, me).getPhotos()).hasSize(10);
        var file = asset(me, SCOPE);
        for (var body :
                new String[] {
                    body(file, 11, "SIDE_FACE", 1, null),
                    body(file, 11, "PORTRAIT", 2, null),
                    body(file, 11, "SUPPLEMENT", 0, null),
                    body(file, 11, "SUPPLEMENT", 6, null)
                }) rejects(400, () -> photos.save(user, me, body));
        assertThat(photos.list(user, me).getVersion()).isEqualTo("11");
    }

    @Test
    void httpChecksStrictInputAndReturnsNewVersionAfterEveryChange() throws Exception {
        consent(me);
        var file = asset(me, SCOPE);
        var mvc =
                MockMvcBuilders.standaloneSetup(controller)
                        .setControllerAdvice(new ApiExceptionHandler())
                        .defaultRequest(
                                get("/").requestAttr(
                                                AuthGuardFilter.ACCOUNT,
                                                new AccountDto(user.toString(), null, null)))
                        .build();
        var path = "/api/people/" + me + "/photos";
        mvc.perform(get(path))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.photoConsentAt").isString());
        var valid = body(file, 1, "SUPPLEMENT", 5, null);
        for (String body :
                new String[] {
                    valid.replace("{", "{\"extra\":1,"),
                    valid.replace("{", "{\"version\":\"1\","),
                    valid.replace(":5}", ":\"5\"}"),
                    valid.replace(":5}", ":5.0}")
                })
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(valid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value("2"))
                .andExpect(jsonPath("$.data.photos[0].fileId").value(file.toString()))
                .andExpect(jsonPath("$.data.photos[0].position").value(5));
        var id = photos.list(user, me).getPhotos().getFirst().getId();
        for (String query :
                new String[] {"", "?version=2&version=2", "?version=2&unknown=1", "?version=-1"})
            mvc.perform(delete(path + "/" + id + query)).andExpect(status().isBadRequest());
        mvc.perform(delete(path + "/" + id + "?version=2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value("3"))
                .andExpect(jsonPath("$.data.photos").isEmpty());
    }
}
