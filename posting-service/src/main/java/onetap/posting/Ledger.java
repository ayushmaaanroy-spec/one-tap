package onetap.posting;

import java.util.List;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Every movement of money is two entries that add up to zero. Entries are only ever added. */
@Repository
public class Ledger {

    static final long LARGEST_AMOUNT_CENTS = 100_000_000;

    private final JdbcClient db;

    public Ledger(JdbcClient db) {
        this.db = db;
    }

    public void openAccount(String accountId) {
        db.sql("INSERT INTO account (id) VALUES (?)").param(accountId).update();
    }

    public boolean accountExists(String accountId) {
        return db.sql("SELECT EXISTS (SELECT 1 FROM account WHERE id = ?)")
                .param(accountId)
                .query(Boolean.class)
                .single();
    }

    /**
     * Makes another repair of this account wait until the current transaction is over. It says
     * NO KEY because a plain FOR UPDATE would also block every purchase on this account.
     */
    public void lock(String accountId) {
        db.sql("SELECT id FROM account WHERE id = ? FOR NO KEY UPDATE")
                .param(accountId)
                .query(String.class)
                .optional()
                .orElseThrow(() -> new DataIntegrityViolationException("There is no account " + accountId));
    }

    @Transactional
    public void deposit(String customer, long cents) {
        move("DEPOSIT", null, null, "outside", customer, cents);
    }

    /** Writes the purchase every time it is called. It does not look for repeats. */
    @Transactional
    public void purchase(String purchaseId, String customer, String shop, long cents) {
        move("PURCHASE", purchaseId, null, customer, shop, cents);
    }

    /** Puts money back by adding a movement. The database allows this only once for each movement. */
    @Transactional
    public void undo(Fix fix) {
        move(fix.kind(), fix.purchaseId(), fix.movementId(), fix.from(), fix.to(), fix.cents());
    }

    /** The balance is not stored anywhere. It is always the sum of the account's entries. */
    public long balance(String accountId) {
        return db.sql("SELECT COALESCE(SUM(amount_cents), 0) FROM entry WHERE account_id = ?")
                .param(accountId)
                .query(Long.class)
                .single();
    }

    /** Everything that happened to this account, oldest first. */
    public List<Movement> movements(String accountId) {
        return db.sql("""
                SELECT movement.id, kind, purchase_id, because_of,
                       other.account_id AS other_account, mine.amount_cents AS cents,
                       EXISTS (SELECT 1 FROM movement later
                               WHERE later.kind = 'REVERSAL' AND later.because_of = movement.id) AS undone
                FROM entry mine
                JOIN movement ON movement.id = mine.movement_id
                JOIN entry other ON other.movement_id = mine.movement_id AND other.account_id <> mine.account_id
                WHERE mine.account_id = ?
                ORDER BY movement.id
                """)
                .param(accountId)
                .query(Movement.class)
                .list();
    }

    // Three inserts. @Transactional on the callers means all three are saved, or none.
    private void move(String kind, String purchaseId, Long becauseOf, String from, String to, long cents) {
        if (cents <= 0) {
            throw new IllegalArgumentException("The amount must be more than zero, got " + cents);
        }
        if (cents > LARGEST_AMOUNT_CENTS) {
            throw new IllegalArgumentException("The largest amount is one million dollars");
        }
        if (from.equals(to)) {
            throw new IllegalArgumentException("Money cannot move from an account to itself");
        }
        long movementId = db.sql("INSERT INTO movement (kind, purchase_id, because_of) VALUES (?, ?, ?) RETURNING id")
                .param(kind)
                .param(purchaseId)
                .param(becauseOf)
                .query(Long.class)
                .single();
        addEntry(movementId, from, -cents);
        addEntry(movementId, to, cents);
    }

    private void addEntry(long movementId, String accountId, long cents) {
        db.sql("INSERT INTO entry (movement_id, account_id, amount_cents) VALUES (?, ?, ?)")
                .param(movementId)
                .param(accountId)
                .param(cents)
                .update();
    }
}
