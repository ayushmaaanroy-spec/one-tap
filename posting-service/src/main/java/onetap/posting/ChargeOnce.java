package onetap.posting;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** The fix. However many times a purchase message arrives, the customer is charged once. */
@RestController
public class ChargeOnce {

    private final JdbcClient db;
    private final Ledger ledger;

    public ChargeOnce(JdbcClient db, Ledger ledger) {
        this.db = db;
        this.ledger = ledger;
    }

    /**
     * A new purchase is charged. A repeat with the same details changes nothing and
     * is not an error. The same id with different details is a PurchaseConflictException.
     * If a charge fails, the next message with that id counts as new, not as a repeat.
     */
    @PostMapping("/purchases")
    @Transactional
    public void charge(@RequestBody Purchase purchase) {
        // Save the id first. If ten copies arrive together, only one of them adds the row.
        int added = db.sql("""
                INSERT INTO accepted_purchase (id, customer, shop, cents) VALUES (?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """)
                .param(purchase.id())
                .param(purchase.customer())
                .param(purchase.shop())
                .param(purchase.cents())
                .update();

        if (added == 1) {
            ledger.purchase(purchase.id(), purchase.customer(), purchase.shop(), purchase.cents());
            return;
        }

        Purchase accepted = db.sql("SELECT id, customer, shop, cents FROM accepted_purchase WHERE id = ?")
                .param(purchase.id())
                .query(Purchase.class)
                .single();
        if (!accepted.equals(purchase)) {
            throw new PurchaseConflictException(purchase.id());
        }
    }
}
