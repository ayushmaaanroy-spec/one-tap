package onetap.posting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ActiveProfiles("demo")
@Import(TestDatabase.class)
class RepairTest {

    private static final Purchase COFFEE = new Purchase("p1", "alice", "coffee-shop", 450);

    @Autowired
    Repair repair;

    @Autowired
    DoubleChargeDemo bug;

    @Autowired
    Ledger ledger;

    @Autowired
    JdbcClient db;

    @Autowired
    RestTestClient http;

    @Autowired
    TransactionTemplate transaction;

    @BeforeEach
    void aliceStartsWithTwentyDollars() {
        TestDatabase.clear(db);
        ledger.openAccount("alice");
        ledger.openAccount("coffee-shop");
        ledger.deposit("alice", 2000);
    }

    @Test
    void theDryRunListsTheExtraChargeAndChangesNothing() {
        bug.charge(COFFEE);
        bug.charge(COFFEE);
        List<String> before = everyRow();

        List<Fix> plan = repair.dryRun(null);

        assertThat(plan).singleElement().satisfies(fix -> {
            assertThat(fix.kind()).isEqualTo("REVERSAL");
            assertThat(fix.purchaseId()).isEqualTo("p1");
            assertThat(fix.from()).isEqualTo("coffee-shop");
            assertThat(fix.to()).isEqualTo("alice");
            assertThat(fix.cents()).isEqualTo(450);
        });
        assertThat(everyRow()).isEqualTo(before);
    }

    @Test
    void theRealRunDoesWhatTheDryRunSaidAndDeletesNothing() {
        bug.charge(COFFEE);
        bug.charge(COFFEE);
        bug.charge(COFFEE);
        List<String> before = everyRow();
        List<Fix> plan = repair.dryRun(null);

        List<Fix> done = repair.run(null);

        assertThat(done).hasSize(2).isEqualTo(plan);
        assertThat(ledger.balance("alice")).isEqualTo(2000 - 450);
        assertThat(ledger.balance("coffee-shop")).isEqualTo(450);
        assertThat(everyRow()).containsAll(before).hasSizeGreaterThan(before.size());
    }

    @Test
    void runningItAgainFindsNothingToDo() {
        bug.charge(COFFEE);
        bug.charge(COFFEE);
        repair.run(null);

        assertThat(repair.dryRun(null)).isEmpty();
        assertThat(repair.run(null)).isEmpty();
        assertThat(ledger.balance("alice")).isEqualTo(2000 - 450);
    }

    @Test
    void fiveRepairsAtTheSameMomentPutTheMoneyBackOnce() throws Exception {
        bug.charge(COFFEE);
        bug.charge(COFFEE);

        Callable<Integer> countFixes = () -> repair.run(null).size();
        int fixes = 0;
        try (var threads = Executors.newFixedThreadPool(5)) {
            for (var answer : threads.invokeAll(Collections.nCopies(5, countFixes))) {
                fixes += answer.get();
            }
        }

        assertThat(fixes).isEqualTo(1);
        assertThat(ledger.balance("alice")).isEqualTo(2000 - 450);
    }

    @Test
    void theDatabaseItselfRefusesToReverseTheSameMovementTwice() {
        bug.charge(COFFEE);
        bug.charge(COFFEE);
        Fix fix = repair.dryRun(null).getFirst();
        ledger.undo(fix);

        assertThatThrownBy(() -> ledger.undo(fix)).isInstanceOf(DuplicateKeyException.class);
        assertThat(ledger.balance("alice")).isEqualTo(2000 - 450);
    }

    @Test
    void purchasesThatOnlyLookAlikeAreLeftAlone() {
        bug.charge(new Purchase("p1", "alice", "coffee-shop", 450));
        bug.charge(new Purchase("p2", "alice", "coffee-shop", 450));
        // The same id with another amount is a mistake, but nobody can tell which one is right.
        bug.charge(new Purchase("p1", "alice", "coffee-shop", 300));
        ledger.openAccount("book-shop");
        bug.charge(new Purchase("p1", "alice", "book-shop", 450));

        assertThat(repair.dryRun(null)).isEmpty();
    }

