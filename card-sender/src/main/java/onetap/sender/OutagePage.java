package onetap.sender;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import onetap.sender.Balances.Balance;
import onetap.sender.SavedQueue.Queued;
import onetap.sender.SavedQueue.State;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** The second web page. It stops the posting service on purpose, and buys coffees with and without protection. */
@Controller
public class OutagePage {

    private static final long OPENING_CENTS = 5_000;
    private static final int DOWN_SECONDS = 20;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss 'UTC'");

    record Outage(String state) {
    }

    /** One coffee, and what happened to it on each side. */
    record Coffee(int number, String withoutProtection, String withProtection, boolean lost) {
    }

    private final RestClient postingService;
    private final DemoPage demoPage;
    private final CardSender cardSender;
    private final Payments payments;
    private final Balances balances;
    private final SavedQueue queue;

    public OutagePage(RestClient postingService, DemoPage demoPage, CardSender cardSender, Payments payments,
            Balances balances, SavedQueue queue) {
        this.postingService = postingService;
        this.demoPage = demoPage;
        this.cardSender = cardSender;
        this.payments = payments;
        this.balances = balances;
        this.queue = queue;
    }

    @GetMapping("/outage")
    public String newVisit(RedirectAttributes next) {
        String visit = UUID.randomUUID().toString().substring(0, 8);
        demoPage.openAccounts(OPENING_CENTS, weakAccount(visit), safeAccount(visit));
        next.addAttribute("id", visit);
        return "redirect:/outage/visit";
    }

    @GetMapping("/outage/visit")
    public String visit(@RequestParam String id, Model model) {
        // The queue comes before the balance. Then a coffee that says charged is always in the balance.
        List<Queued> bought = queue.of(safeAccount(id));
        List<StatementLine.Movement> movements = movementsOrNull(weakAccount(id));
        Balance balance = balances.balance(safeAccount(id));
        String state = state();

        model.addAttribute("id", id);
        model.addAttribute("purchaseId", UUID.randomUUID().toString());
        model.addAttribute("state", state);
        model.addAttribute("coffees", coffees(bought, movements));
        model.addAttribute("weakBalance", movements == null ? null
                : StatementLine.dollars(movements.stream().mapToLong(StatementLine.Movement::cents).sum()));
        model.addAttribute("safeBalance", StatementLine.dollars(balance.cents()));
        model.addAttribute("safeBalanceLive", balance.live());
        model.addAttribute("safeBalanceTime", balance.at().withOffsetSameInstant(ZoneOffset.UTC).format(TIME));
        model.addAttribute("safeBalanceAge", Duration.between(balance.at(), OffsetDateTime.now()).toSeconds());
        // The page loads itself again for as long as something can still change.
        model.addAttribute("reload", !state.equals("WORKING") || !balance.live()
                || bought.stream().anyMatch(payment -> payment.state() == State.WAITING));
        return "outage";
    }

    /** The protected side only saves the purchase. The other side keeps trying while the customer waits. */
    @PostMapping("/outage/buy")
    public String buy(@RequestParam String id, @RequestParam String purchaseId, RedirectAttributes next)
            throws InterruptedException {
        payments.pay(new Purchase(purchaseId, safeAccount(id), DemoPage.SHOP, DemoPage.COFFEE_CENTS));
        cardSender.send(new Order(purchaseId, weakAccount(id), DemoPage.SHOP, DemoPage.COFFEE_CENTS, 0, true));
        next.addAttribute("id", id);
        return "redirect:/outage/visit";
    }

    @PostMapping("/outage/start")
    public String start(@RequestParam String id, RedirectAttributes next) {
        postingService.post().uri("/demo/outage?slowSeconds=0&downSeconds={down}", DOWN_SECONDS)
                .retrieve().toBodilessEntity();
        next.addAttribute("id", id);
        return "redirect:/outage/visit";
    }

    /** Both sides buy the same coffees, so the queue also tells which ones the other side should have. */
    static List<Coffee> coffees(List<Queued> bought, List<StatementLine.Movement> movements) {
        List<Coffee> coffees = new ArrayList<>();
        for (Queued coffee : bought) {
            String weak = "No answer";
            boolean lost = false;
            if (movements != null) {
                long times = movements.stream()
                        .filter(line -> line.kind().equals("PURCHASE") && line.purchaseId().equals(coffee.id()))
                        .count();
                lost = times == 0;
                weak = lost ? "Lost" : times == 1 ? "Charged" : "Charged " + times + " times";
            }
            String safe = switch (coffee.state()) {
                case WAITING -> "Saved, sent " + coffee.tries() + (coffee.tries() == 1 ? " time" : " times") + " so far";
                case CHARGED -> "Charged";
                case REFUSED -> "Refused";
            };
            coffees.add(new Coffee(coffees.size() + 1, weak, safe, lost));
        }
        Collections.reverse(coffees);
        return coffees;
    }

    /** If the service cannot be reached at all, that is an outage too. */
    private String state() {
        try {
            return postingService.get().uri("/demo/outage").retrieve().body(Outage.class).state();
        } catch (ResourceAccessException e) {
            return "DOWN";
        }
    }

    /** This side has no saved balance to fall back on. */
    private List<StatementLine.Movement> movementsOrNull(String account) {
        try {
            return postingService.get().uri("/accounts/{id}/movements", account)
                    .retrieve().body(new ParameterizedTypeReference<List<StatementLine.Movement>>() { });
        } catch (ResourceAccessException | HttpServerErrorException e) {
            return null;
        }
    }

    private static String weakAccount(String visit) {
        return "weak-" + visit;
    }

    private static String safeAccount(String visit) {
        return "safe-" + visit;
    }
}
