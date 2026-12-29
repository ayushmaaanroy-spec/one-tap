package onetap.load;

import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Sends many purchases to a running posting service, every one of them twice, and measures it.
 * At the end it checks the money: the shop must have been paid once for each purchase.
 */
@Component
@Profile("!outage")
public class LoadTest implements CommandLineRunner {

    private static final long PRICE_CENTS = 450;
    private static final int WARM_UP_PURCHASES = 2000;

    record NewAccount(String id, long openingCents) {
    }

    record Purchase(String id, String customer, String shop, long cents) {
    }

    record Balance(String id, long cents) {
    }

    private final RestClient postingService;
    private final int purchases;
    private final int senders;
    private final int customers;
    private final int rounds;

    public LoadTest(
            RestClient.Builder builder,
            @Value("${posting.url}") String url,
            @Value("${load.purchases}") int purchases,
            @Value("${load.senders}") int senders,
            @Value("${load.customers}") int customers,
            @Value("${load.rounds}") int rounds) {
        this.postingService = builder.baseUrl(url).build();
        this.purchases = purchases;
        this.senders = senders;
        this.customers = customers;
        this.rounds = rounds;
    }

    @Override
    public void run(String... args) throws InterruptedException {
        System.out.printf("%,d purchases, each sent twice, %d messages at a time, %d customers%n",
                purchases, senders, customers);
        // The first messages are slow while Java warms up, so they are sent but not measured.
        measure("/purchases", WARM_UP_PURCHASES);
        measure("/demo/double-charge", WARM_UP_PURCHASES);

        System.out.printf("%-12s %12s %10s %10s %10s %14s%n",
                "", "messages/s", "50% in", "95% in", "99% in", "charged twice");
        for (int round = 1; round <= rounds; round++) {
            System.out.println("bug, run " + round + "   " + measure("/demo/double-charge", purchases));
            System.out.println("fix, run " + round + "   " + measure("/purchases", purchases));
        }
    }

    private String measure(String path, int purchases) throws InterruptedException {
        String run = UUID.randomUUID().toString().substring(0, 8);
        String shop = "shop-" + run;
        open(shop, 0);
        for (int i = 0; i < customers; i++) {
            open("customer-" + i + "-" + run, 100_000_000);
        }

        int messages = purchases * 2;
        long[] nanos = new long[messages];
        AtomicInteger next = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();
        long start = System.nanoTime();
        try (var threads = Executors.newFixedThreadPool(senders)) {
            for (int sender = 0; sender < senders; sender++) {
                threads.submit(() -> {
                    // Messages 0 and 1 are the same purchase, 2 and 3 are the next one, and so on.
                    // Two senders take them at almost the same moment.
                    for (int message = next.getAndIncrement(); message < messages; message = next.getAndIncrement()) {
                        int number = message / 2;
                        String customer = "customer-" + number % customers + "-" + run;
                        var purchase = new Purchase(run + "-" + number, customer, shop, PRICE_CENTS);
                        long sentAt = System.nanoTime();
                        if (!send(path, purchase)) {
                            errors.incrementAndGet();
                        }
                        nanos[message] = System.nanoTime() - sentAt;
                    }
                });
            }
        }
        double seconds = (System.nanoTime() - start) / 1_000_000_000.0;
        if (errors.get() > 0) {
            throw new IllegalStateException(errors + " messages failed on " + path + ", so this run does not count");
        }

        long paid = postingService.get().uri("/accounts/{id}", shop).retrieve().body(Balance.class).cents();
        long chargedTwice = (paid - purchases * PRICE_CENTS) / PRICE_CENTS;
        var timings = new Timings(nanos);
        return "%,12.0f %7.1f ms %7.1f ms %7.1f ms %,14d".formatted(messages / seconds,
                timings.millisFor(50), timings.millisFor(95), timings.millisFor(99), chargedTwice);
    }

    private boolean send(String path, Purchase purchase) {
        try {
            postingService.post().uri(path).body(purchase).retrieve().toBodilessEntity();
            return true;
        } catch (RestClientException e) {
            return false;
        }
    }

    private void open(String id, long openingCents) {
        postingService.post().uri("/accounts").body(new NewAccount(id, openingCents)).retrieve().toBodilessEntity();
    }
}
