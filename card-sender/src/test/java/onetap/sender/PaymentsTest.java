package onetap.sender;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;
import onetap.sender.Protection.Part;
import onetap.sender.SavedQueue.Queued;
import onetap.sender.SavedQueue.State;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

/** Paying over HTTP, with the queue checked by itself as usual. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "posting.timeout=300ms")
@AutoConfigureRestTestClient
@ActiveProfiles("demo")
@Import(TestDatabase.class)
class PaymentsTest {

    private static final FakePostingService POSTING = new FakePostingService();
    private static final Purchase COFFEE = new Purchase("p1", "alice", "coffee-shop", 450);

    @Autowired
    RestTestClient http;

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
    void nothingIsSaved() {
        db.sql("TRUNCATE sender.queued_purchase").update();
        POSTING.willAnswer();
        breaker.answered();
        protection.use(EnumSet.allOf(Part.class));
    }

    @Test
    void aPaymentIsAcceptedDuringAnOutageAndChargedAfterwards() throws InterruptedException {
        POSTING.willAnswer(503);

        assertThat(pay(COFFEE, 202)).isEqualTo(new Queued("p1", "alice", "coffee-shop", 450, State.WAITING, 0));

        Queued payment = waitUntilAnswered("p1");
        assertThat(payment.state()).isEqualTo(State.CHARGED);
        assertThat(payment.tries()).isEqualTo(2);
    }

    /** A sender that was stopped finds the purchase in the database, just like this. */
    @Test
    void aPurchaseThatWasSavedBeforeARestartIsStillSent() throws InterruptedException {
        db.sql("""
                INSERT INTO sender.queued_purchase (id, customer, shop, cents, tries)
                VALUES ('old', 'alice', 'coffee-shop', 450, 3)
                """).update();

        assertThat(waitUntilAnswered("old").state()).isEqualTo(State.CHARGED);
    }

    @Test
    void payingTwiceWithTheSameIdIsOnePayment() throws InterruptedException {
        pay(COFFEE, 202);
        waitUntilAnswered("p1");

        assertThat(pay(COFFEE, 202).state()).isEqualTo(State.CHARGED);
        assertThat(POSTING.messages).hasSize(1);
    }

    @Test
    void theSameIdWithOtherDetailsIsRefused() throws InterruptedException {
        pay(COFFEE, 202);
        waitUntilAnswered("p1");

        http.post().uri("/pay").body(new Purchase("p1", "alice", "coffee-shop", 999))
                .exchange().expectStatus().isEqualTo(409);
    }

    @Test
    void aPaymentThatCannotBeRightIsNotSaved() {
        http.post().uri("/pay").body(new Purchase(null, "alice", "coffee-shop", 450)).exchange().expectStatus().isBadRequest();
        http.post().uri("/pay").body(new Purchase("p2", null, "coffee-shop", 450)).exchange().expectStatus().isBadRequest();
        http.post().uri("/pay").body(new Purchase("p2", "alice", null, 450)).exchange().expectStatus().isBadRequest();
        http.post().uri("/pay").body(new Purchase("p2", "alice", "coffee-shop", 0)).exchange().expectStatus().isBadRequest();

        http.get().uri("/pay?id=p2").exchange().expectStatus().isNotFound();
    }

    @Test
    void theOutageTestCanSwitchPartsOff() {
        http.post().uri("/demo/protection?parts=").exchange().expectStatus().isOk();
        assertThat(protection.has(Part.BACKOFF)).isFalse();

        http.post().uri("/demo/protection?parts=BACKOFF").exchange().expectStatus().isOk();
        assertThat(protection.has(Part.BACKOFF)).isTrue();
    }

    private Queued pay(Purchase purchase, int expectedStatus) {
        return http.post().uri("/pay").body(purchase).exchange().expectStatus().isEqualTo(expectedStatus)
                .returnResult(Queued.class).getResponseBody();
    }

    private Queued waitUntilAnswered(String id) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            Queued payment = http.get().uri("/pay?id={id}", id).exchange().expectStatus().isOk()
                    .returnResult(Queued.class).getResponseBody();
            if (payment.state() != State.WAITING) {
                return payment;
            }
            Thread.sleep(100);
        }
        throw new AssertionError(id + " was not answered within ten seconds");
    }
}
