package onetap.load;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TimingsTest {

    @Test
    void itFindsTheTimeThatMostMessagesStayedWithin() {
        // 1 to 100 milliseconds, in the wrong order.
        long[] nanos = new long[100];
        for (int i = 0; i < 100; i++) {
            nanos[i] = (100 - i) * 1_000_000L;
        }
        var timings = new Timings(nanos);

        assertThat(timings.millisFor(50)).isEqualTo(50);
        assertThat(timings.millisFor(95)).isEqualTo(95);
        assertThat(timings.millisFor(99)).isEqualTo(99);
    }

    @Test
    void oneMessageIsEnough() {
        assertThat(new Timings(new long[] {2_500_000}).millisFor(50)).isEqualTo(2.5);
    }
}
