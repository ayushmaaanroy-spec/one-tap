package onetap.posting;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Finds purchases that were charged more than once and puts the extra money back,
 * with any overdraft fee the extra charge caused.
 * It never deletes or edits anything. Each fix is a new movement the other way.
 */
@RestController
public class Repair {

    private final JdbcClient db;
    private final Ledger ledger;
    private final TransactionTemplate transaction;

    public Repair(JdbcClient db, Ledger ledger, TransactionTemplate transaction) {
        this.db = db;
        this.ledger = ledger;
        this.transaction = transaction;
    }

    /** The dry run. It lists what a real run would do, for one customer or for everyone. */
    @GetMapping("/repair")
    public List<Fix> dryRun(@RequestParam(required = false) String customer) {
        List<Fix> fixes = new ArrayList<>();
        for (String name : customersToCheck(customer)) {
            fixes.addAll(findFixes(name));
        }
        return fixes;
    }

    /**
     * The real run. Every customer is a transaction of their own, so nobody has to wait for the others.
     * If it fails halfway, the customers before that are repaired, and another run does the rest.
     */
    @PostMapping("/repair")
    public List<Fix> run(@RequestParam(required = false) String customer) {
        List<Fix> done = new ArrayList<>();
        for (String name : customersToCheck(customer)) {
            done.addAll(transaction.execute(status -> repairOne(name)));
        }
        return done;
    }

    private List<Fix> repairOne(String customer) {
        // Lock first, then look. A second repair has to wait, and then finds nothing left to do.
        ledger.lock(customer);
        List<Fix> fixes = findFixes(customer);
        fixes.forEach(ledger::undo);
        return fixes;
    }

    private List<String> customersToCheck(String customer) {
        if (customer != null) {
            if (!ledger.accountExists(customer)) {
                throw new IllegalArgumentException("That customer does not exist");
            }
            return List.of(customer);
        }
        return db.sql("""
                SELECT DISTINCT account_id
                FROM entry JOIN movement ON movement.id = entry.movement_id
                WHERE kind = 'PURCHASE' AND amount_cents < 0
                GROUP BY account_id, purchase_id
                HAVING COUNT(*) > 1
                ORDER BY account_id
                """).query(String.class).list();
    }

    /**
     * Goes through everything that happened to the customer, and works out the balance they
     * would have had if each purchase had been charged once. After an extra charge, a fee is
     * only fair if that balance was below zero too. So a fee on a later purchase can also be
     * refunded.
     */
    private List<Fix> findFixes(String customer) {
        List<Fix> fixes = new ArrayList<>();
        Set<List<Object>> seen = new HashSet<>();
        Set<Long> extraCharges = new HashSet<>();
        long fairBalance = 0;

        for (Movement movement : ledger.movements(customer)) {
            String kind = movement.kind();
            if (kind.equals("REVERSAL") || kind.equals("FEE_REFUND")) {
                continue; // It puts back money that was never counted in the fair balance.
            }
            boolean extraCharge = kind.equals("PURCHASE") && isRepeat(movement, seen);
            if (extraCharge) {
                extraCharges.add(movement.id());
            }
            boolean unfairFee = kind.equals("OVERDRAFT_FEE") && !extraCharges.isEmpty()
                    && (fairBalance >= 0 || extraCharges.contains(movement.becauseOf()));

            if (!extraCharge && !unfairFee) {
                fairBalance += movement.cents();
            } else if (movement.cents() < 0 && !movement.undone()) {
                fixes.add(new Fix(extraCharge ? "REVERSAL" : "FEE_REFUND", movement.id(), movement.purchaseId(),
                        movement.otherAccount(), customer, -movement.cents()));
            }
        }
        return fixes;
    }

    /**
     * The first charge for a purchase is real. Another one with the same id, shop and amount is
     * a repeat. The same id with different details is not, so it is left for a person to look at.
     */
    private boolean isRepeat(Movement purchase, Set<List<Object>> seen) {
        return !seen.add(List.of(purchase.purchaseId(), purchase.otherAccount(), purchase.cents()));
    }
}
