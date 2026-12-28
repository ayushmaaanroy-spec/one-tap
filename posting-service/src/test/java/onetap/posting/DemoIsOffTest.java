package onetap.posting;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.client.RestTestClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@Import(TestDatabase.class)
class DemoIsOffTest {

    @Autowired
    RestTestClient http;

    @Test
    void withoutTheDemoProfileTheBugCannotBeReached() {
        http.post().uri("/demo/double-charge")
                .body(new Purchase("p1", "alice", "coffee-shop", 450))
                .exchange()
                .expectStatus().isNotFound();
    }

    @Test
    void withoutTheDemoProfileNobodyCanStartAnOutage() {
        http.post().uri("/demo/outage?slowSeconds=0&downSeconds=60").exchange().expectStatus().isNotFound();
    }
}
