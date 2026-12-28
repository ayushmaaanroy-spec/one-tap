package onetap.load;

import java.util.Arrays;

/** How long each message took, in nanoseconds. */
public record Timings(long[] nanos) {

    /** The time that this many percent of the messages stayed within. */
    public double millisFor(int percent) {
        long[] sorted = nanos.clone();
        Arrays.sort(sorted);
        int position = (int) Math.ceil(sorted.length * percent / 100.0);
        return sorted[position - 1] / 1_000_000.0;
    }
}
