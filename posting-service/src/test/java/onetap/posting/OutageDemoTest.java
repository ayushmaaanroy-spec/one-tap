package onetap.posting;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.client.RestTestClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ActiveProfiles("demo")
@Import(TestDatabase.class)
class OutageDemoTest {

    private static final Purchase COFFEE = new Purchase("p1", "alice", "coffee-shop", 450);

    @Autowired
    RestTestClient http;

    @Autowired
    Ledger ledger;

    @Autowired
    JdbcClient db;

    @BeforeEach
    void aliceStartsWithSixDollars() {
        TestDatabase.clear(db);
        ledger.openAccount("alice");
        ledger.openAccount("coffee-shop");
        ledger.deposit("alice", 600);
    }

    /** The other test classes use the same running service. */
    @AfterEach
    void endTheOutage() {
        startOutage(0, 0);
    }

    @Test
    void whileItIsDownNothingIsChargedOrShown() {
        startOutage(0, 60);

        http.post().uri("/purchases").body(COFFEE).exchange().expectStatus().isEqualTo(503);
        http.get().uri("/accounts/alice").exchange().expectStatus().isEqualTo(503);

        assertThat(ledger.balance("alice")).isEqualTo(600);
    }

    @Test
    void whileItIsSlowTheMoneyMovesButTheReplyIsLate() {
        startOutage(60, 0);

        long start = System.nanoTime();
        http.post().uri("/purchases").body(COFFEE).exchange().expectStatus().isOk();
        long millis = (System.nanoTime() - start) / 1_000_000;

        assertThat(millis).isGreaterThanOrEqualTo(OutageFilter.SLOW_MILLIS);
        assertThat(ledger.balance("alice")).isEqualTo(150);
    }

    @Test
    void theControlsStillWorkWhileItIsDown() {
        startOutage(0, 60);

        assertThat(status()).isEqualTo(new OutageDemo.Status(Outage.State.DOWN, 0, 0));
        startOutage(0, 0);
        assertThat(status()).isEqualTo(new OutageDemo.Status(Outage.State.WORKING, 0, 0));
    }

    private void startOutage(int slowSeconds, int downSeconds) {
        http.post().uri("/demo/outage?slowSeconds={slow}&downSeconds={down}", slowSeconds, downSeconds)
                .exchange().expectStatus().isOk();
    }

    private OutageDemo.Status status() {
        return http.get().uri("/demo/outage").exchange().expectStatus().isOk()
                .returnResult(OutageDemo.Status.class).getResponseBody();
    }
}
