package onetap.sender;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.regex.Pattern;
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

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "posting.first-wait=1ms")
@AutoConfigureRestTestClient
@Import(TestDatabase.class)
class DemoPageTest {

    private static final FakePostingService POSTING = new FakePostingService();

    @Autowired
    RestTestClient http;

    @DynamicPropertySource
    static void useTheFake(DynamicPropertyRegistry properties) {
        properties.add("posting.url", POSTING::url);
    }

    @BeforeEach
    void oneVisitWithADoubleCharge() {
        POSTING.willAnswer();
        POSTING.willShow("/accounts/bug-v1/movements", """
                [{"kind": "DEPOSIT", "cents": 600},
                 {"kind": "PURCHASE", "purchaseId": "abcd1234", "cents": -450},
                 {"kind": "PURCHASE", "purchaseId": "abcd1234", "cents": -450},
                 {"kind": "OVERDRAFT_FEE", "purchaseId": "abcd1234", "cents": -500}]
                """);
        POSTING.willShow("/accounts/fix-v1/movements", """
                [{"kind": "DEPOSIT", "cents": 600},
                 {"kind": "PURCHASE", "purchaseId": "wxyz9876", "cents": -450}]
                """);
        POSTING.willShow("/repair?customer=bug-v1", """
                [{"kind": "REVERSAL", "purchaseId": "abcd1234", "cents": 450},
                 {"kind": "FEE_REFUND", "purchaseId": "abcd1234", "cents": 500}]
                """);
    }

    @Test
    void aNewVisitOpensTwoAccountsWithTheSameMoney() {
        // The shop is already open from an earlier visit.
        POSTING.willAnswer(201, 201, 409);

        http.get().uri("/").exchange()
                .expectStatus().is3xxRedirection()
                .expectHeader().valueMatches("Location", ".*/visit\\?id=.+");

        assertThat(sentTo("/accounts"))
                .anyMatch(message -> message.contains("\"bug-") && message.contains("600"))
                .anyMatch(message -> message.contains("\"fix-") && message.contains("600"))
                .anyMatch(message -> message.contains("\"coffee-shop\""));
    }

    @Test
    void thePageShowsBothSides() {
        String page = page("/visit?id=v1");

        assertThat(page).containsSubsequence("Without the fix", "-$8.00", "Same coffee, charged again", "abcd",
                "Overdraft fee", "With the fix", "$1.50", "wxyz");
        assertThat(page).doesNotContain("Put the money back");
    }

    @Test
    void theDryRunShowsThePlanAndDoesNotRepair() {
        String page = page("/visit?id=v1&check=true");

        assertThat(page).contains("Put back the extra coffee, $4.50", "Refund the overdraft fee, $5.00",
                "Put the money back");
        assertThat(sentTo("/repair?customer=bug-v1")).isEmpty();
    }

    @Test
    void theRepairButtonRepairsOnlyTheSideWithTheBug() {
        submit("/repair", "id=v1").expectStatus().is3xxRedirection();

        assertThat(POSTING.messages).singleElement().asString().startsWith("POST /repair?customer=bug-v1 ");
    }

    /** So a second click on Buy is the same purchase, and the next page buys a new one. */
    @Test
    void everyPageCarriesItsOwnPurchaseId() {
        String first = purchaseIdOn(page("/visit?id=v1"));

        assertThat(first).isNotBlank().isNotEqualTo(purchaseIdOn(page("/visit?id=v1")));
    }

    @Test
    void buyingSendsTheSameOrderToBothSides() {
        submit("/buy", "id=v1&purchaseId=click-1&loseReplies=1").expectStatus().is3xxRedirection();

        assertThat(sentTo("/demo/double-charge")).hasSize(2)
                .allMatch(message -> message.contains("bug-v1") && message.contains("450"));
        assertThat(sentTo("/purchases")).hasSize(2)
                .allMatch(message -> message.contains("fix-v1") && message.contains("450"));
        // The id comes from the page, so a second click would send the same one.
        assertThat(POSTING.messages).allMatch(message -> message.contains("click-1"));
    }

    /** What happened is kept in a session. Its id belongs in a cookie, not in an address somebody can copy. */
    @Test
    void theSessionIdIsNotInTheAddress() {
        submit("/buy", "id=v1&purchaseId=click-1&loseReplies=0")
                .expectHeader().valueMatches("Location", ".*/visit\\?id=v1");
    }

    @Test
    void afterBuyingThePageSaysWhatHappened() {
        POSTING.willAnswer(500); // Only the first message to the side with the bug fails.
        String cookie = submit("/buy", "id=v1&purchaseId=click-1&loseReplies=0")
                .returnResult(String.class).getResponseHeaders().getFirst("Set-Cookie").split(";")[0];

        String page = http.get().uri("/visit?id=v1").header("Cookie", cookie).exchange()
                .returnResult(String.class).getResponseBody();

        assertThat(page).containsSubsequence("2 messages sent.", "The last reply arrived.",
                "With the fix", "1 message sent.", "The last reply arrived.");
    }

    @Test
    void anUnknownVisitIsNotFound() {
        POSTING.willAnswer(404);
        http.get().uri("/visit?id=nobody").exchange().expectStatus().isNotFound();

        POSTING.willAnswer(400);
        submit("/buy", "id=nobody&purchaseId=click-1&loseReplies=0").expectStatus().isNotFound();
    }

    @Test
    void ifThePostingServiceDoesNotAnswerThePageSaysSo() {
        POSTING.willAnswer(503);

        String page = http.get().uri("/visit?id=v1").exchange().expectStatus().isEqualTo(503)
                .returnResult(String.class).getResponseBody();

        assertThat(page).contains("not answering");
    }

    @Test
    void theStatementMarksTheExtraChargeAndShowsMinusAndPlus() {
        var lines = StatementLine.from(List.of(
                new StatementLine.Movement("PURCHASE", "abcd1234", -450),
                new StatementLine.Movement("PURCHASE", "abcd1234", -450),
                new StatementLine.Movement("REVERSAL", "abcd1234", 450)));

        assertThat(lines).containsExactly(
                new StatementLine("Coffee", "abcd", "-$4.50", "-$4.50", false),
                new StatementLine("Same coffee, charged again", "abcd", "-$4.50", "-$9.00", true),
                new StatementLine("Extra coffee put back", "abcd", "$4.50", "-$4.50", false));
    }

    @Test
    void moneyIsWrittenWithTwoDecimals() {
        assertThat(StatementLine.dollars(5)).isEqualTo("$0.05");
        assertThat(StatementLine.dollars(-1234)).isEqualTo("-$12.34");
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

    private String page(String address) {
        return http.get().uri(address).exchange().expectStatus().isOk()
                .returnResult(String.class).getResponseBody();
    }

    private static List<String> sentTo(String address) {
        return POSTING.messages.stream().filter(message -> message.startsWith("POST " + address + " ")).toList();
    }
}
