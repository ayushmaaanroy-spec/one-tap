package onetap.sender;

import java.util.EnumSet;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Which parts of the outage protection are switched on. Normally that is all of them.
 * The outage test switches them on one at a time, to measure what each one adds.
 */
@Component
public class Protection {

    public enum Part { BACKOFF, CIRCUIT_BREAKER, RATE_LIMIT, SAVED_BALANCE }

    private volatile Set<Part> on = EnumSet.allOf(Part.class);

    public boolean has(Part part) {
        return on.contains(part);
    }

    public void use(Set<Part> parts) {
        on = Set.copyOf(parts);
    }
}
