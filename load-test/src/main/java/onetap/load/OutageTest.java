package onetap.load;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Buys ten coffees a second for thirty seconds. After three seconds the posting service gets slow,
 * then goes down, and then recovers. This is repeated with one more protection each time.
 * At the end the shop's account shows which purchases were lost and which were charged twice.
 */
@Component
@Profile("outage")
public class OutageTest implements CommandLineRunner {

    private static final int PURCHASES = 300;
    private static final int CUSTOMERS = 20;
    private static final long PRICE_CENTS = 450;
    private static final int SLOW_SECONDS = 4;
    private static final int DOWN_SECONDS = 8;

    // The test does something every tenth of a second. These count those ticks.
    private static final int TICK_MILLIS = 100;
    private static final int OUTAGE_STARTS = 30;
    private static final int STOP_WAITING = 1500;
    private static final long SECOND = 1_000_000_000;

    /** One line of the table. The first two send right away, the others save the purchase first. */
    record Setup(String name, boolean chargeOnce, boolean savedQueue, String parts) {
    }

    private static final List<Setup> SETUPS = List.of(
            new Setup("no protection", false, false, ""),
            new Setup("charge once", true, false, ""),
            new Setup("+ saved queue", true, true, ""),
            new Setup("+ backoff with jitter", true, true, "BACKOFF"),
            new Setup("+ circuit breaker", true, true, "BACKOFF,CIRCUIT_BREAKER"),
            new Setup("+ rate limit", true, true, "BACKOFF,CIRCUIT_BREAKER,RATE_LIMIT"),
            new Setup("+ last saved balance", true, true, "BACKOFF,CIRCUIT_BREAKER,RATE_LIMIT,SAVED_BALANCE"));

    record NewAccount(String id, long openingCents) {
    }

    record Order(String id, String customer, String shop, long cents, int loseReplies, boolean withBug) {
    }

    record Purchase(String id, String customer, String shop, long cents) {
    }

    record Movement(String kind, String purchaseId) {
    }

    record Outage(String state, int crashes, int turnedAway) {
    }

    record Queue(int waiting, long oldestMillis) {
    }

    record Balance(OffsetDateTime at) {
    }

    private final RestClient postingService;
    private final RestClient cardSender;
    private final int rounds;

    public OutageTest(
            RestClient.Builder builder,
            @Value("${posting.url}") String postingUrl,
            @Value("${sender.url}") String senderUrl,
            @Value("${outage.rounds}") int rounds) {
        this.postingService = builder.clone().baseUrl(postingUrl).build();
        this.cardSender = builder.clone().baseUrl(senderUrl).build();
        this.rounds = rounds;
    }

    @Override
    public void run(String... args) throws InterruptedException {
        System.out.printf("%d purchases, 10 a second. Slow for %d seconds, then down for %d seconds.%n",
                PURCHASES, SLOW_SECONDS, DOWN_SECONDS);
        letItRecover(); // From an outage that somebody else started.
        warmUp();
        for (int round = 1; round <= rounds; round++) {
            System.out.printf("%n%-22s %6s %14s %14s %8s %12s %18s %15s%n", "round " + round, "lost", "charged twice",
                    "recovered in", "crashes", "turned away", "balances answered", "oldest balance");
            for (Setup setup : SETUPS) {
                System.out.printf("%-22s %s%n", setup.name(), measure(setup));
            }
        }
    }

    /** Runs at the end, and also after Ctrl+C, so the app is never left with its protection off. */
    @PreDestroy
    void leaveEverythingSwitchedOn() {
        // The protection comes first, because the next line fails if the posting service is gone.
        usePartsOfTheProtection(SETUPS.getLast().parts());
        startOutage(0, 0);
    }

