package onetap.posting;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest
@Import(TestDatabase.class)
class LedgerTest {

    @Autowired
    Ledger ledger;

    @Autowired
    JdbcClient db;

    @BeforeEach
    void startWithAnEmptyLedger() {
        db.sql("TRUNCATE movement, entry").update();
        db.sql("DELETE FROM account WHERE id <> 'outside'").update();
        ledger.openAccount("alice");
        ledger.openAccount("coffee-shop");
    }

    @Test
    void aDepositComesFromOutside() {
        ledger.deposit("alice", 600);

        assertThat(ledger.balance("alice")).isEqualTo(600);
        assertThat(ledger.balance("outside")).isEqualTo(-600);
    }
}
