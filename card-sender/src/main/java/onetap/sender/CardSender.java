package onetap.sender;

import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/** Sends a purchase to the posting service, and sends it again if no reply comes back. */
@RestController
public class CardSender {

    private static final int MAX_MESSAGES = 5;

    private final RestClient postingService;
    private final Duration firstWait;

    public CardSender(RestClient postingService, @Value("${posting.first-wait}") Duration firstWait) {
        this.postingService = postingService;
        this.firstWait = firstWait;
    }

    @PostMapping("/send")
    public ResponseEntity<Result> send(@RequestBody Order order) throws InterruptedException {
        // The id is chosen once, before the first try, so every repeat carries the same one.
        String id = order.id() == null ? UUID.randomUUID().toString() : order.id();
        var purchase = new Purchase(id, order.customer(), order.shop(), order.cents());
        String path = order.withBug() ? "/demo/double-charge" : "/purchases";

        Duration wait = firstWait;
        for (int message = 1; message <= MAX_MESSAGES; message++) {
            if (message > 1) {
                Thread.sleep(wait);
                wait = wait.multipliedBy(2);
            }
            boolean loseTheReply = message <= order.loseReplies();
            if (gotAReply(path, purchase) && !loseTheReply) {
                return ResponseEntity.ok(new Result(purchase.id(), message, true));
            }
        }
        return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT)
                .body(new Result(purchase.id(), MAX_MESSAGES, false));
    }

    /**
     * No reply, or a 5xx, means try again. A 4xx is thrown, because sending it again cannot help.
     * A redirect does not come from the posting service, so it does not count as a reply either.
     */
    boolean gotAReply(String path, Purchase purchase) {
        try {
            return postingService.post().uri(path).body(purchase).retrieve().toBodilessEntity()
                    .getStatusCode().is2xxSuccessful();
        } catch (ResourceAccessException | HttpServerErrorException e) {
            return false;
        }
    }

    @ExceptionHandler
    public ResponseEntity<String> refused(HttpClientErrorException e) {
        return ResponseEntity.status(e.getStatusCode()).body(e.getResponseBodyAsString());
    }
}
