package onetap.sender;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import onetap.sender.Protection.Part;
import onetap.sender.SavedQueue.Queued;
import onetap.sender.SavedQueue.State;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;

/** Sends the purchases in the queue, again and again, until each one gets an answer. */
@Component
public class QueueSender {

    static final Duration FIRST_WAIT = Duration.ofSeconds(1);
    static final Duration LONGEST_WAIT = Duration.ofSeconds(8);

    private final SavedQueue queue;
    private final CardSender cardSender;
    private final Protection protection;

    public QueueSender(SavedQueue queue, CardSender cardSender, Protection protection) {
        this.queue = queue;
        this.cardSender = cardSender;
        this.protection = protection;
    }

    /** The next check starts after this one is finished, so the same purchase is never sent twice at once. */
    @Scheduled(fixedDelayString = "${queue.check-every}")
    public void sendWhatIsDue() {
        // They are sent at the same time. Leaving this block waits for all of them.
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            queue.due().forEach(purchase -> threads.execute(() -> send(purchase)));
        }
    }

    /**
     * A yes or a no ends it. Without an answer nobody knows if the customer was charged. Sending it
     * again is safe, because the posting service charges each id once.
     */
    private void send(Queued queued) {
        try {
            if (cardSender.gotAReply("/purchases", queued.purchase())) {
                queue.answered(queued.id(), State.CHARGED);
                return;
            }
        } catch (HttpClientErrorException.BadRequest | HttpClientErrorException.Conflict e) {
            queue.answered(queued.id(), State.REFUSED);
            return;
        } catch (HttpClientErrorException e) {
            // The posting service only says no with 400 or 409. This is something else, like a wrong address.
        }
        queue.tryAgainAfter(queued.id(), waitAfter(queued.tries() + 1));
    }

    private Duration waitAfter(int tries) {
        return protection.has(Part.BACKOFF)
                ? backoff(tries, ThreadLocalRandom.current().nextDouble())
                : FIRST_WAIT;
    }

    /**
     * The wait doubles after every try: 1, 2, 4, then 8 seconds. The jitter picks a random moment in
     * the second half of it, so purchases that failed together do not all come back together.
     */
    static Duration backoff(int tries, double random) {
        long millis = FIRST_WAIT.toMillis();
        for (int i = 1; i < tries && millis < LONGEST_WAIT.toMillis(); i++) {
            millis *= 2;
        }
        return Duration.ofMillis((long) (millis * (0.5 + random / 2)));
    }
}
