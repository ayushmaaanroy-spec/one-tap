package onetap.sender;

import static org.assertj.core.api.Assertions.assertThat;

import onetap.sender.Protection.Part;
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

    @Autowired
    Protection protection;

    @Test
    void allOfTheProtectionIsOn() {
        assertThat(Part.values()).allMatch(protection::has);
    }

    @Test
    void withoutTheDemoProfileNobodyCanSwitchTheProtectionOff() {
        http.post().uri("/demo/protection?parts=").exchange().expectStatus().isNotFound();
    }
}
