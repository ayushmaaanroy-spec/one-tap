package onetap.sender;

import static onetap.sender.FakePostingService.NO_REPLY;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;
import onetap.sender.Protection.Part;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {"posting.timeout=300ms", "queue.check-every=1h"})
@AutoConfigureRestTestClient
@Import(TestDatabase.class)
class OutagePageTest {

    private static final FakePostingService POSTING = new FakePostingService();
    private static final String RELOAD = "http-equiv=\"refresh\"";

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
    void oneVisit() {
        db.sql("TRUNCATE sender.saved_balance").update();
        breaker.answered();
        protection.use(EnumSet.allOf(Part.class));

        POSTING.willAnswer();
        POSTING.willShow("/demo/outage", """
                {"state": "WORKING", "crashes": 0, "turnedAway": 0}
                """);
        POSTING.willShow("/accounts/weak-v1/movements", """
                [{"kind": "DEPOSIT", "cents": 5000}, {"kind": "PURCHASE", "purchaseId": "c1", "cents": -450}]
                """);
        POSTING.willShow("/accounts/safe-v1", """
                {"id": "safe-v1", "cents": 4100}
                """);
    }

    @Test
    void aNewVisitOpensTwoAccountsWithTheSameMoney() {
        http.get().uri("/outage").exchange()
                .expectStatus().is3xxRedirection()
                .expectHeader().valueMatches("Location", ".*/outage/visit\\?id=.+");

        assertThat(POSTING.messages)
                .anyMatch(message -> message.contains("\"weak-") && message.contains("5000"))
                .anyMatch(message -> message.contains("\"safe-") && message.contains("5000"));
    }

    @Test
    void whileEverythingWorksThePageShowsLiveBalancesAndStandsStill() {
        String page = page();

        assertThat(page).containsSubsequence("is working", "Without protection", "$45.50", "With protection", "$41.00");
        assertThat(page).doesNotContain(RELOAD, "Last saved balance");
    }

    @Test
    void duringAnOutageItShowsTheLastSavedBalanceAndLoadsItselfAgain() {
        page(); // Saves the balance.
        POSTING.willAnswer(503, 503);
        POSTING.willShow("/demo/outage", """
                {"state": "DOWN", "crashes": 0, "turnedAway": 0}
                """);

        String page = page();

        assertThat(page).containsSubsequence(RELOAD, "is down", "Without protection", "No answer",
                "With protection", "$41.00", "Last saved balance, from ", " UTC, ", " seconds ago.");
        assertThat(page).doesNotContain("$0.00");
    }

    @Test
    void itLoadsItselfAgainWhileTheServiceIsRecovering() {
        POSTING.willShow("/demo/outage", """
                {"state": "RECOVERING", "crashes": 0, "turnedAway": 0}
                """);

        assertThat(page()).contains("is recovering", RELOAD);
    }

    @Test
    void itLoadsItselfAgainWhileTheBalanceIsNotLive() {
        page();
        POSTING.willAnswer(200, 503, 200); // Only the question about the balance fails.

        assertThat(page()).contains("is working", "Last saved balance", RELOAD);
    }

    /** Not the simulation this time. Nobody answers at all. */
    @Test
    void aServiceThatIsReallyStoppedIsDownToo() {
        page();
        POSTING.willAnswer(NO_REPLY, NO_REPLY, NO_REPLY);

        assertThat(page()).contains("is down", "No answer", "Last saved balance");
    }

    @Test
    void theButtonStopsTheServiceForTwentySeconds() {
        submit("/outage/start", "id=v1").expectStatus().is3xxRedirection();

        assertThat(POSTING.messages).singleElement().asString()
                .startsWith("POST /demo/outage?slowSeconds=0&downSeconds=20 ");
    }

    @Test
    void anUnknownVisitIsNotFound() {
        POSTING.willAnswer(404);

        http.get().uri("/outage/visit?id=nobody").exchange().expectStatus().isNotFound();
    }

    @Test
    void withoutEvenASavedBalanceThePageSaysWhy() {
        POSTING.willAnswer(503, 503);

        assertThat(http.get().uri("/outage/visit?id=v1").exchange().expectStatus().isEqualTo(503)
                .returnResult(String.class).getResponseBody()).contains("not answering");
    }

    private RestTestClient.ResponseSpec submit(String address, String form) {
        return http.post().uri(address).contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).exchange();
    }

    private String page() {
        return http.get().uri("/outage/visit?id=v1").exchange().expectStatus().isOk()
                .returnResult(String.class).getResponseBody();
    }
}
