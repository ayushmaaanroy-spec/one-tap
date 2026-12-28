package onetap.posting;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Opens accounts and shows what is in them. */
@RestController
public class Accounts {

    public record NewAccount(String id, long openingCents) {
    }

    public record Balance(String id, long cents) {
    }

    private final Ledger ledger;

    public Accounts(Ledger ledger) {
        this.ledger = ledger;
    }

    /** The same id cannot be opened twice, so a repeated message cannot deposit twice either. */
    @PostMapping("/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public void open(@RequestBody NewAccount account) {
        // The web server refuses an address with a slash in the name, so nobody could look at the account.
        if (account.id() == null || account.id().contains("/") || account.id().contains("\\")) {
            throw new IllegalArgumentException("An account needs a name without / or \\");
        }
        Purchase.checkName(account.id());
        ledger.openAccount(account.id());
        if (account.openingCents() != 0) {
            ledger.deposit(account.id(), account.openingCents());
        }
    }

    @GetMapping("/accounts/{id}")
    public Balance balance(@PathVariable String id) {
        checkItExists(id);
        return new Balance(id, ledger.balance(id));
    }

    @GetMapping("/accounts/{id}/movements")
    public List<Movement> movements(@PathVariable String id) {
        checkItExists(id);
        return ledger.movements(id);
    }

    private void checkItExists(String id) {
        if (!ledger.accountExists(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }
}
