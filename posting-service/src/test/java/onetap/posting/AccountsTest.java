package onetap.posting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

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
import org.springframework.test.web.servlet.client.RestTestClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@Import(TestDatabase.class)
class AccountsTest {

    @Autowired
    RestTestClient http;

    @Autowired
    Ledger ledger;

    @Autowired
    JdbcClient db;

    @BeforeEach
    void openAliceAndTheShop() {
        TestDatabase.clear(db);
        open("alice", 600).expectStatus().isCreated();
        open("coffee-shop", 0).expectStatus().isCreated();
    }

    @Test
    void anAccountStartsWithItsOpeningDeposit() {
        assertThat(balance("alice")).isEqualTo(600);
        assertThat(balance("coffee-shop")).isZero();
    }

    @Test
    void openingTheSameAccountAgainDoesNotDepositAgain() {
        open("alice", 600).expectStatus().isEqualTo(409);

        assertThat(balance("alice")).isEqualTo(600);
    }

    @Test
    void anAccountThatCannotGetItsDepositIsNotOpened() {
        open("bob", -1).expectStatus().isBadRequest();

        http.get().uri("/accounts/bob").exchange().expectStatus().isNotFound();
        http.get().uri("/accounts/bob/movements").exchange().expectStatus().isNotFound();
    }

    @Test
    void aNameThatIsTooLongOrEmptyIsRefused() {
        // Without a limit the database gives an error that looks like it is worth another try.
        open("x".repeat(9_000), 0).expectStatus().isBadRequest();
        open("", 0).expectStatus().isBadRequest();
    }

    @Test
    void movementsAreShownFromTheAccountsOwnSide() {
        buy("p1", "alice", "coffee-shop", "450").expectStatus().isOk();

        assertThat(ledger.movements("alice")).extracting(Movement::kind, Movement::otherAccount, Movement::cents)
                .containsExactly(tuple("DEPOSIT", "outside", 600L), tuple("PURCHASE", "coffee-shop", -450L));
        http.get().uri("/accounts/alice/movements").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$[1].kind").isEqualTo("PURCHASE")
                .jsonPath("$[1].purchaseId").isEqualTo("p1")
                .jsonPath("$[1].cents").isEqualTo(-450);
        assertThat(ledger.movements("coffee-shop")).extracting(Movement::purchaseId, Movement::otherAccount, Movement::cents)
                .containsExactly(tuple("p1", "alice", 450L));
    }

    @Test
    void aBadPurchaseIsRefusedAndNothingIsSaved() {
        buy("", "alice", "coffee-shop", "450").expectStatus().isBadRequest();
        buy("p1", "alice", "no-such-shop", "450").expectStatus().isBadRequest();
        buy("p1", "no-such-customer", "coffee-shop", "450").expectStatus().isBadRequest();
        buy("p1", "alice", "alice", "450").expectStatus().isBadRequest();
        buy("p1", "alice", "coffee-shop", "0").expectStatus().isBadRequest();
        buy("p1", "alice", "coffee-shop", "4.50").expectStatus().isBadRequest();
        buy("p1", "alice", "coffee-shop", "100000001").expectStatus().isBadRequest();
        buy("p".repeat(101), "alice", "coffee-shop", "450").expectStatus().isBadRequest();
        http.post().uri("/purchases").contentType(MediaType.APPLICATION_JSON).body("{\"id\": \"p1\"}")
                .exchange().expectStatus().isBadRequest();

        assertThat(balance("alice")).isEqualTo(600);
        // None of those used up the id.
        buy("p1", "alice", "coffee-shop", "450").expectStatus().isOk();
        assertThat(balance("alice")).isEqualTo(150);
    }

    @Test
    @Disabled("Bug 2 in BUGS.md")
    void theLedgersOwnAccountsCannotBuyOrSell() {
        buy("p1", "outside", "alice", "1000").expectStatus().isBadRequest();
        buy("p2", "fees", "alice", "1000").expectStatus().isBadRequest();
        buy("p3", "alice", "fees", "100").expectStatus().isBadRequest();
        buy("p4", "alice", "outside", "100").expectStatus().isBadRequest();

        assertThat(balance("alice")).isEqualTo(600);
        assertThat(balance("fees")).isZero();
    }

    @Test
    @Disabled("Bug 3 in BUGS.md")
    void halfAnEmojiDoesNotBecomeSomebodyElsesName() {
        open("bob?", 1000).expectStatus().isCreated();

        // A name that was cut off in the middle of an emoji.
        buy("p1", "bob\\ud83d", "coffee-shop", "450").expectStatus().isBadRequest();
        buy("p2\\ud83d", "alice", "coffee-shop", "450").expectStatus().isBadRequest();
        // A whole one is fine.
        buy("p3\\ud83d\\ude00", "alice", "coffee-shop", "450").expectStatus().isOk();
        buy("p3\\ud83d\\ude00", "alice", "coffee-shop", "450").expectStatus().isOk();

        assertThat(ledger.balance("bob?")).isEqualTo(1000);
        assertThat(balance("alice")).isEqualTo(150);
    }

    @Test
    @Disabled("Bug 5 in BUGS.md")
    void anAccountThatCouldNotBeUsedLaterIsNotOpened() {
        open("a/b", 1000).expectStatus().isBadRequest();
        open("a\\b", 1000).expectStatus().isBadRequest();
        // This emoji is two characters in a purchase, but one in the database.
        open("\uD83D\uDE00".repeat(51), 1000).expectStatus().isBadRequest();
        open("\uD83D\uDE00".repeat(50), 1000).expectStatus().isCreated();
        open(null, 1000).expectStatus().isBadRequest();
    }

    private RestTestClient.ResponseSpec open(String id, long openingCents) {
        return http.post().uri("/accounts").body(new Accounts.NewAccount(id, openingCents)).exchange();
    }

    private long balance(String id) {
        return http.get().uri("/accounts/" + id).exchange()
                .expectStatus().isOk()
                .returnResult(Accounts.Balance.class).getResponseBody().cents();
    }

    private RestTestClient.ResponseSpec buy(String id, String customer, String shop, String cents) {
        String json = """
                {"id": "%s", "customer": "%s", "shop": "%s", "cents": %s}
                """.formatted(id, customer, shop, cents);
        return http.post().uri("/purchases").contentType(MediaType.APPLICATION_JSON).body(json).exchange();
    }
}
