package onetap.sender;

import java.time.OffsetDateTime;
import onetap.sender.Protection.Part;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

/** Shows a balance. If the posting service does not answer, it shows the last one it saw, and from when. */
@RestController
public class Balances {

    /** The balance was right at this time. If live is false, it may have changed since. */
    public record Balance(long cents, OffsetDateTime at, boolean live) {
    }

    record Reply(String id, long cents) {
    }

    private final RestClient postingService;
    private final CircuitBreaker breaker;
    private final Protection protection;
    private final JdbcClient db;

    public Balances(RestClient postingService, CircuitBreaker breaker, Protection protection, JdbcClient db) {
        this.postingService = postingService;
        this.breaker = breaker;
        this.protection = protection;
        this.db = db;
    }

    @GetMapping("/balance/{account}")
    public Balance balance(@PathVariable String account) {
        // The time before asking. The balance is at least as new as that.
        OffsetDateTime askedAt = OffsetDateTime.now();
        if (breaker.messagesAllowed(CircuitBreaker.now()) > 0) {
            try {
                Reply reply = postingService.get().uri("/accounts/{id}", account).retrieve().body(Reply.class);
                if (reply != null) {
                    breaker.answered();
                    save(account, reply.cents(), askedAt);
                    return new Balance(reply.cents(), askedAt, true);
                }
            } catch (HttpClientErrorException e) {
                breaker.answered();
                throw new ResponseStatusException(e.getStatusCode());
            } catch (RestClientException e) {
                // No answer, a 5xx, or something that is not a balance, like half an answer.
            }
            breaker.failed(CircuitBreaker.now());
        }
        return lastSaved(account);
    }

    /** Two answers can arrive in the wrong order. The newer one stays. */
    private void save(String account, long cents, OffsetDateTime askedAt) {
        db.sql("""
                INSERT INTO sender.saved_balance (account, cents, saved_at) VALUES (?, ?, ?)
                ON CONFLICT (account) DO UPDATE SET cents = excluded.cents, saved_at = excluded.saved_at
                WHERE saved_balance.saved_at < excluded.saved_at
                """)
                .param(account)
                .param(cents)
                .param(askedAt)
                .update();
    }

    private Balance lastSaved(String account) {
        if (!protection.has(Part.SAVED_BALANCE)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
        return db.sql("SELECT cents, saved_at AS at, false AS live FROM sender.saved_balance WHERE account = ?")
                .param(account)
                .query(Balance.class)
                .optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));
    }
}
