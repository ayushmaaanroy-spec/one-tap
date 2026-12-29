package onetap.sender;

import static onetap.sender.FakePostingService.NO_REPLY;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;
import java.util.List;
import java.util.regex.Pattern;
import onetap.sender.OutagePage.Coffee;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

/** The queue is not checked by itself here, so a saved coffee stays where it is. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {"posting.timeout=300ms", "posting.first-wait=1ms", "queue.check-every=1h"})
@AutoConfigureRestTestClient
@Import(TestDatabase.class)
class OutagePageTest {

    private static final FakePostingService POSTING = new FakePostingService();
    private static final String RELOAD = "http-equiv=\"refresh\"";

    @Autowired
    RestTestClient http;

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
    void oneVisitWithOneCoffee() {
        db.sql("TRUNCATE sender.queued_purchase, sender.saved_balance").update();
        breaker.answered();
        protection.use(EnumSet.allOf(Part.class));
        queue.save(new Purchase("c1", "safe-v1", "coffee-shop", 450));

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
        queue.answered("c1", State.CHARGED);

        String page = page();

        assertThat(page).containsSubsequence("is working", "Without protection", "$45.50", "With protection", "$41.00",
                "Charged", "Charged");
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
                "With protection", "$41.00", "Last saved balance, from ", " UTC, ", " seconds ago.",
                "Saved, sent 0 times so far");
        assertThat(page).doesNotContain("$0.00");
    }

    @Test
    void itLoadsItselfAgainWhileACoffeeIsStillWaiting() {
        assertThat(page()).contains("is working", RELOAD);
    }

    @Test
    void itLoadsItselfAgainWhileTheServiceIsRecovering() {
        queue.answered("c1", State.CHARGED);
        POSTING.willShow("/demo/outage", """
                {"state": "RECOVERING", "crashes": 0, "turnedAway": 0}
                """);

        assertThat(page()).contains("is recovering", RELOAD);
    }

    @Test
    void itLoadsItselfAgainWhileTheBalanceIsNotLive() {
        queue.answered("c1", State.CHARGED);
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
    void itShowsOnlyThisVisitsCoffeesTheNewestFirst() {
        queue.answered("c1", State.CHARGED);
        queue.save(new Purchase("c2", "safe-v1", "coffee-shop", 450));
        queue.save(new Purchase("c3", "safe-v2", "coffee-shop", 450));

        String page = page();

        assertThat(page).containsSubsequence("<td>2</td>", "Lost", "Saved", "<td>1</td>", "Charged", "Charged");
        assertThat(page).doesNotContain("<td>3</td>");
    }

    /** So a second click on Buy is the same purchase, and the next page buys a new one. */
    @Test
    void everyPageCarriesItsOwnPurchaseId() {
        String first = purchaseIdOn(page());

        assertThat(first).isNotBlank().isNotEqualTo(purchaseIdOn(page()));
    }

    @Test
    void theSameCoffeesAreComparedOnBothSides() {
        List<Queued> bought = List.of(coffee("c1", State.CHARGED, 1), coffee("c2", State.CHARGED, 4),
                coffee("c3", State.WAITING, 1), coffee("c4", State.REFUSED, 1));
        var movements = List.of(new StatementLine.Movement("DEPOSIT", null, 5000),
                new StatementLine.Movement("PURCHASE", "c1", -450),
                new StatementLine.Movement("PURCHASE", "c3", -450),
                new StatementLine.Movement("PURCHASE", "c3", -450),
                new StatementLine.Movement("OVERDRAFT_FEE", "c4", -500));

        assertThat(OutagePage.coffees(bought, movements)).containsExactly(
                new Coffee(4, "Lost", "Refused", true),
                new Coffee(3, "Charged 2 times", "Saved, sent 1 time so far", false),
                new Coffee(2, "Lost", "Charged", true),
                new Coffee(1, "Charged", "Charged", false));
        assertThat(OutagePage.coffees(bought, null)).allMatch(coffee -> coffee.withoutProtection().equals("No answer"));
    }

    @Test
    void buyingSavesTheCoffeeOnOneSideAndSendsItOnTheOther() {
        POSTING.willAnswer(503, 503, 503, 503, 503);

        submit("/outage/buy", "id=v1&purchaseId=c2")
                .expectStatus().is3xxRedirection()
                .expectHeader().valueMatches("Location", ".*/outage/visit\\?id=v1");

        assertThat(queue.find("c2").orElseThrow()).isEqualTo(new Queued("c2", "safe-v1", "coffee-shop", 450, State.WAITING, 0));
        assertThat(POSTING.messages).hasSize(5).allMatch(message ->
                message.startsWith("POST /demo/double-charge ") && message.contains("c2") && message.contains("weak-v1"));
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

    private static Queued coffee(String id, State state, int tries) {
        return new Queued(id, "safe-v1", "coffee-shop", 450, state, tries);
    }

    private static String purchaseIdOn(String page) {
        // The visit id comes right before it, in the same form.
        var ids = Pattern.compile("name=\"id\" value=\"v1\">\\s*<input type=\"hidden\" name=\"purchaseId\" value=\"([^\"]*)\"")
                .matcher(page);
        assertThat(ids.find()).isTrue();
        return ids.group(1);
    }

    private RestTestClient.ResponseSpec submit(String address, String form) {
        return http.post().uri(address).contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).exchange();
    }

    private String page() {
        return http.get().uri("/outage/visit?id=v1").exchange().expectStatus().isOk()
                .returnResult(String.class).getResponseBody();
    }
}
