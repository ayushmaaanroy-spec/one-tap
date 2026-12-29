package onetap.sender;

import static onetap.sender.FakePostingService.NO_REPLY;
import static org.assertj.core.api.Assertions.assertThat;

import onetap.sender.SavedQueue.State;
import org.junit.jupiter.api.BeforeEach;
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
    JdbcClient db;

    @DynamicPropertySource
    static void useTheFake(DynamicPropertyRegistry properties) {
        properties.add("posting.url", POSTING::url);
    }

    @BeforeEach
    void emptyQueue() {
        db.sql("DELETE FROM sender.queued_purchase").update();
        POSTING.willAnswer();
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
        assertThat(millisUntilNextTry("p1")).isBetween(500L, 1_000L);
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

    @Test
    void theStatusTellsHowLongTheOldestPurchaseHasWaited() {
        save("p1", "p2", "p3");
        db.sql("UPDATE sender.queued_purchase SET saved_at = now() - INTERVAL '5 seconds' WHERE id = 'p2'").update();
        db.sql("UPDATE sender.queued_purchase SET saved_at = now() - INTERVAL '1 hour' WHERE id = 'p3'").update();
        queue.answered("p3", State.CHARGED);

        assertThat(queue.status().waiting()).isEqualTo(2);
        assertThat(queue.status().oldestMillis()).isBetween(5_000L, 15_000L);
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
