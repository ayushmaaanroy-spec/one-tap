package onetap.sender;

import static onetap.sender.FakePostingService.NO_REPLY;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import onetap.sender.Protection.Part;
import onetap.sender.SavedQueue.State;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The queue is not checked by itself here. A test calls sendWhatIsDue when it wants that. */
@SpringBootTest(properties = {"posting.timeout=300ms", "queue.check-every=1h"})
@Import(TestDatabase.class)
class QueueSenderTest {

    private static final FakePostingService POSTING = new FakePostingService();

    @Autowired
    QueueSender sender;

    @Autowired
    SavedQueue queue;

    @Autowired
    CircuitBreaker breaker;

    @Autowired
    Protection protection;

    @Autowired
    JdbcClient db;

    @DynamicPropertySource
    static void useTheFake(DynamicPropertyRegistry properties) {
        properties.add("posting.url", POSTING::url);
    }

    @BeforeEach
    void emptyQueue() {
        db.sql("DELETE FROM sender.queued_purchase").update();
        POSTING.willAnswer();
        breaker.answered();
        protection.use(EnumSet.allOf(Part.class));
    }

    @Test
    void aSavedPurchaseIsSentOnce() {
        save("p1");

        sender.sendWhatIsDue();
        sender.sendWhatIsDue();

        assertThat(POSTING.messages).singleElement().asString()
                .startsWith("POST /purchases ").contains("p1", "alice", "coffee-shop", "450");
        assertThat(state("p1")).isEqualTo(State.CHARGED);
        assertThat(queue.status().waiting()).isZero();
    }

    @Test
    void withoutAnAnswerTheSameMessageIsSentAgainLater() {
        POSTING.willAnswer(NO_REPLY, 503, 200);
        save("p1");

        for (int check = 1; check <= 3; check++) {
            sender.sendWhatIsDue();
            makeEverythingDue();
        }

        assertThat(POSTING.messages).hasSize(3).containsOnly(POSTING.messages.getFirst());
        assertThat(state("p1")).isEqualTo(State.CHARGED);
        assertThat(queue.find("p1").orElseThrow().tries()).isEqualTo(3);
    }

    @Test
    void itDoesNotGiveUpAfterFiveTries() {
        POSTING.willAnswer(503, 503, 503, 503, 503, 503, 503, 503, 200);
        protection.use(Set.of());
        save("p1");

        for (int check = 1; check <= 9; check++) {
            sender.sendWhatIsDue();
            makeEverythingDue();
        }

        assertThat(state("p1")).isEqualTo(State.CHARGED);
    }

    @Test
    void afterAFailureItWaitsBeforeTheNextTry() {
        POSTING.willAnswer(503);
        save("p1");

        sender.sendWhatIsDue();
        sender.sendWhatIsDue();

        assertThat(POSTING.messages).hasSize(1);
        assertThat(state("p1")).isEqualTo(State.WAITING);
        assertThat(millisUntilNextTry("p1")).isBetween(300L, 1_000L);
    }

    /** One after the other, each message without a reply would hold up the next one for 300 ms. */
    @Test
    void purchasesAreSentAtTheSameTime() {
        POSTING.willAnswer(NO_REPLY, NO_REPLY, NO_REPLY);
        save("p1", "p2", "p3");

        sender.sendWhatIsDue();

        assertThat(POSTING.arrivedAtNanos).hasSize(3);
        long millisBetween = (POSTING.arrivedAtNanos.getLast() - POSTING.arrivedAtNanos.getFirst()) / 1_000_000;
        assertThat(millisBetween).isLessThan(500);
    }

    @Test
    void aRefusedPurchaseIsNotSentAgain() {
        POSTING.willAnswer(400);
        save("p1");

        sender.sendWhatIsDue();
        makeEverythingDue();
        sender.sendWhatIsDue();

        assertThat(POSTING.messages).hasSize(1);
        assertThat(state("p1")).isEqualTo(State.REFUSED);
    }

    /** Only the posting service itself can refuse a purchase, and it does that with 400 or 409. */
    @Test
    void anAnswerFromSomethingElseDoesNotEndIt() {
        POSTING.willAnswer(404, 409);
        save("p1");

        sender.sendWhatIsDue();
        assertThat(state("p1")).isEqualTo(State.WAITING);

        makeEverythingDue();
        sender.sendWhatIsDue();
        assertThat(state("p1")).isEqualTo(State.REFUSED);
    }

