package onetap.posting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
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

    @Test
    void aPurchaseMovesMoneyFromTheCustomerToTheShop() {
        ledger.deposit("alice", 600);
        ledger.purchase("p1", "alice", "coffee-shop", 450);

        assertThat(ledger.balance("alice")).isEqualTo(150);
        assertThat(ledger.balance("coffee-shop")).isEqualTo(450);
    }

    @Test
    void aPurchaseIsSavedWithItsId() {
        ledger.purchase("p1", "alice", "coffee-shop", 450);

        assertThat(db.sql("SELECT purchase_id FROM movement WHERE kind = 'PURCHASE'")
                .query(String.class).list()).containsExactly("p1");
    }

    @Test
    void aPurchaseWithoutAnIdIsRefused() {
        assertThatThrownBy(() -> ledger.purchase(null, "alice", "coffee-shop", 450))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void everyMovementIsTwoEntriesThatAddUpToZero() {
        ledger.deposit("alice", 600);
        ledger.purchase("p1", "alice", "coffee-shop", 450);
        ledger.purchase("p2", "alice", "coffee-shop", 99);

        var entriesAndTotals = db.sql("""
                SELECT COUNT(entry.movement_id) || ' entries, total ' || SUM(amount_cents)
                FROM movement LEFT JOIN entry ON entry.movement_id = movement.id
                GROUP BY movement.id
                """).query(String.class).list();

        assertThat(entriesAndTotals).hasSize(3).containsOnly("2 entries, total 0");
    }

    @Test
    void ifTheSecondEntryFailsNothingIsSaved() {
        assertThatThrownBy(() -> ledger.purchase("p1", "alice", "no-such-shop", 450))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> ledger.deposit("no-such-customer", 600))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(rowsIn("movement")).isZero();
        assertThat(rowsIn("entry")).isZero();
    }

    @Test
    void theAmountMustBeMoreThanZero() {
        assertThatThrownBy(() -> ledger.purchase("p1", "alice", "coffee-shop", 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ledger.purchase("p1", "alice", "coffee-shop", -450))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(rowsIn("movement")).isZero();
    }

    private long rowsIn(String table) {
        return db.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single();
    }
}
