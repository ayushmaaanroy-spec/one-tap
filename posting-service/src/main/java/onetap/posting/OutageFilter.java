package onetap.posting;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Every request passes through here first, so this is where the outage is felt. */
@Component
@Profile("demo")
public class OutageFilter extends OncePerRequestFilter {

    /** Longer than the two seconds the card sender waits for a reply. */
    static final long SLOW_MILLIS = 3_000;

    private final Outage outage;

    public OutageFilter(Outage outage) {
        this.outage = outage;
    }

    /** The outage controls must keep working during an outage. */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().equals("/demo/outage");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain next)
            throws ServletException, IOException {
        switch (outage.messageArrived(System.currentTimeMillis())) {
            // Nothing is done. The sender gets the 503 that a proxy sends when nobody is behind it.
            case DOWN -> response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            // The work is still done, but the sender has stopped waiting by then.
            case SLOW -> {
                waitALittle();
                next.doFilter(request, response);
            }
            case WORKING, RECOVERING -> next.doFilter(request, response);
        }
    }

    private static void waitALittle() {
        try {
            Thread.sleep(SLOW_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
