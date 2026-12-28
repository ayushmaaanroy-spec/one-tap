package onetap.posting;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** A throwaway PostgreSQL. Test classes with the same Spring settings share one container. */
@TestConfiguration
class TestDatabase {

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:18");
    }

    /** Tests can share a database, so each one that uses the ledger empties it first. */
    static void clear(JdbcClient db) {
        db.sql("TRUNCATE movement, entry, accepted_purchase").update();
        db.sql("DELETE FROM account WHERE id NOT IN ('outside', 'fees')").update();
    }
}
