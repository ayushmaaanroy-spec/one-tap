package onetap.posting;

import static onetap.posting.Outage.MOST_MESSAGES_PER_SECOND;
import static onetap.posting.Outage.State.DOWN;
import static onetap.posting.Outage.State.RECOVERING;
import static onetap.posting.Outage.State.SLOW;
import static onetap.posting.Outage.State.WORKING;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Every time here is in milliseconds and made up, so nothing has to wait. */
class OutageTest {

    private final Outage outage = new Outage();

    @Test
    void withoutAnOutageItJustWorks() {
        assertThat(outage.messageArrived(1_000_000)).isEqualTo(WORKING);
    }

    @Test
    void itGetsSlowThenGoesDownThenRecovers() {
        outage.start(0, 2_000, 10_000);

        assertThat(outage.state(0)).isEqualTo(SLOW);
        assertThat(outage.state(1_999)).isEqualTo(SLOW);
        assertThat(outage.state(2_000)).isEqualTo(DOWN);
        assertThat(outage.state(11_999)).isEqualTo(DOWN);
        assertThat(outage.state(12_000)).isEqualTo(RECOVERING);
        assertThat(outage.state(16_999)).isEqualTo(RECOVERING);
        assertThat(outage.state(17_000)).isEqualTo(WORKING);
    }

    @Test
    void aServiceThatWasOnlySlowDoesNotHaveToRecover() {
        outage.start(0, 2_000, 0);

        assertThat(outage.state(2_000)).isEqualTo(WORKING);
    }

    @Test
    void aFewMessagesDoNotCrashItWhileItRecovers() {
        outage.start(0, 0, 1_000);

        // As many as it can take, in each of the five seconds of recovery.
        for (int second = 1; second <= 5; second++) {
            assertThat(send(MOST_MESSAGES_PER_SECOND, second * 1_000)).isEqualTo(RECOVERING);
        }
        assertThat(outage.crashes()).isZero();
        assertThat(outage.state(6_000)).isEqualTo(WORKING);
    }

    @Test
    void aFloodDuringRecoveryCrashesItAgain() {
        outage.start(0, 0, 1_000);

        assertThat(send(MOST_MESSAGES_PER_SECOND + 1, 1_000)).isEqualTo(DOWN);

        assertThat(outage.crashes()).isEqualTo(1);
        assertThat(outage.state(3_999)).isEqualTo(DOWN);
        // It has to start its five seconds of recovery all over again.
        assertThat(outage.state(4_000)).isEqualTo(RECOVERING);
        assertThat(outage.state(8_999)).isEqualTo(RECOVERING);
        assertThat(outage.state(9_000)).isEqualTo(WORKING);
    }

    @Test
    void aFloodThatNeverStopsCrashesItAgainAndAgain() {
        outage.start(0, 0, 1_000);

        for (long now = 1_000; now < 13_000; now += 10) {
            outage.messageArrived(now);
        }

        assertThat(outage.crashes()).isGreaterThan(1);
        assertThat(outage.state(13_000)).isNotEqualTo(WORKING);
    }

    @Test
    void itCountsTheMessagesThatWereTurnedAway() {
        outage.start(0, 1_000, 1_000);

        send(5, 0);     // Slow, but not turned away.
        send(7, 1_000); // Down.
        send(MOST_MESSAGES_PER_SECOND + 3, 2_000); // The last three crash it and meet it down.

        assertThat(outage.turnedAway()).isEqualTo(10);
        outage.start(3_000, 0, 0);
        assertThat(outage.turnedAway()).isZero();
    }

    @Test
    void aFloodWhileItWorksDoesNotCrashIt() {
        assertThat(send(10 * MOST_MESSAGES_PER_SECOND, 1_000_000)).isEqualTo(WORKING);
    }

    /** Sends them all at the same moment and returns what the last one met. */
    private Outage.State send(int messages, long now) {
        Outage.State last = null;
        for (int i = 0; i < messages; i++) {
            last = outage.messageArrived(now);
        }
        return last;
    }
}
