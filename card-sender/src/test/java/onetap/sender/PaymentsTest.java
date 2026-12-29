package onetap.sender;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

/** Paying over HTTP. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "posting.timeout=300ms")
@AutoConfigureRestTestClient
@Import(TestDatabase.class)
class PaymentsTest {

    private static final FakePostingService POSTING = new FakePostingService();
    private static final Purchase COFFEE = new Purchase("p1", "alice", "coffee-shop", 450);

    @Autowired
    RestTestClient http;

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
    }

    @Test
    void aPaymentIsSavedAndNothingIsSentYet() {
        assertThat(pay(COFFEE, 202)).isEqualTo(new Queued("p1", "alice", "coffee-shop", 450, State.WAITING, 0));

        assertThat(POSTING.messages).isEmpty();
        http.get().uri("/pay?id=p1").exchange().expectStatus().isOk();
        assertThat(waiting()).isEqualTo(1);
    }

    @Test
    void payingTwiceWithTheSameIdIsOnePayment() {
        pay(COFFEE, 202);
        pay(COFFEE, 202);

        assertThat(waiting()).isEqualTo(1);
    }

    @Test
    void theSameIdWithOtherDetailsIsRefused() {
        pay(COFFEE, 202);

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

    private Queued pay(Purchase purchase, int expectedStatus) {
        return http.post().uri("/pay").body(purchase).exchange().expectStatus().isEqualTo(expectedStatus)
                .returnResult(Queued.class).getResponseBody();
    }

    private int waiting() {
        return http.get().uri("/queue").exchange().expectStatus().isOk()
                .returnResult(SavedQueue.Status.class).getResponseBody().waiting();
    }
}
