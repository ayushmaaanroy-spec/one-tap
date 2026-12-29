package onetap.sender;

import java.util.List;
import java.util.UUID;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The web page. It buys the same coffee through the bug and through the fix, side by side.
 * Every visit gets two new accounts, because nothing in the ledger is ever deleted.
 */
@Controller
public class DemoPage {

    static final String SHOP = "coffee-shop";
    private static final long OPENING_CENTS = 600;
    static final long COFFEE_CENTS = 450;

    record NewAccount(String id, long openingCents) {
    }

    /** One line of the repair plan. */
    record Fix(String kind, String purchaseId, long cents) {

        public String text() {
            String what = kind.equals("REVERSAL") ? "Put back the extra coffee" : "Refund the overdraft fee";
            return what + ", " + StatementLine.dollars(cents);
        }
    }

    private final RestClient postingService;
    private final CardSender cardSender;

    public DemoPage(RestClient postingService, CardSender cardSender) {
        this.postingService = postingService;
        this.cardSender = cardSender;
    }

    @GetMapping("/")
    public String newVisit(RedirectAttributes next) {
        String visit = UUID.randomUUID().toString().substring(0, 8);
        openAccounts(OPENING_CENTS, bugAccount(visit), fixAccount(visit));
        next.addAttribute("id", visit);
        return "redirect:/visit";
    }

    @GetMapping("/visit")
    public String visit(@RequestParam String id, @RequestParam(defaultValue = "false") boolean check, Model model) {
        model.addAttribute("id", id);
        // The id is part of the page, so a second click on the same button is the same purchase.
        model.addAttribute("purchaseId", UUID.randomUUID().toString());
        model.addAttribute("bug", statement(bugAccount(id)));
        model.addAttribute("fix", statement(fixAccount(id)));
        if (check) {
            model.addAttribute("plan", dryRun(bugAccount(id)));
        }
        return "visit";
    }

    @PostMapping("/buy")
    public String buy(@RequestParam String id, @RequestParam String purchaseId, @RequestParam int loseReplies,
            RedirectAttributes next) throws InterruptedException {
        var bug = cardSender.send(new Order(purchaseId, bugAccount(id), SHOP, COFFEE_CENTS, loseReplies, true));
        var fix = cardSender.send(new Order(purchaseId, fixAccount(id), SHOP, COFFEE_CENTS, loseReplies, false));
        next.addAttribute("id", id);
        // Flash attributes are shown once, on the page this redirects to.
        next.addFlashAttribute("loseReplies", loseReplies);
        next.addFlashAttribute("bugResult", bug.getBody());
        next.addFlashAttribute("fixResult", fix.getBody());
        return "redirect:/visit";
    }

    @PostMapping("/repair")
    public String repair(@RequestParam String id, RedirectAttributes next) {
        postingService.post().uri("/repair?customer={account}", bugAccount(id)).retrieve().toBodilessEntity();
        next.addAttribute("id", id);
        return "redirect:/visit";
    }

    /** Opens the customers' accounts, and the shop if this is the first visit. */
    void openAccounts(long openingCents, String... customers) {
        for (String customer : customers) {
            openAccount(customer, openingCents);
        }
        try {
            openAccount(SHOP, 0);
        } catch (HttpClientErrorException.Conflict e) {
            // An earlier visit already opened the shop.
        }
    }

    private void openAccount(String id, long openingCents) {
        postingService.post().uri("/accounts").body(new NewAccount(id, openingCents)).retrieve().toBodilessEntity();
    }

    private List<StatementLine> statement(String account) {
        return StatementLine.from(postingService.get().uri("/accounts/{id}/movements", account)
                .retrieve().body(new ParameterizedTypeReference<List<StatementLine.Movement>>() { }));
    }

    private List<Fix> dryRun(String account) {
        return postingService.get().uri("/repair?customer={account}", account)
                .retrieve().body(new ParameterizedTypeReference<List<Fix>>() { });
    }

    private static String bugAccount(String visit) {
        return "bug-" + visit;
    }

    private static String fixAccount(String visit) {
        return "fix-" + visit;
    }
}
