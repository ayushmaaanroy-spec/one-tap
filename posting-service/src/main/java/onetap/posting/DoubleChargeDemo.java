package onetap.posting;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The bug, kept on purpose to show what goes wrong. It charges for every message,
 * even a repeat. It only exists when the service is started with the demo profile.
 */
@RestController
@Profile("demo")
public class DoubleChargeDemo {

    private final Ledger ledger;

    public DoubleChargeDemo(Ledger ledger) {
        this.ledger = ledger;
    }

    @PostMapping("/demo/double-charge")
    public void charge(@RequestBody Purchase purchase) {
        ledger.purchase(purchase.id(), purchase.customer(), purchase.shop(), purchase.cents());
    }
}
