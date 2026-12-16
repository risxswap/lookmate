package cc.riskswap.lookmate;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cc.riskswap.lookmate.common.advice.ApiExceptionHandler;
import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.filter.AuthGuardFilter;
import cc.riskswap.lookmate.common.model.dto.AccountDto;
import cc.riskswap.lookmate.common.model.dto.PersonDto;
import cc.riskswap.lookmate.controller.PersonController;
import cc.riskswap.lookmate.service.PersonService;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@SpringBootTest(properties = "lookmate.people.max-active=2")
@EnabledIfEnvironmentVariable(named = "LOOKMATE_INTEGRATION", matches = "true")
class PersonIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired PersonService service;
    @Autowired PersonController controller;
    private static final String ZERO = "{\"version\":\"0\"}";
    private static final String ONE = "{\"version\":\"1\"}";
    private static final String CONSENT = "{\"version\":\"0\",\"accepted\":true}";
    private Long user;
    private Long other;
    private Long me;

    @BeforeEach
    void prepare() {
        user = account();
        other = account();
        me = defaultId(user);
    }

    private Long account() {
        String name = "a4_" + UUID.randomUUID().toString().substring(0, 16);
        jdbc.update(
                "INSERT INTO `user`(username,created_at,updated_at) VALUES (?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                name);
        Long id = jdbc.queryForObject("SELECT id FROM `user` WHERE username=?", Long.class, name);
        DefaultPersonFixture.create(jdbc, id);
        return id;
    }

    private Long defaultId(Long id) {
        return jdbc.queryForObject(
                "SELECT default_person_id FROM `user` WHERE id=?", Long.class, id);
    }

    @AfterEach
    void cleanup() {
        jdbc.update("DELETE FROM design_participant WHERE user_id IN (?,?)", user, other);
        jdbc.update("DELETE FROM person WHERE user_id IN (?,?)", user, other);
        jdbc.update("DELETE FROM `user` WHERE id IN (?,?)", user, other);
    }

    private static String creation() {
        return "{\"name\":\"我\",\"relationship\":\" 朋友 \",\"clientRequestId\":\""
                + UUID.randomUUID()
                + "\"}";
    }

    private static String replace(Long id) {
        return "{\"version\":\"0\",\"replacementPersonId\":\"" + id + "\"}";
    }

    private static void rejects(int status, Runnable action) {
        assertThatExceptionOfType(ApiException.class)
                .isThrownBy(action::run)
                .extracting(ApiException::getStatus)
                .isEqualTo(status);
    }

    @Test
    void replaysOriginalCreationAfterRenameAndWhileAtLimit() {
        String body = creation();
        var person = service.create(user, body);
        Long id = Long.valueOf(person.getId());
        assertThat(id).isNotEqualTo(me);
        assertThat(person.getRelationship()).isEqualTo("朋友");
        assertThat(person.getIsDefault()).isFalse();
        assertThat(service.list(user, null, null, "1").getItems())
                .extracting(PersonDto::getId)
                .containsExactly(id.toString());
        var second = service.list(user, "ACTIVE", "2", "1");
        assertThat(second.getItems()).extracting(PersonDto::getId).containsExactly(me.toString());
        assertThat(second.getTotal()).isEqualTo(2);
        var changed =
                service.patch(
                        user,
                        id,
                        """
            {"version":"0","name":"新名字","gender":"FEMALE","birthDate":"2000-02-29"}
            """);
        assertThat(changed.getVersion()).isEqualTo("1");
        assertThat(changed.getRelationship()).isEqualTo("朋友");
        assertThat(service.create(user, body).getName()).isEqualTo("新名字");
        assertThat(service.get(user, id).getBirthDate()).isEqualTo("2000-02-29");
        assertThatExceptionOfType(ApiException.class)
                .isThrownBy(() -> service.create(user, body.replace("我", "他")))
                .extracting(ApiException::getCode)
                .isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(service.create(other, body).getId()).isNotEqualTo(person.getId());
        assertThatExceptionOfType(ApiException.class)
                .isThrownBy(() -> service.patch(user, id, "{\"version\":\"0\",\"name\":\"旧名字\"}"))
                .extracting(ApiException::getCode)
                .isEqualTo("VERSION_CONFLICT");
        var cleared =
                service.patch(
                        user, id, "{\"version\":\"1\",\"relationship\":null,\"birthDate\":null}");
        assertThat(cleared.getRelationship()).isNull();
        assertThat(cleared.getBirthDate()).isNull();
        assertThat(cleared.getGender()).isEqualTo("FEMALE");
    }

    @Test
    void racesForLastSlotAndSerializesSameKey() throws Exception {
        String body = creation();
        assertThat(race(body, body)).containsExactly("created", "created");
        Long id = Long.valueOf(service.create(user, body).getId());
        service.archive(user, id, ZERO);
        assertThat(race(creation(), creation()))
                .containsExactlyInAnyOrder("created", "PERSON_LIMIT_REACHED");
        rejects(409, () -> service.restore(user, id, ONE));
        assertThat(service.list(user, null, null, null).getTotal()).isEqualTo(2);
    }

    private String[] race(String first, String second) throws Exception {
        var gate = new CyclicBarrier(2);
        try (var threads = Executors.newFixedThreadPool(2)) {
            var left = threads.submit(() -> attempt(first, gate));
            var right = threads.submit(() -> attempt(second, gate));
            return new String[] {left.get(10, TimeUnit.SECONDS), right.get(10, TimeUnit.SECONDS)};
        }
    }

    private String attempt(String body, CyclicBarrier gate) throws Exception {
        gate.await(5, TimeUnit.SECONDS);
        try {
            service.create(user, body);
            return "created";
        } catch (ApiException e) {
            return e.getCode();
        }
    }

    @Test
    void ownershipAndActiveGroupBlockArchiveAndRestoreKeepsSuccessor() {
        rejects(404, () -> service.get(other, me));
        rejects(404, () -> service.consent(other, me, CONSENT));
        rejects(404, () -> service.archive(other, me, ZERO));
        rejects(404, () -> service.restore(other, me, ZERO));
        rejects(404, () -> service.patch(other, me, "{\"version\":\"0\",\"name\":\"越权\"}"));
        rejects(409, () -> service.archive(user, me, ZERO));
        rejects(409, () -> service.archive(user, me, replace(me)));
        rejects(404, () -> service.archive(user, me, replace(defaultId(other))));
        Long second = Long.valueOf(service.create(user, creation()).getId());
        jdbc.update("UPDATE `user` SET active_group_id=? WHERE id=?", -user, user);
        jdbc.update(
                """
            INSERT INTO design_participant(user_id,group_id,person_id,role_key,position,person_snapshot,styling_snapshot,created_at,updated_at)
            VALUES (?,?,?,'lead',1,'{}','{}',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """,
                user,
                -user,
                me);
        rejects(409, () -> service.archive(user, me, replace(second)));
        assertThat(defaultId(user)).isEqualTo(me);
        jdbc.update("UPDATE `user` SET active_group_id=null WHERE id=?", user);
        var archived = service.archive(user, me, replace(second));
        assertThat(archived.getIsDefault()).isFalse();
        assertThat(archived.getStatus()).isEqualTo("ARCHIVED");
        assertThat(service.list(user, "ARCHIVED", null, null).getItems())
                .extracting(PersonDto::getId)
                .containsExactly(me.toString());
        assertThat(defaultId(user)).isEqualTo(second);
        rejects(409, () -> service.archive(user, second, replace(me)));
        rejects(409, () -> service.requireActive(user, me));
        rejects(409, () -> service.consent(user, me, CONSENT));
        rejects(409, () -> service.restore(user, me, ZERO));
        assertThat(service.restore(user, me, ONE).getIsDefault()).isFalse();
        assertThat(service.requireActive(user, me).getVersion()).isEqualTo(2);
        service.archive(user, second, replace(me));
        assertThat(defaultId(user)).isEqualTo(me);
    }

    @Test
    void consentIsExplicitAndBoundToOnePersonAcrossDefaultChanges() {
        rejects(400, () -> service.consent(user, me, CONSENT.replace("true", "false")));
        rejects(409, () -> service.consent(user, me, CONSENT.replace("0", "1")));
        assertThat(service.get(user, me).getPhotoConsentAt()).isNull();
        var confirmed = service.consent(user, me, CONSENT);
        assertThat(Instant.parse(confirmed.getPhotoConsentAt())).isNotNull();
        var replay = service.consent(user, me, CONSENT);
        assertThat(replay.getPhotoConsentAt()).isEqualTo(confirmed.getPhotoConsentAt());
        assertThat(replay.getVersion()).isEqualTo("1");
        var second = Long.valueOf(service.create(user, creation()).getId());
        service.archive(user, me, replace(second).replace("\"0\"", "\"1\""));
        assertThat(service.get(user, second).getPhotoConsentAt()).isNull();
        assertThat(
                        service.patch(user, second, "{\"version\":\"0\",\"name\":\"改名\"}")
                                .getPhotoConsentAt())
                .isNull();
        assertThat(service.get(user, me).getPhotoConsentAt())
                .isEqualTo(confirmed.getPhotoConsentAt());
    }

    @Test
    void httpContractIsStrictAndUsesStringIdsAndVersions() throws Exception {
        var mvc =
                MockMvcBuilders.standaloneSetup(controller)
                        .setControllerAdvice(new ApiExceptionHandler())
                        .defaultRequest(
                                get("/").requestAttr(
                                                AuthGuardFilter.ACCOUNT,
                                                new AccountDto(user.toString(), null, null)))
                        .build();
        mvc.perform(get("/api/people/{id}", me))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(me.toString()))
                .andExpect(jsonPath("$.data.version").value("0"))
                .andExpect(jsonPath("$.data.isDefault").value(true));
        mvc.perform(get("/api/people?pageSize=101")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/people?status=UNKNOWN")).andExpect(status().isBadRequest());
        for (String body :
                new String[] {
                    "{\"version\":0,\"name\":\"新人\"}",
                    "{\"version\":\"0\",\"name\":null}",
                    "{\"version\":\"0\",\"name\":\"一\",\"name\":\"二\"}",
                    "{\"version\":\"0\",\"status\":\"ARCHIVED\"}",
                    "{\"version\":\"0\",\"name\":\"一\"}{}",
                    "{\"version\":\"0\",\"name\":\"" + "人".repeat(65) + "\"}",
                    "{\"version\":\"0\",\"relationship\":\"" + "人".repeat(33) + "\"}"
                })
            mvc.perform(
                            patch("/api/people/{id}", me)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(body))
                    .andExpect(status().isBadRequest());
        mvc.perform(
                        post("/api/people/{id}/photo-consent", me)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(CONSENT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value("1"))
                .andExpect(jsonPath("$.data.photoConsentAt").isString());
    }
}