    /** A sign-in page or a proxy can answer with a redirect. Then nobody was charged. */
    @Test
    @Disabled("Bug 7 in BUGS.md")
    void aRedirectDoesNotMeanCharged() {
        POSTING.willAnswer(302, 200);
        save("p1");

        sender.sendWhatIsDue();
        assertThat(state("p1")).isEqualTo(State.WAITING);

        makeEverythingDue();
        sender.sendWhatIsDue();
        assertThat(state("p1")).isEqualTo(State.CHARGED);
    }

    /** An overdraft fee depends on the order, so a later purchase must not overtake one that failed. */
    @Test
    @Disabled("Bug 6 in BUGS.md")
    void oneCustomersPurchasesArriveInTheOrderTheyWereBought() {
        POSTING.willAnswer(503);
        for (String id : List.of("p1", "p2", "p3")) {
            queue.save(new Purchase(id, "alice", "coffee-shop", 450));
        }

        for (int check = 1; check <= 4; check++) {
            sender.sendWhatIsDue();
            makeEverythingDue();
        }

        assertThat(POSTING.messages).hasSize(4);
        assertThat(POSTING.messages.get(0)).contains("p1");
        assertThat(POSTING.messages.get(1)).contains("p1");
        assertThat(POSTING.messages.get(2)).contains("p2");
        assertThat(POSTING.messages.get(3)).contains("p3");
    }

    @Test
    @Disabled("Bug 6 in BUGS.md")
    void aCustomerWhoHasToWaitDoesNotHoldUpTheOthers() {
        POSTING.willAnswer(503);
        queue.save(new Purchase("a1", "alice", "coffee-shop", 450));
        sender.sendWhatIsDue();
        queue.save(new Purchase("a2", "alice", "coffee-shop", 450));
        queue.save(new Purchase("b1", "bob", "coffee-shop", 450));

        sender.sendWhatIsDue();

        assertThat(state("a2")).isEqualTo(State.WAITING);
        assertThat(state("b1")).isEqualTo(State.CHARGED);
    }

    @Test
    void theWaitDoublesUntilEightSecondsAndIsNeverShorterThanHalf() {
        assertThat(QueueSender.backoff(1, 0)).isEqualTo(Duration.ofMillis(500));
        assertThat(QueueSender.backoff(1, 1)).isEqualTo(Duration.ofSeconds(1));
        assertThat(QueueSender.backoff(2, 1)).isEqualTo(Duration.ofSeconds(2));
        assertThat(QueueSender.backoff(3, 1)).isEqualTo(Duration.ofSeconds(4));
        assertThat(QueueSender.backoff(4, 1)).isEqualTo(Duration.ofSeconds(8));
        assertThat(QueueSender.backoff(5, 1)).isEqualTo(Duration.ofSeconds(8));
        assertThat(QueueSender.backoff(1_000_000, 0)).isEqualTo(Duration.ofSeconds(4));
    }

    @Test
    void purchasesThatFailTogetherDoNotComeBackTogether() {
        protection.use(Set.of(Part.BACKOFF));

        List<Long> waits = waitsAfterTheFourthFailure();

        // Somewhere between four and eight seconds, and not all at the same moment.
        assertThat(waits).allMatch(millis -> millis > 3_000 && millis <= 8_000);
        assertThat(Collections.max(waits) - Collections.min(waits)).isGreaterThan(1_000);
    }

    @Test
    void withoutTheBackoffTheyAllComeBackAfterASecond() {
        protection.use(Set.of());

        assertThat(waitsAfterTheFourthFailure()).allMatch(millis -> millis <= 1_000);
    }

    @Test
    void theRateLimitSendsThreeAtOnceAndTheLongestWaitingFirst() {
        save("p1", "p2", "p3", "p4", "p5");
        db.sql("UPDATE sender.queued_purchase SET next_try_at = now() - INTERVAL '1 minute' WHERE id = 'p5'").update();

        sender.sendWhatIsDue();

        assertThat(POSTING.messages).hasSize(3).noneMatch(message -> message.contains("p3") || message.contains("p4"));
        sender.sendWhatIsDue();
        assertThat(POSTING.messages).hasSize(5);
    }

