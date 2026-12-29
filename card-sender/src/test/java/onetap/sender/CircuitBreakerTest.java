package onetap.sender;

import static onetap.sender.CircuitBreaker.FAILURES_IN_A_ROW;
import static onetap.sender.CircuitBreaker.TEST_EVERY_MILLIS;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

/** Every time here is in milliseconds and made up, so nothing has to wait. */
class CircuitBreakerTest {

    private static final int NO_LIMIT = Integer.MAX_VALUE;

    private final Protection protection = new Protection();
    private final CircuitBreaker breaker = new CircuitBreaker(protection);

    @Test
    void aFewFailuresDoNotStopTheMessages() {
        fail(FAILURES_IN_A_ROW - 1, 0);

        assertThat(breaker.messagesAllowed(0)).isEqualTo(NO_LIMIT);
    }

    @Test
    void onlyFailuresInARowCount() {
        fail(FAILURES_IN_A_ROW - 1, 0);
        breaker.answered();
        fail(FAILURES_IN_A_ROW - 1, 0);

        assertThat(breaker.messagesAllowed(0)).isEqualTo(NO_LIMIT);
    }

    @Test
    void afterFiveFailuresOnlyOneTestMessageASecondGetsThrough() {
        fail(FAILURES_IN_A_ROW, 0);

        assertThat(breaker.messagesAllowed(TEST_EVERY_MILLIS - 1)).isZero();
        assertThat(breaker.messagesAllowed(TEST_EVERY_MILLIS)).isEqualTo(1);
        assertThat(breaker.messagesAllowed(TEST_EVERY_MILLIS)).isZero();
        assertThat(breaker.messagesAllowed(2 * TEST_EVERY_MILLIS)).isEqualTo(1);
    }

    @Test
    void ifTheTestMessageFailsTheWaitStartsAgain() {
        fail(FAILURES_IN_A_ROW, 0);
        breaker.messagesAllowed(TEST_EVERY_MILLIS);
        // It took a while to find out that no reply was coming.
        breaker.failed(TEST_EVERY_MILLIS + 700);

        assertThat(breaker.messagesAllowed(2 * TEST_EVERY_MILLIS + 699)).isZero();
        assertThat(breaker.messagesAllowed(2 * TEST_EVERY_MILLIS + 700)).isEqualTo(1);
    }

    @Test
    void oneAnswerOpensTheWayAgain() {
        fail(FAILURES_IN_A_ROW, 0);
        breaker.messagesAllowed(TEST_EVERY_MILLIS);
        breaker.answered();

        assertThat(breaker.messagesAllowed(TEST_EVERY_MILLIS)).isEqualTo(NO_LIMIT);
    }

    @Test
    void switchedOffItStopsNothing() {
        protection.use(Set.of());
        fail(100, 0);

        assertThat(breaker.messagesAllowed(0)).isEqualTo(NO_LIMIT);
    }

    private void fail(int times, long now) {
        for (int i = 0; i < times; i++) {
            breaker.failed(now);
        }
    }
}