    @Test
    void spacesInNamesDoNotMakeTwoPurchasesLookTheSame() {
        ledger.openAccount("a shop");
        ledger.openAccount("shop");
        bug.charge(new Purchase("7", "alice", "a shop", 450));
        bug.charge(new Purchase("7 a", "alice", "shop", 450));

        assertThat(repair.dryRun("alice")).isEmpty();
    }

    @Test
    void itCanCheckOneCustomerOrEveryone() {
        ledger.openAccount("bob");
        ledger.deposit("bob", 2000);
        Purchase bobsCoffee = new Purchase("p2", "bob", "coffee-shop", 450);
        for (Purchase purchase : List.of(COFFEE, COFFEE, bobsCoffee, bobsCoffee)) {
            bug.charge(purchase);
        }

        assertThat(repair.dryRun("bob")).extracting(Fix::to).containsExactly("bob");
        assertThat(repair.dryRun(null)).extracting(Fix::to).containsExactly("alice", "bob");
        assertThat(repair.dryRun("coffee-shop")).isEmpty();

        http.post().uri("/repair?customer=bob").exchange().expectStatus().isOk();
        assertThat(ledger.balance("bob")).isEqualTo(2000 - 450);
        assertThat(ledger.balance("alice")).isEqualTo(2000 - 900);
    }

    @Test
    @Disabled("Bug 1 in BUGS.md")
    void aRepairedCustomerDoesNotWaitForTheOthers() throws Exception {
        ledger.openAccount("bob");
        ledger.deposit("bob", 2000);
        Purchase bobsCoffee = new Purchase("p2", "bob", "coffee-shop", 450);
        for (Purchase purchase : List.of(COFFEE, COFFEE, bobsCoffee, bobsCoffee)) {
            bug.charge(purchase);
        }

        try (var threads = Executors.newFixedThreadPool(2)) {
            transaction.executeWithoutResult(status -> {
                ledger.lock("bob"); // Bob is busy, so the repair gets stuck at him.
                threads.submit(() -> repair.run(null));
                var alice = threads.submit(() -> {
                    while (ledger.balance("alice") != 2000 - 450) {
                        Thread.sleep(10);
                    }
                    ledger.purchase("p3", "alice", "coffee-shop", 100);
                    return null;
                });
                assertThatCode(() -> alice.get(5, TimeUnit.SECONDS)).doesNotThrowAnyException();
            });
        }

        assertThat(ledger.balance("alice")).isEqualTo(2000 - 450 - 100);
        assertThat(ledger.balance("bob")).isEqualTo(2000 - 450);
    }

    @Test
    @Disabled("Bug 4 in BUGS.md")
    void aCustomerWhoDoesNotExistIsRefusedByTheDryRunToo() {
        http.get().uri("/repair?customer=alicia").exchange().expectStatus().isBadRequest();
        http.post().uri("/repair?customer=alicia").exchange().expectStatus().isBadRequest();
    }

    @Test
    void overHttpGetOnlyLooksAndPostRepairs() {
        bug.charge(COFFEE);
        bug.charge(COFFEE);

        http.get().uri("/repair").exchange().expectStatus().isOk();
        assertThat(ledger.balance("alice")).isEqualTo(2000 - 900);

        http.post().uri("/repair").exchange().expectStatus().isOk();
        assertThat(ledger.balance("alice")).isEqualTo(2000 - 450);
    }

    /** Every movement and entry as text, so a test can tell if one was changed or removed. */
    private List<String> everyRow() {
        return db.sql("SELECT movement::text FROM movement UNION ALL SELECT entry::text FROM entry ORDER BY 1")
                .query(String.class).list();
    }
}
