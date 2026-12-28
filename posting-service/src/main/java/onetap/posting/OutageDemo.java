package onetap.posting;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Starts an outage on purpose, and shows how it is going. Only exists with the demo profile. */
@RestController
@Profile("demo")
public class OutageDemo {

    public record Status(Outage.State state, int crashes, int turnedAway) {
    }

    private final Outage outage;

    public OutageDemo(Outage outage) {
        this.outage = outage;
    }

    /** With both at zero, it ends an outage that is still going on. */
    @PostMapping("/demo/outage")
    public Status start(@RequestParam int slowSeconds, @RequestParam int downSeconds) {
        if (slowSeconds < 0 || downSeconds < 0) {
            throw new IllegalArgumentException("Seconds cannot be below zero");
        }
        outage.start(System.currentTimeMillis(), slowSeconds * 1_000L, downSeconds * 1_000L);
        return status();
    }

    @GetMapping("/demo/outage")
    public Status status() {
        return new Status(outage.state(System.currentTimeMillis()), outage.crashes(), outage.turnedAway());
    }
}
