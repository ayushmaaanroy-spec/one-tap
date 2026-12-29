package onetap.sender;

import static onetap.sender.FakePostingService.NO_REPLY;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {"posting.timeout=300ms", "posting.first-wait=50ms"})
@AutoConfigureRestTestClient
@Import(TestDatabase.class)
class CardSenderTest {

    private static final FakePostingService POSTING = new FakePostingService();

    @Autowired
    RestTestClient http;

    @DynamicPropertySource
    static void useTheFake(DynamicPropertyRegistry properties) {
        properties.add("posting.url", POSTING::url);
    }

    @BeforeEach
    void answerEverything() {
        POSTING.willAnswer();
    }

    @Test
    void ifTheReplyComesBackItIsSentOnce() {
        Result result = send(coffee(0, false), 200);

        assertThat(result.messagesSent()).isEqualTo(1);
        assertThat(result.confirmed()).isTrue();
        assertThat(POSTING.messages).singleElement().asString()
                .startsWith("POST /purchases ").contains(result.purchaseId(), "alice", "coffee-shop", "450");
    }

    @Test
    void ifNoReplyComesBackTheSameMessageIsSentAgain() {
        POSTING.willAnswer(NO_REPLY, NO_REPLY, 200);

        Result result = send(coffee(0, false), 200);

        assertThat(result.messagesSent()).isEqualTo(3);
        assertThat(POSTING.messages).hasSize(3);
        // All three are identical, so they all carry the same id.
        assertThat(POSTING.messages).containsOnly(POSTING.messages.getFirst());
    }

    @Test
    void aServerErrorIsTriedAgain() {
        POSTING.willAnswer(500, 503, 200);

        assertThat(send(coffee(0, false), 200).messagesSent()).isEqualTo(3);
    }

    @Test
    void aRefusalIsPassedOnAndNotTriedAgain() {
        POSTING.willAnswer(409);

        http.post().uri("/send").body(coffee(0, false)).exchange().expectStatus().isEqualTo(409);
        assertThat(POSTING.messages).hasSize(1);
    }

    @Test
    void afterFiveMessagesItGivesUpAndSaysItDoesNotKnow() {
        POSTING.willAnswer(500, 500, 500, 500, 500);

        Result result = send(coffee(0, false), 504);

        assertThat(result.confirmed()).isFalse();
        assertThat(POSTING.messages).hasSize(5);
        // The waits are 50, 100, 200 and 400 milliseconds. This is the last one.
        long lastWait = POSTING.arrivedAtNanos.get(4) - POSTING.arrivedAtNanos.get(3);
        assertThat(lastWait / 1_000_000).isGreaterThanOrEqualTo(400);
    }

    @Test
    void theDemoCanLoseRepliesOnPurpose() {
        Result result = send(coffee(2, true), 200);

        // The posting service answered all three. The sender only looked at the last one.
        assertThat(result.messagesSent()).isEqualTo(3);
        assertThat(POSTING.messages).hasSize(3).allMatch(message -> message.startsWith("POST /demo/double-charge "));
    }

    @Test
    void twoPurchasesGetDifferentIds() {
        assertThat(send(coffee(0, false), 200).purchaseId())
                .isNotEqualTo(send(coffee(0, false), 200).purchaseId());
    }

    @Test
    void anOrderThatAlreadyHasAnIdKeepsIt() {
        assertThat(send(new Order("click-1", "alice", "coffee-shop", 450, 0, false), 200).purchaseId())
                .isEqualTo("click-1");
    }

    @Test
    void anAmountThatIsNotWholeCentsIsRefused() {
        http.post().uri("/send").contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"customer": "alice", "shop": "coffee-shop", "cents": 4.50, "loseReplies": 0, "withBug": false}
                        """)
                .exchange().expectStatus().isBadRequest();

        assertThat(POSTING.messages).isEmpty();
    }

    private static Order coffee(int loseReplies, boolean withBug) {
        return new Order(null, "alice", "coffee-shop", 450, loseReplies, withBug);
    }

    private Result send(Order order, int expectedStatus) {
        return http.post().uri("/send").body(order).exchange()
                .expectStatus().isEqualTo(expectedStatus)
                .returnResult(Result.class).getResponseBody();
    }
}
