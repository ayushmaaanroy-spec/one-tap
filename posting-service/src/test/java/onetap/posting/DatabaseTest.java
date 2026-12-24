package onetap.posting;

import static org.assertj.core.api.Assertions.assertThat;

import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

@SpringBootTest
@Import(TestDatabase.class)
class DatabaseTest {

    @Autowired
    JdbcClient db;

    @Autowired
    DataSource dataSource;

    @Test
    void theServiceStartsAndCanUseTheDatabase() {
        String version = db.sql("SHOW server_version").query(String.class).single();

        assertThat(version).startsWith("18");
    }

    @Test
    void theLedgerTablesAreCreatedOnStart() {
        var tables = db.sql("SELECT tablename FROM pg_tables WHERE schemaname = 'public'")
                .query(String.class).list();

        assertThat(tables).contains("account", "movement", "entry");
    }

    @Test
    void theTablesScriptCanRunAgainOnARestart() {
        // The service already ran it once on start. Any error here fails the test.
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(dataSource);
    }
}
