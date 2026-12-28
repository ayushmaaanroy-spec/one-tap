package onetap.posting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@Import(TestDatabase.class)
class ChargeOnceTest {

    private static final Purchase COFFEE = new Purchase("p1", "alice", "coffee-shop", 450);

    @Autowired
    ChargeOnce chargeOnce;

    @Autowired
    Ledger ledger;

    @Autowired
    JdbcClient db;

    @Autowired
    RestTestClient http;

    @BeforeEach
    void aliceStartsWithSixDollars() {
        TestDatabase.clear(db);
        ledger.openAccount("alice");
        ledger.openAccount("coffee-shop");
        ledger.deposit("alice", 600);
    }

    @Test
    void aNewPurchaseIsCharged() {
        chargeOnce.charge(COFFEE);

        assertThat(ledger.balance("alice")).isEqualTo(150);
        assertThat(ledger.balance("coffee-shop")).isEqualTo(450);
    }

    @Test
    void aRepeatIsNotChargedAgain() {
        chargeOnce.charge(COFFEE);
        chargeOnce.charge(COFFEE);

        assertThat(ledger.balance("alice")).isEqualTo(150);
    }

    @Test
    void twoRealCoffeesAreBothCharged() {
        chargeOnce.charge(new Purchase("p1", "alice", "coffee-shop", 250));
        chargeOnce.charge(new Purchase("p2", "alice", "coffee-shop", 250));

        assertThat(ledger.balance("alice")).isEqualTo(100);
    }

    @Test
    void theSameIdWithDifferentDetailsIsRefused() {
        chargeOnce.charge(COFFEE);
        ledger.openAccount("bob");
        ledger.openAccount("book-shop");

        assertThat(isRefused(new Purchase("p1", "alice", "coffee-shop", 999))).isTrue();
        assertThat(isRefused(new Purchase("p1", "bob", "coffee-shop", 450))).isTrue();
        assertThat(isRefused(new Purchase("p1", "alice", "book-shop", 450))).isTrue();

        assertThat(ledger.balance("alice")).isEqualTo(150);
        assertThat(ledger.balance("bob")).isZero();
    }

    @Test
    void ifTheChargeFailsTheSameIdCanBeTriedAgain() {
        Purchase tea = new Purchase("p1", "alice", "tea-shop", 450);
        assertThatThrownBy(() -> chargeOnce.charge(tea))
                .isInstanceOf(DataIntegrityViolationException.class);

        ledger.openAccount("tea-shop");
        chargeOnce.charge(tea);

        assertThat(ledger.balance("alice")).isEqualTo(150);
        assertThat(ledger.balance("tea-shop")).isEqualTo(450);
    }

    @Test
    void theMoneyAndTheAcceptedRowAreSavedTogether() {
        chargeOnce.charge(COFFEE);

        // PostgreSQL marks every row with the transaction that wrote it, in a column called xmin.
        long savedTogether = db.sql("""
                SELECT COUNT(*)
                FROM accepted_purchase JOIN movement ON movement.purchase_id = accepted_purchase.id
                WHERE movement.xmin = accepted_purchase.xmin
                """).query(Long.class).single();

        assertThat(savedTogether).isEqualTo(1);
    }

    @Test
    void tenCopiesAtTheSameMomentAreChargedOnce() throws Exception {
        int refused = sendAtTheSameMoment(Collections.nCopies(10, COFFEE));

        assertThat(refused).isZero();
        assertThat(ledger.balance("alice")).isEqualTo(150);
    }

    @Test
    void differentDetailsAtTheSameMomentAreRefused() throws Exception {
        Purchase changed = new Purchase("p1", "alice", "coffee-shop", 999);
        int refused = sendAtTheSameMoment(List.of(COFFEE, changed, COFFEE, changed, COFFEE, changed));

        // Either one can arrive first. The three messages that disagree with it are refused.
        assertThat(refused).isEqualTo(3);
        assertThat(ledger.balance("alice")).isIn(600L - 450, 600L - 999 - Ledger.OVERDRAFT_FEE_CENTS);
    }

    @Test
    void overHttpARepeatIsOkAndAConflictIs409() {
        http.post().uri("/purchases").body(COFFEE).exchange().expectStatus().isOk();
        http.post().uri("/purchases").body(COFFEE).exchange().expectStatus().isOk();
        http.post().uri("/purchases").body(new Purchase("p1", "alice", "coffee-shop", 999))
                .exchange().expectStatus().isEqualTo(409);
    }

    /** Returns how many were refused. Any other error fails the test. */
    private int sendAtTheSameMoment(List<Purchase> purchases) throws Exception {
        List<Callable<Boolean>> messages = new ArrayList<>();
        for (Purchase purchase : purchases) {
            messages.add(() -> isRefused(purchase));
        }
        int refused = 0;
        try (var threads = Executors.newFixedThreadPool(messages.size())) {
            for (var answer : threads.invokeAll(messages)) {
                if (answer.get()) {
                    refused++;
                }
            }
        }
        return refused;
    }

    private boolean isRefused(Purchase purchase) {
        try {
            chargeOnce.charge(purchase);
            return false;
        } catch (PurchaseConflictException e) {
            return true;
        }
    }
}
