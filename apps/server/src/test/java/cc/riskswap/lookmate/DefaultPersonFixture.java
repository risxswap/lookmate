package cc.riskswap.lookmate;

import org.springframework.jdbc.core.JdbcTemplate;

final class DefaultPersonFixture {
    private DefaultPersonFixture() {}

    static void create(JdbcTemplate jdbc, long userId) {
        jdbc.update(
                """
                INSERT INTO person(user_id,client_request_id,create_hash,name,created_at,updated_at)
                VALUES (?,UUID(),UNHEX(SHA2('我',256)),'我',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """,
                userId);
        jdbc.update(
                """
                UPDATE `user` SET default_person_id=(SELECT id FROM person WHERE user_id=?) WHERE id=?
                """,
                userId,
                userId);
    }
}
