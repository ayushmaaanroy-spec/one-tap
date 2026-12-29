package onetap.sender;

import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Switches parts of the protection off, to measure the others. Only exists with the demo profile. */
@RestController
@Profile("demo")
public class ProtectionDemo {

    private final Protection protection;

    public ProtectionDemo(Protection protection) {
        this.protection = protection;
    }

    /** The parts that are not named are switched off. */
    @PostMapping("/demo/protection")
    public void use(@RequestParam Set<Protection.Part> parts) {
        protection.use(parts);
    }
}
