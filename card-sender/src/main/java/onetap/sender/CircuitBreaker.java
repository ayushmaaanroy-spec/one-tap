package onetap.sender;

import onetap.sender.Protection.Part;
import org.springframework.stereotype.Component;

/**
 * Stops the sender from calling a service that is not answering. After five failures in a row it
 * lets nothing through, except one test message every second. The first answer opens the way again.
 */
@Component
public class CircuitBreaker {

    static final int FAILURES_IN_A_ROW = 5;
    static final long TEST_EVERY_MILLIS = 1_000;

    private final Protection protection;
    private int failures;
    private long nextTestAt;

    public CircuitBreaker(Protection protection) {
        this.protection = protection;
    }

    /** Milliseconds from a clock that is never set back, unlike the time of day. */
    static long now() {
        return System.nanoTime() / 1_000_000;
    }

    /** Ask only when there is a message to send, because a test that is handed out counts as used. */
    public synchronized int messagesAllowed(long now) {
        if (failures < FAILURES_IN_A_ROW || !protection.has(Part.CIRCUIT_BREAKER)) {
            return Integer.MAX_VALUE;
        }
        if (now < nextTestAt) {
            return 0;
        }
        nextTestAt = now + TEST_EVERY_MILLIS;
        return 1;
    }

    public synchronized void answered() {
        failures = 0;
    }

    public synchronized void failed(long now) {
        failures++;
        nextTestAt = now + TEST_EVERY_MILLIS;
    }
}
