package onetap.sender;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.List;
import onetap.sender.Balances.Balance;
import onetap.sender.Protection.Part;
import onetap.sender.SavedQueue.Queued;
import onetap.sender.SavedQueue.State;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

/** Paying and asking for a balance over HTTP, with the queue checked by itself as usual. */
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
        db.sql("TRUNCATE sender.queued_purchase, sender.saved_balance").update();
        POSTING.willAnswer();
        POSTING.willShow("/accounts/alice", """
                {"id": "alice", "cents": 150}
                """);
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

    /** 101 characters, a zero character, and half an emoji. The database would refuse or change them. */
    @Test
    @Disabled("Bug 8 in BUGS.md")
    void aNameThatCannotBeSavedIsRefused() {
        for (String name : List.of("x".repeat(101), "a\\u0000b", "a\\ud83db")) {
            payRaw(name, "alice").expectStatus().isBadRequest();
            payRaw("p2", name).expectStatus().isBadRequest();
        }

        assertThat(db.sql("SELECT COUNT(*) FROM sender.queued_purchase").query(Long.class).single()).isZero();
        payRaw("a\\ud83d\\ude00", "alice").expectStatus().isAccepted(); // A whole emoji is fine.
    }

    @Test
    void aBalanceIsLiveWhenThePostingServiceAnswers() {
        Balance balance = balance();

        assertThat(balance.cents()).isEqualTo(150);
        assertThat(balance.live()).isTrue();
        assertThat(balance.at()).isCloseTo(OffsetDateTime.now(), within(5, ChronoUnit.SECONDS));
    }

    @Test
    void duringAnOutageItIsTheLastSavedOneWithItsTime() {
        Balance before = balance();
        POSTING.willAnswer(503);

        Balance during = balance();

        assertThat(during.cents()).isEqualTo(150);
        assertThat(during.live()).isFalse();
        assertThat(during.at()).isCloseTo(before.at(), within(1, ChronoUnit.MILLIS));
    }

    @Test
    void aNewerBalanceReplacesTheSavedOne() {
        balance();
        POSTING.willShow("/accounts/alice", """
                {"id": "alice", "cents": -300}
                """);
        balance();
        POSTING.willAnswer(503);

        assertThat(balance().cents()).isEqualTo(-300);
    }

    /** Two answers can arrive in the wrong order. */
    @Test
    void anOlderBalanceDoesNotReplaceANewerOne() {
        saveBalance("alice", 999, "1 minute");
        balance();
        POSTING.willAnswer(503);

        assertThat(balance().cents()).isEqualTo(999);
    }

    @Test
    void withoutASavedBalanceItSaysThatItCannotTell() {
        saveBalance("bob", 999, "0 minutes");
        POSTING.willAnswer(503);
        http.get().uri("/balance/alice").exchange().expectStatus().isEqualTo(503);
    }

    /** Half an answer, a page from something else, an empty answer, and a redirect. */
    @Test
    @Disabled("Bug 9 in BUGS.md")
    void anAnswerThatIsNotABalanceShowsTheLastSavedOne() {
        balance();
        for (String answer : List.of("{\"id\": \"alice\", \"cen", "<html>Sign in</html>", "{\"status\": \"UP\"}", "")) {
            POSTING.willShow("/accounts/alice", answer);
            assertThat(balance().cents()).isEqualTo(150);
            assertThat(balance().live()).isFalse();
            breaker.answered(); // Five failures in a row would stop the questions.
        }

        POSTING.willAnswer(302);
        assertThat(balance().live()).isFalse();
    }

    @Test
    void anAccountThatDoesNotExistIsNotAnOutage() {
        balance();
        POSTING.willAnswer(404);

        http.get().uri("/balance/alice").exchange().expectStatus().isNotFound();
    }

    /** "No such account" is an answer too, so the service is back. */
    @Test
    void anAccountThatDoesNotExistAlsoOpensTheWayAgain() {
        for (int i = 0; i < CircuitBreaker.FAILURES_IN_A_ROW; i++) {
            breaker.failed(CircuitBreaker.now() - CircuitBreaker.TEST_EVERY_MILLIS);
        }
        POSTING.willAnswer(404);
        http.get().uri("/balance/alice").exchange().expectStatus().isNotFound();

        assertThat(balance().live()).isTrue();
    }

    @Test
    void whileTheCircuitBreakerIsOpenTheSavedBalanceIsShownWithoutAsking() {
        balance();
        for (int i = 0; i < CircuitBreaker.FAILURES_IN_A_ROW; i++) {
            breaker.failed(CircuitBreaker.now() + 60_000);
        }

        assertThat(balance().live()).isFalse();
        assertThat(POSTING.messages).hasSize(1);
    }

    @Test
    void questionsAboutABalanceAlsoCountForTheCircuitBreaker() {
        balance();
        POSTING.willAnswer(503, 503, 503, 503, 503);
        for (int i = 0; i < 6; i++) {
            assertThat(balance().live()).isFalse();
        }
        assertThat(POSTING.messages).hasSize(5);

        breaker.failed(CircuitBreaker.now() - CircuitBreaker.TEST_EVERY_MILLIS); // The next test message is due now.
        assertThat(balance().live()).isTrue();
        assertThat(balance().live()).isTrue();
    }

    @Test
    void theOutageTestCanSwitchPartsOff() {
        balance();
        http.post().uri("/demo/protection?parts=BACKOFF,RATE_LIMIT").exchange().expectStatus().isOk();
        POSTING.willAnswer(503);

        http.get().uri("/balance/alice").exchange().expectStatus().isEqualTo(503);
        assertThat(protection.has(Part.BACKOFF)).isTrue();
        assertThat(protection.has(Part.CIRCUIT_BREAKER)).isFalse();

        http.post().uri("/demo/protection?parts=").exchange().expectStatus().isOk();
        assertThat(protection.has(Part.BACKOFF)).isFalse();
    }

    private void saveBalance(String account, long cents, String fromNow) {
        db.sql("INSERT INTO sender.saved_balance (account, cents, saved_at) VALUES (?, ?, now() + ?::INTERVAL)")
                .param(account).param(cents).param(fromNow).update();
    }

    private Queued pay(Purchase purchase, int expectedStatus) {
        return http.post().uri("/pay").body(purchase).exchange().expectStatus().isEqualTo(expectedStatus)
                .returnResult(Queued.class).getResponseBody();
    }

    private RestTestClient.ResponseSpec payRaw(String id, String customer) {
        return http.post().uri("/pay").contentType(MediaType.APPLICATION_JSON).body("""
                {"id": "%s", "customer": "%s", "shop": "coffee-shop", "cents": 450}
                """.formatted(id, customer)).exchange();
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

    private Balance balance() {
        return http.get().uri("/balance/alice").exchange().expectStatus().isOk()
                .returnResult(Balance.class).getResponseBody();
    }
}
