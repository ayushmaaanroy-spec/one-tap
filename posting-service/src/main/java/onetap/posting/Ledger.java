package onetap.posting;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Every movement of money is two entries that add up to zero. Entries are only ever added. */
@Repository
public class Ledger {

    private final JdbcClient db;

    public Ledger(JdbcClient db) {
        this.db = db;
    }

    public void openAccount(String accountId) {
        db.sql("INSERT INTO account (id) VALUES (?)").param(accountId).update();
    }

    @Transactional
    public void deposit(String customer, long cents) {
        move("DEPOSIT", null, "outside", customer, cents);
    }

    /** Writes the purchase every time it is called. It does not look for repeats. */
    @Transactional
    public void purchase(String purchaseId, String customer, String shop, long cents) {
        move("PURCHASE", purchaseId, customer, shop, cents);
    }

    /** The balance is not stored anywhere. It is always the sum of the account's entries. */
    public long balance(String accountId) {
        return db.sql("SELECT COALESCE(SUM(amount_cents), 0) FROM entry WHERE account_id = ?")
                .param(accountId)
                .query(Long.class)
                .single();
    }

    // Three inserts. @Transactional on the callers means all three are saved, or none.
    private void move(String kind, String purchaseId, String from, String to, long cents) {
        if (cents <= 0) {
            throw new IllegalArgumentException("The amount must be more than zero, got " + cents);
        }
        long movementId = db.sql("INSERT INTO movement (kind, purchase_id) VALUES (?, ?) RETURNING id")
                .param(kind)
                .param(purchaseId)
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
