package onetap.sender;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import onetap.sender.Balances.Balance;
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

/** The second web page. It stops the posting service on purpose, and shows a balance with and without protection. */
@Controller
public class OutagePage {

    private static final long OPENING_CENTS = 5_000;
    private static final int DOWN_SECONDS = 20;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss 'UTC'");

    record Outage(String state) {
    }

    private final RestClient postingService;
    private final DemoPage demoPage;
    private final Balances balances;

    public OutagePage(RestClient postingService, DemoPage demoPage, Balances balances) {
        this.postingService = postingService;
        this.demoPage = demoPage;
        this.balances = balances;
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
        List<StatementLine.Movement> movements = movementsOrNull(weakAccount(id));
        Balance balance = balances.balance(safeAccount(id));
        String state = state();

        model.addAttribute("id", id);
        model.addAttribute("state", state);
        model.addAttribute("weakBalance", movements == null ? null
                : StatementLine.dollars(movements.stream().mapToLong(StatementLine.Movement::cents).sum()));
        model.addAttribute("safeBalance", StatementLine.dollars(balance.cents()));
        model.addAttribute("safeBalanceLive", balance.live());
        model.addAttribute("safeBalanceTime", balance.at().withOffsetSameInstant(ZoneOffset.UTC).format(TIME));
        model.addAttribute("safeBalanceAge", Duration.between(balance.at(), OffsetDateTime.now()).toSeconds());
        // The page loads itself again for as long as something can still change.
        model.addAttribute("reload", !state.equals("WORKING") || !balance.live());
        return "outage";
    }

    @PostMapping("/outage/start")
    public String start(@RequestParam String id, RedirectAttributes next) {
        postingService.post().uri("/demo/outage?slowSeconds=0&downSeconds={down}", DOWN_SECONDS)
                .retrieve().toBodilessEntity();
        next.addAttribute("id", id);
        return "redirect:/outage/visit";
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
