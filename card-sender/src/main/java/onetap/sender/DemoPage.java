package onetap.sender;

import java.util.List;
import java.util.UUID;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The web page. It shows two accounts side by side, one behind the bug and one behind the fix.
 * Every visit gets two new accounts, because nothing in the ledger is ever deleted.
 */
@Controller
public class DemoPage {

    private static final String SHOP = "coffee-shop";
    private static final long OPENING_CENTS = 600;

    record NewAccount(String id, long openingCents) {
    }

    private final RestClient postingService;

    public DemoPage(RestClient postingService) {
        this.postingService = postingService;
    }

    @GetMapping("/")
    public String newVisit(RedirectAttributes next) {
        String visit = UUID.randomUUID().toString().substring(0, 8);
        openAccount(bugAccount(visit), OPENING_CENTS);
        openAccount(fixAccount(visit), OPENING_CENTS);
        openTheShop();
        next.addAttribute("id", visit);
        return "redirect:/visit";
    }

    @GetMapping("/visit")
    public String visit(@RequestParam String id, Model model) {
        model.addAttribute("id", id);
        model.addAttribute("bug", statement(bugAccount(id)));
        model.addAttribute("fix", statement(fixAccount(id)));
        return "visit";
    }

    private void openTheShop() {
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

    private static String bugAccount(String visit) {
        return "bug-" + visit;
    }

    private static String fixAccount(String visit) {
        return "fix-" + visit;
    }
}
