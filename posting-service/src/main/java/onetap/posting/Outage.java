package onetap.posting;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Decides how badly the service behaves right now. An outage goes through these states:
 * slow, then down, then recovering, then working again.
 * While it is recovering the service is weak. Too many messages in one second crash it,
 * and then it is down again. That is how a flood of retries can make an outage longer.
 */
@Component
@Profile("demo")
public class Outage {

    public enum State { WORKING, SLOW, DOWN, RECOVERING }

    static final int MOST_MESSAGES_PER_SECOND = 40;
    static final long DOWN_AFTER_A_CRASH_MILLIS = 3_000;
    static final long RECOVERY_MILLIS = 5_000;

    private long slowUntil;
    private long downUntil;
    private long recoveringUntil;

    private long secondStartedAt;
    private int messagesThisSecond;
    private int crashes;
    private int turnedAway;

    /** The caller passes in the time, so a test does not have to wait for it. */
    public synchronized void start(long now, long slowMillis, long downMillis) {
        slowUntil = now + slowMillis;
        downUntil = slowUntil + downMillis;
        // Only a service that was down has to recover.
        recoveringUntil = downMillis == 0 ? downUntil : downUntil + RECOVERY_MILLIS;
        messagesThisSecond = 0;
        crashes = 0;
        turnedAway = 0;
    }

    public synchronized State state(long now) {
        if (now < slowUntil) {
            return State.SLOW;
        }
        if (now < downUntil) {
            return State.DOWN;
        }
        return now < recoveringUntil ? State.RECOVERING : State.WORKING;
    }

    /** Called for every message. It returns the state that the message meets. */
    public synchronized State messageArrived(long now) {
        if (state(now) == State.RECOVERING) {
            countIt(now);
        }
        if (state(now) == State.DOWN) {
            turnedAway++;
        }
        return state(now);
    }

    private void countIt(long now) {
        if (now - secondStartedAt >= 1_000) {
            secondStartedAt = now;
            messagesThisSecond = 0;
        }
        messagesThisSecond++;
        if (messagesThisSecond > MOST_MESSAGES_PER_SECOND) {
            crashes++;
            downUntil = now + DOWN_AFTER_A_CRASH_MILLIS;
            recoveringUntil = downUntil + RECOVERY_MILLIS;
            messagesThisSecond = 0;
        }
    }

    public synchronized int crashes() {
        return crashes;
    }

    /** How many messages were sent for nothing, because it was down. */
    public synchronized int turnedAway() {
        return turnedAway;
    }
}
