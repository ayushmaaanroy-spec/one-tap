package onetap.sender;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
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

    private String page(String address) {
        return http.get().uri(address).exchange().expectStatus().isOk()
                .returnResult(String.class).getResponseBody();
    }

    private static List<String> sentTo(String address) {
        return POSTING.messages.stream().filter(message -> message.startsWith("POST " + address + " ")).toList();
    }
}
