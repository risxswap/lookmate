package cc.riskswap.lookmate.recommend;

import static org.assertj.core.api.Assertions.*;

import cc.riskswap.lookmate.recommend.service.CatalogService;
import cc.riskswap.lookmate.recommend.service.RankService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Opt-in only. Use an isolated database with no existing profiles. */
@EnabledIfEnvironmentVariable(named = "LOOKMATE_RECOMMEND_MYSQL_TEST", matches = "true")
@SpringBootTest(
        properties = {"lookmate.recommend.mode=once", "lookmate.recommend.release=fixture-v1"})
class RankingMysqlTest {
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CatalogService catalog;
    @Autowired
    private RankService ranks;

    @Test
    void publishRollbackRetryAndCleanup() throws Exception {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).startsWith("rank_rec_");
        assertThat(count("SELECT COUNT(*) FROM person_preference")).isZero();
        assertThat(catalog.publish()).isEqualTo(445);
        assertThat(catalog.publish()).isEqualTo(445);
        String name = "fixture" + UUID.randomUUID().toString().substring(0, 12);
        jdbc.update(
                "INSERT INTO `user`(username,created_at,updated_at) VALUES (?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                name);
        long user = count("SELECT id FROM `user` WHERE username=?", name);
        try {
            jdbc.update(
                    "INSERT INTO person(user_id,client_request_id,create_hash,name,created_at,updated_at) VALUES (?,?,?, ?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                    user,
                    UUID.randomUUID().toString(),
                    new byte[32],
                    name);
            long person = count("SELECT id FROM person WHERE user_id=?", user);
            jdbc.update(
                    """
                INSERT INTO person_preference(user_id,person_id,followed_channels,rank_due_at,created_at,updated_at)
                VALUES (?,?,'["COAST"]',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """,
                    user,
                    person);
            assertThat(ranks.poll()).isOne();
            assertThat(ranks.poll()).isZero();
            assertThat(currentTemplate(person)).isEqualTo("SUNSET_PAIR");
            assertThat(count("SELECT COUNT(*) FROM person_material_rank WHERE person_id=?", person))
                    .isEqualTo(445);
            jdbc.update(
                    """
                INSERT INTO person_material_use(user_id,person_id,event_id,material_id,created_at,updated_at)
                SELECT ?,?, ?, id,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3) FROM catalog_material
                WHERE release_key='fixture-v1' AND catalog_key='WUGONG'
                """,
                    user,
                    person,
                    UUID.randomUUID().toString());

            // Cause an actual SQL failure during the pointer update after both ranking writes.
            jdbc.execute(
                    "CREATE TRIGGER reject_fixture_batch BEFORE UPDATE ON person_preference FOR EACH ROW BEGIN IF NEW.rank_batch=2 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='test'; END IF; END");
            try {
                jdbc.update(
                        "UPDATE person_preference SET followed_channels='[]', rank_revision=1,rank_due_at=UTC_TIMESTAMP(3) WHERE person_id=?",
                        person);
                assertThatThrownBy(ranks::poll).isInstanceOf(IllegalStateException.class);
                assertThat(
                                count(
                                        "SELECT COUNT(*) FROM person_material_rank WHERE person_id=? AND batch_no=2",
                                        person))
                        .isZero();
                assertThat(
                                count(
                                        "SELECT COUNT(*) FROM person_material_rank WHERE person_id=? AND expires_at IS NULL",
                                        person))
                        .isEqualTo(445);
                assertThat(
                                count(
                                        "SELECT COUNT(*) FROM person_preference WHERE person_id=? AND rank_batch=1 AND rank_due_at>UTC_TIMESTAMP(3)",
                                        person))
                        .isOne();
            } finally {
                jdbc.execute("DROP TRIGGER reject_fixture_batch");
            }

            jdbc.update(
                    "UPDATE person_preference SET rank_due_at=UTC_TIMESTAMP(3) WHERE person_id=?",
                    person);
            assertThat(ranks.poll()).isOne();
            assertThat(currentTemplate(person)).isEqualTo("PARK_TRIO");
            assertThat(
                            count(
                                    "SELECT COUNT(*) FROM person_material_rank WHERE person_id=? AND expires_at IS NOT NULL",
                                    person))
                    .isEqualTo(445);
            jdbc.update(
                    "UPDATE person_material_rank SET expires_at=UTC_TIMESTAMP(3) WHERE person_id=? AND batch_no=1",
                    person);
            jdbc.update(
                    "UPDATE person_material_use SET created_at=UTC_TIMESTAMP(3)-INTERVAL 31 DAY WHERE person_id=?",
                    person);
            ranks.cleanup();
            assertThat(count("SELECT COUNT(*) FROM person_material_rank WHERE person_id=?", person))
                    .isEqualTo(445);
            assertThat(count("SELECT COUNT(*) FROM person_material_use WHERE person_id=?", person))
                    .isZero();
            assertThat(ranks.poll()).isOne();
            jdbc.update("UPDATE person SET status='ARCHIVED' WHERE id=?", person);
            jdbc.update(
                    "UPDATE person_preference SET rank_due_at=UTC_TIMESTAMP(3) WHERE person_id=?",
                    person);
            assertThat(ranks.poll()).isZero();
            jdbc.update("UPDATE person SET status='ACTIVE' WHERE id=?", person);
            assertThat(ranks.poll()).isOne();
        } finally {
            jdbc.update("DELETE FROM person_material_rank WHERE user_id=?", user);
            jdbc.update("DELETE FROM person_material_use WHERE user_id=?", user);
            jdbc.update("DELETE FROM person_preference WHERE user_id=?", user);
            jdbc.update("DELETE FROM person WHERE user_id=?", user);
            jdbc.update("DELETE FROM `user` WHERE id=?", user);
        }
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    private String currentTemplate(long person) {
        return jdbc.queryForObject(
                """
            SELECT m.catalog_key FROM person_material_rank r JOIN catalog_material m ON r.material_id=m.id
            WHERE r.person_id=? AND r.expires_at IS NULL AND r.person_rank=1 AND m.kind='TEMPLATE'
            """,
                String.class,
                person);
    }
}