    private String measure(Setup setup) throws InterruptedException {
        String run = UUID.randomUUID().toString().substring(0, 8);
        String shop = "shop-" + run;
        open(shop, 0);
        for (int i = 0; i < CUSTOMERS; i++) {
            open("customer-" + i + "-" + run, 100_000_000);
        }
        usePartsOfTheProtection(setup.parts());
        // Everybody looks at their balance once before the outage. One that was never seen cannot be saved.
        for (int i = 0; i < CUSTOMERS; i++) {
            askBalance("customer-" + i + "-" + run, new BalanceAnswers());
        }

        // The purchases that a sender without a queue is still busy with, and when each one started.
        Map<String, Long> beingSent = new ConcurrentHashMap<>();
        var balances = new BalanceAnswers();
        Outage outage = null;
        boolean recovered = false;
        long backAgain = 0;
        long lastTrouble = 0;
        long start = System.nanoTime();
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int tick = 0; tick < STOP_WAITING && !recovered; tick++) {
                long planned = start + tick * TICK_MILLIS * 1_000_000L;
                Thread.sleep(Duration.ofNanos(Math.max(0, planned - System.nanoTime())));
                if (System.nanoTime() - planned > SECOND) {
                    throw new IllegalStateException("This computer is too busy to keep up, so this run does not count");
                }
                String customer = "customer-" + tick % CUSTOMERS + "-" + run;
                if (tick == OUTAGE_STARTS) {
                    startOutage(SLOW_SECONDS, DOWN_SECONDS);
                    backAgain = System.nanoTime() + (SLOW_SECONDS + DOWN_SECONDS) * SECOND;
                }
                if (tick < PURCHASES) {
                    buy(setup, new Purchase(run + "-" + tick, customer, shop, PRICE_CENTS), beingSent, threads);
                }
                if (tick < PURCHASES && tick % 5 == 0) {
                    // A different customer each time.
                    String curious = "customer-" + tick / 5 % CUSTOMERS + "-" + run;
                    threads.execute(() -> askBalance(curious, balances));
                }

                outage = postingService.get().uri("/demo/outage").retrieve().body(Outage.class);
                Queue queue = cardSender.get().uri("/queue").retrieve().body(Queue.class);
                boolean working = outage.state().equals("WORKING");
                if (!working || Math.max(queue.oldestMillis(), oldestMillis(beingSent)) > 1_000) {
                    lastTrouble = System.nanoTime();
                } else if (tick >= PURCHASES && queue.waiting() == 0 && beingSent.isEmpty()) {
                    recovered = true;
                }
            }
        }
        String recoveredIn = recovered ? "%.1f s".formatted((lastTrouble - backAgain) / (double) SECOND) : "not at all";
        letItRecover();

        Map<String, Long> charges = chargesPerPurchase(shop);
        long chargedTwice = charges.values().stream().filter(times -> times > 1).count();
        return "%6d %14d %14s %8d %12d %18s %15s".formatted(PURCHASES - charges.size(), chargedTwice, recoveredIn,
                outage.crashes(), outage.turnedAway(), balances.answered + " of " + balances.asked,
                "%.1f s".formatted(balances.oldestMillis.get() / 1_000.0));
    }

    /** The first messages are slow while Java warms up, so these are not measured. */
    private void warmUp() throws InterruptedException {
        usePartsOfTheProtection("");
        String run = UUID.randomUUID().toString().substring(0, 8);
        open("shop-" + run, 0);
        for (int i = 0; i < CUSTOMERS; i++) {
            open("customer-" + i + "-" + run, 100_000_000);
        }
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 1_000; i++) {
                String customer = "customer-" + i % CUSTOMERS + "-" + run;
                var purchase = new Purchase(run + "-" + i, customer, "shop-" + run, PRICE_CENTS);
                buy(SETUPS.get(i % SETUPS.size()), purchase, new ConcurrentHashMap<>(), threads);
            }
        }
        for (int i = 0; i < 200; i++) {
            askBalance("customer-0-" + run, new BalanceAnswers());
        }
        letItRecover();
    }

    private void buy(Setup setup, Purchase purchase, Map<String, Long> beingSent, ExecutorService threads) {
        beingSent.put(purchase.id(), System.nanoTime());
        threads.execute(() -> {
            try {
                if (setup.savedQueue()) {
                    cardSender.post().uri("/pay").body(purchase).retrieve().toBodilessEntity();
                } else {
                    var order = new Order(purchase.id(), purchase.customer(), purchase.shop(), purchase.cents(),
                            0, !setup.chargeOnce());
                    cardSender.post().uri("/send").body(order).retrieve().toBodilessEntity();
                }
            } catch (RestClientException e) {
                // The sender gave up. The shop's account shows later if the purchase was lost.
            } finally {
                beingSent.remove(purchase.id());
            }
        });
    }

    private static long oldestMillis(Map<String, Long> beingSent) {
        long now = System.nanoTime();
        return beingSent.values().stream().mapToLong(since -> (now - since) / 1_000_000).max().orElse(0);
    }

    /** How many questions about a balance got an answer, and how old the oldest answer was. */
    private static class BalanceAnswers {
        final AtomicInteger asked = new AtomicInteger();
        final AtomicInteger answered = new AtomicInteger();
        final AtomicInteger oldestMillis = new AtomicInteger();
    }

    private void askBalance(String customer, BalanceAnswers answers) {
        answers.asked.incrementAndGet();
        try {
            Balance balance = cardSender.get().uri("/balance/{id}", customer).retrieve().body(Balance.class);
            int age = (int) Duration.between(balance.at(), OffsetDateTime.now()).toMillis();
            answers.answered.incrementAndGet();
            answers.oldestMillis.accumulateAndGet(age, Math::max);
        } catch (RestClientException e) {
            // No answer, so it is not counted.
        }
    }

    /** Ends the outage and waits until nothing is left over that could disturb the next run. */
    private void letItRecover() throws InterruptedException {
        startOutage(0, 0);
        while (cardSender.get().uri("/queue").retrieve().body(Queue.class).waiting() > 0) {
            Thread.sleep(TICK_MILLIS);
        }
    }

    private Map<String, Long> chargesPerPurchase(String shop) {
        List<Movement> movements = postingService.get().uri("/accounts/{id}/movements", shop)
                .retrieve().body(new ParameterizedTypeReference<>() { });
        return movements.stream().collect(Collectors.groupingBy(Movement::purchaseId, Collectors.counting()));
    }

    private void startOutage(int slowSeconds, int downSeconds) {
        postingService.post().uri("/demo/outage?slowSeconds={slow}&downSeconds={down}", slowSeconds, downSeconds)
                .retrieve().toBodilessEntity();
    }

    private void usePartsOfTheProtection(String parts) {
        cardSender.post().uri("/demo/protection?parts={parts}", parts).retrieve().toBodilessEntity();
    }

    private void open(String id, long openingCents) {
        postingService.post().uri("/accounts").body(new NewAccount(id, openingCents)).retrieve().toBodilessEntity();
    }
}
