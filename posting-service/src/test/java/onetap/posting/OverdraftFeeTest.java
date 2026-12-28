package onetap.posting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

/** The fee is $5.00, and it is refunded when only an extra charge caused it. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ActiveProfiles("demo")
@Import(TestDatabase.class)
class OverdraftFeeTest {

    @Autowired
    ChargeOnce fix;

    @Autowired
    DoubleChargeDemo bug;

    @Autowired
    Repair repair;

    @Autowired
    Ledger ledger;

    @Autowired
    JdbcClient db;

    @Autowired
    TransactionTemplate transaction;

    @BeforeEach
    void startWithAnEmptyLedger() {
        TestDatabase.clear(db);
        ledger.openAccount("alice");
        ledger.openAccount("shop");
    }

    @Test
    void onlyAPurchaseThatGoesBelowZeroCostsAFee() {
        ledger.deposit("alice", 600);

        ledger.purchase("p1", "alice", "shop", 600);
        assertThat(ledger.balance("alice")).isZero();

        ledger.purchase("p2", "alice", "shop", 1);
        assertThat(ledger.balance("alice")).isEqualTo(-1 - 500);
        assertThat(ledger.balance("fees")).isEqualTo(500);
    }

    @Test
    void theRepairRefundsTheFeeWithTheExtraCharge() {
        ledger.deposit("alice", 600);
        Purchase coffee = new Purchase("p1", "alice", "shop", 450);
        bug.charge(coffee);
        bug.charge(coffee);

        repair.run(null);

        assertThat(balanceAfterEachMovement("alice")).containsExactly(
                600L,    // deposit
                150L,    // coffee
                -300L,   // the same coffee again
                -800L,   // overdraft fee
                -350L,   // the extra coffee is reversed
                150L);   // the fee is refunded
        assertThat(ledger.balance("fees")).isZero();
        assertThat(ledger.balance("shop")).isEqualTo(450);
    }

    @Test
    void aFeeOnALaterPurchaseIsRefundedIfTheExtraChargeCausedIt() {
        ledger.deposit("alice", 1000);
        Purchase coffee = new Purchase("p1", "alice", "shop", 450);
        bug.charge(coffee);
        bug.charge(coffee);
        bug.charge(new Purchase("p2", "alice", "shop", 550));
        assertThat(ledger.balance("alice")).isEqualTo(1000 - 450 - 450 - 550 - 500);

        assertThat(repair.run(null)).extracting(Fix::kind).containsExactly("REVERSAL", "FEE_REFUND");

        // Charged once, she would have had exactly zero left. That is not below zero.
        assertThat(ledger.balance("alice")).isEqualTo(1000 - 450 - 550);
    }

    @Test
    void aFeeTheCustomerWouldHavePaidAnywayIsKept() {
        ledger.deposit("alice", 400);
        Purchase coffee = new Purchase("p1", "alice", "shop", 450);
        bug.charge(coffee);
        bug.charge(coffee);

        repair.run(null);

        assertThat(ledger.balance("alice")).isEqualTo(400 - 450 - 500);
        assertThat(repair.dryRun(null)).isEmpty();
    }

    @Test
    void withoutAnExtraChargeNoFeeIsRefunded() {
        // Alice sells something while she buys something. Her sale has the lower number, but it is
        // saved a moment later, so her own purchase did not see that money and paid a fee.
        ledger.openAccount("bob");
        ledger.deposit("bob", 1000);
        long purchase = 1_000_000;
        ledger.purchase("bobs", "bob", "alice", 300);
        addMovement(purchase, "PURCHASE", null, "alice", "shop", 100);
        addMovement(purchase + 1, "OVERDRAFT_FEE", purchase, "alice", "fees", 500);

        assertThat(repair.dryRun("alice")).isEmpty();
    }

    @Test
    void twoPurchasesAtTheSameMomentCannotBothMissTheFee() throws Exception {
        for (int i = 0; i < 20; i++) {
            String customer = "customer-" + i;
            ledger.openAccount(customer);
            ledger.deposit(customer, 600);
            List<Callable<Void>> purchases = new ArrayList<>();
            for (String id : List.of("a", "b")) {
                purchases.add(() -> {
                    ledger.purchase(id, customer, "shop", 450);
                    return null;
                });
            }
            try (var threads = Executors.newFixedThreadPool(2)) {
                for (var purchase : threads.invokeAll(purchases)) {
                    purchase.get();
                }
            }

            assertThat(ledger.balance(customer)).isEqualTo(600 - 450 - 450 - 500);
        }
    }

    @Test
    void aPurchaseWaitsForADepositThatIsNotSavedYet() throws Exception {
        try (var thread = Executors.newSingleThreadExecutor()) {
            var purchase = transaction.execute(status -> {
                ledger.deposit("alice", 600);
                var waiting = thread.submit(() -> ledger.purchase("p1", "alice", "shop", 450));
                assertThatThrownBy(() -> waiting.get(300, TimeUnit.MILLISECONDS))
                        .isInstanceOf(TimeoutException.class);
                return waiting;
            });
            purchase.get();
        }

        assertThat(ledger.balance("alice")).isEqualTo(150);
    }

    @Test
    void twoAccountsCanBuyFromEachOtherAtTheSameMoment() throws Exception {
        ledger.openAccount("bob");
        try (var threads = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 20; i++) {
                String id = "p" + i;
                var one = threads.submit(() -> ledger.purchase(id, "alice", "bob", 100));
                var two = threads.submit(() -> ledger.purchase(id, "bob", "alice", 100));
                one.get();
                two.get();
            }
        }
    }

    /**
     * Two customers buy the same things. One goes through the bug and is then repaired. The other
     * goes through the fix. In the end they must have the same balance. Random, but with a fixed
     * seed for each round, so a failure can be run again.
     */
    @Test
    void afterARepairTheCustomerIsWhereTheFixWouldHaveLeftThem() {
        for (int seed = 0; seed < 20; seed++) {
            Random random = new Random(seed);
            String unlucky = "bug-" + seed;
            String lucky = "fix-" + seed;
            ledger.openAccount(unlucky);
            ledger.openAccount(lucky);

            List<Integer> prices = new ArrayList<>();
            for (int step = 0; step < 15; step++) {
                if (random.nextInt(4) == 0) {
                    int cents = 100 + random.nextInt(900);
                    ledger.deposit(unlucky, cents);
                    ledger.deposit(lucky, cents);
                }
                // Either a new purchase or a late repeat of an old one.
                boolean isNew = prices.isEmpty() || random.nextBoolean();
                int number = isNew ? prices.size() : random.nextInt(prices.size());
                if (isNew) {
                    prices.add(50 + random.nextInt(500));
                }
                bug.charge(new Purchase(unlucky + "-" + number, unlucky, "shop", prices.get(number)));
                fix.charge(new Purchase(lucky + "-" + number, lucky, "shop", prices.get(number)));
                if (random.nextInt(10) == 0) {
                    repair.run(unlucky);
                }
            }
            repair.run(unlucky);

            assertThat(ledger.balance(unlucky)).as("seed " + seed).isEqualTo(ledger.balance(lucky));
        }
    }

    /** Writes the rows directly, to get an order that is hard to produce on purpose. */
    private void addMovement(long id, String kind, Long becauseOf, String from, String to, long cents) {
        db.sql("""
                INSERT INTO movement (id, kind, purchase_id, because_of) OVERRIDING SYSTEM VALUE
                VALUES (?, ?, 'alices', ?)
                """).param(id).param(kind).param(becauseOf).update();
        db.sql("INSERT INTO entry (movement_id, account_id, amount_cents) VALUES (?, ?, ?), (?, ?, ?)")
                .param(id).param(from).param(-cents).param(id).param(to).param(cents).update();
    }

    private List<Long> balanceAfterEachMovement(String account) {
        List<Long> balances = new ArrayList<>();
        long balance = 0;
        for (Movement movement : ledger.movements(account)) {
            balance += movement.cents();
            balances.add(balance);
        }
        return balances;
    }
}
