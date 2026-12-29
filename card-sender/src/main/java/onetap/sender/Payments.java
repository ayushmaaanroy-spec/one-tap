package onetap.sender;

import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** The safe way to pay. The purchase is saved first and sent afterwards, so an outage cannot lose it. */
@RestController
public class Payments {

    /** The posting service refuses anything longer. */
    private static final int LONGEST_NAME = 100;

    private final SavedQueue queue;

    public Payments(SavedQueue queue) {
        this.queue = queue;
    }

    /**
     * The answer means "saved, and it will be sent". It does not mean "charged".
     * The caller chooses the id. If this reply gets lost, paying again with the same id is safe.
     * A purchase that was refused stays refused, so a new try needs a new id.
     */
    @PostMapping("/pay")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public SavedQueue.Queued pay(@RequestBody Purchase purchase) {
        if (!canBeSaved(purchase.id()) || !canBeSaved(purchase.customer()) || !canBeSaved(purchase.shop())
                || purchase.cents() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        queue.save(purchase);

        var saved = queue.find(purchase.id()).orElseThrow();
        if (!saved.purchase().equals(purchase)) {
            // The same id with other details. Staying quiet would lose this purchase.
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
        return saved;
    }

    /** The database cannot save a zero character, and would turn half an emoji into a "?". */
    private static boolean canBeSaved(String text) {
        return text != null && text.length() <= LONGEST_NAME && !text.contains("\0")
                && StandardCharsets.UTF_8.newEncoder().canEncode(text);
    }

    @GetMapping("/pay")
    public SavedQueue.Queued payment(@RequestParam String id) {
        return queue.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @GetMapping("/queue")
    public SavedQueue.Status status() {
        return queue.status();
    }
}
