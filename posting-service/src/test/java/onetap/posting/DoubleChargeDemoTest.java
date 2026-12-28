package onetap.posting;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.client.RestTestClient;

/** Shows the bug: a repeated message is charged again. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ActiveProfiles("demo")
@Import(TestDatabase.class)
class DoubleChargeDemoTest {

    @Autowired
    RestTestClient http;

    @Autowired
    Ledger ledger;

    @Autowired
    JdbcClient db;

    @BeforeEach
    void aliceStartsWithSixDollars() {
        TestDatabase.clear(db);
        ledger.openAccount("alice");
        ledger.openAccount("coffee-shop");
        ledger.deposit("alice", 600);
    }

    @Test
    void oneMessageIsChargedOnce() {
        send(new Purchase("p1", "alice", "coffee-shop", 450));

        assertThat(ledger.balance("alice")).isEqualTo(150);
    }

    @Test
    void theSameMessageTwiceIsChargedTwice() {
        Purchase coffee = new Purchase("p1", "alice", "coffee-shop", 450);
        send(coffee);
        send(coffee);

        // $6.00 minus two coffees is -$3.00, and going below zero costs another $5.00.
        assertThat(ledger.balance("alice")).isEqualTo(-800);
        assertThat(ledger.balance("coffee-shop")).isEqualTo(900);
        assertThat(db.sql("SELECT COUNT(*) FROM movement WHERE kind = 'PURCHASE' AND purchase_id = 'p1'")
                .query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void theLedgerStillAddsUpToZeroSoItDoesNotNoticeTheBug() {
        Purchase coffee = new Purchase("p1", "alice", "coffee-shop", 450);
        send(coffee);
        send(coffee);

        assertThat(db.sql("SELECT SUM(amount_cents) FROM entry").query(Long.class).single()).isZero();
    }

    @Test
    void aMessageWithoutACustomerOrShopIsRefused() {
        http.post().uri("/demo/double-charge").contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"id": "p1", "cents": 450}
                        """)
                .exchange().expectStatus().isBadRequest();
    }

    @Test
    void anAmountThatIsNotWholeCentsIsRefused() {
        http.post().uri("/demo/double-charge").contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"id": "p1", "customer": "alice", "shop": "coffee-shop", "cents": 4.50}
                        """)
                .exchange().expectStatus().isBadRequest();

        assertThat(ledger.balance("alice")).isEqualTo(600);
    }

    private void send(Purchase purchase) {
        http.post().uri("/demo/double-charge").body(purchase).exchange().expectStatus().isOk();
    }
}