    @Test
    void withoutTheRateLimitEverythingIsSentAtOnce() {
        protection.use(EnumSet.of(Part.BACKOFF, Part.CIRCUIT_BREAKER));
        save("p1", "p2", "p3", "p4", "p5");

        sender.sendWhatIsDue();

        assertThat(POSTING.messages).hasSize(5);
    }

    @Test
    void theCircuitBreakerStopsTheQueue() {
        POSTING.willAnswer(503, 503, 503, 503, 503, 503);
        save("p1", "p2", "p3", "p4", "p5", "p6", "p7", "p8");

        // Three and three. After that five in a row have failed.
        sender.sendWhatIsDue();
        sender.sendWhatIsDue();
        sender.sendWhatIsDue();

        assertThat(POSTING.messages).hasSize(6);
        assertThat(queue.status().waiting()).isEqualTo(8);

        // The service is back. One test message finds that out, and then the rest may go.
        breaker.failed(CircuitBreaker.now() - CircuitBreaker.TEST_EVERY_MILLIS);
        sender.sendWhatIsDue();
        assertThat(POSTING.messages).hasSize(7);
        sender.sendWhatIsDue();
        assertThat(POSTING.messages).hasSize(8);
    }

    /** A no is an answer too, so the service is back. */
    @Test
    void aRefusalAlsoOpensTheWayAgain() {
        for (int i = 0; i < CircuitBreaker.FAILURES_IN_A_ROW; i++) {
            breaker.failed(CircuitBreaker.now() - CircuitBreaker.TEST_EVERY_MILLIS);
        }
        POSTING.willAnswer(400);
        save("p1", "p2", "p3");

        // One test message, and then the rest.
        sender.sendWhatIsDue();
        assertThat(POSTING.messages).hasSize(1);
        sender.sendWhatIsDue();
        assertThat(POSTING.messages).hasSize(3);
    }

    @Test
    void anEmptyQueueDoesNotUseUpTheTestMessage() {
        for (int i = 0; i < CircuitBreaker.FAILURES_IN_A_ROW; i++) {
            breaker.failed(CircuitBreaker.now() - CircuitBreaker.TEST_EVERY_MILLIS);
        }

        sender.sendWhatIsDue();

        assertThat(breaker.messagesAllowed(CircuitBreaker.now())).isEqualTo(1);
    }

    @Test
    void theStatusTellsHowLongTheOldestPurchaseHasWaited() {
        save("p1", "p2", "p3");
        db.sql("UPDATE sender.queued_purchase SET saved_at = now() - INTERVAL '5 seconds' WHERE id = 'p2'").update();
        db.sql("UPDATE sender.queued_purchase SET saved_at = now() - INTERVAL '1 hour' WHERE id = 'p3'").update();
        queue.answered("p3", State.CHARGED);

        assertThat(queue.status().waiting()).isEqualTo(2);
        assertThat(queue.status().oldestMillis()).isBetween(5_000L, 15_000L);
    }

    private List<Long> waitsAfterTheFourthFailure() {
        POSTING.willAnswer(Collections.nCopies(20, 503).toArray(Integer[]::new));
        List<String> ids = IntStream.range(0, 20).mapToObj(i -> "p" + i).toList();
        save(ids.toArray(String[]::new));
        db.sql("UPDATE sender.queued_purchase SET tries = 3").update();

        sender.sendWhatIsDue();

        return ids.stream().map(this::millisUntilNextTry).toList();
    }

    private void save(String... ids) {
        for (String id : ids) {
            assertThat(queue.save(new Purchase(id, "alice", "coffee-shop", 450))).isTrue();
        }
    }

    private void makeEverythingDue() {
        db.sql("UPDATE sender.queued_purchase SET next_try_at = now()").update();
    }

    private State state(String id) {
        return queue.find(id).orElseThrow().state();
    }

    private long millisUntilNextTry(String id) {
        return db.sql("SELECT EXTRACT(EPOCH FROM next_try_at - now()) * 1000 FROM sender.queued_purchase WHERE id = ?")
                .param(id).query(Long.class).single();
    }
}
