package slotref;

import com.fasterxml.jackson.databind.JsonNode;
import com.servpp.service.technical.TechnicalInvocation;
import com.servpp.service.technical.TechnicalService;

/**
 * A technical service that reads the argument facts of the call it observes (fixture slot-reference-cycle-intercept).
 * When the facts refer to each other it sees the cycle cut where it closes: {@code pair.a.peer} is b, written without
 * its fact back to a. Anything else fails the call.
 */
public final class CycleObserver implements TechnicalService {
    @Override public boolean critical() { return true; }

    @Override public void handle(TechnicalInvocation event) {
        JsonNode pair = event.call().argumentFacts().path(0);
        JsonNode b = pair.path("a").path("peer");
        if (!"b".equals(b.path("code").asText())) throw new IllegalStateException("OBSERVED_FACTS_UNEXPECTED: " + pair);
        boolean cycle = "a".equals(pair.path("b").path("peer").path("code").asText());
        if (cycle && b.has("peer")) throw new IllegalStateException("OBSERVED_CYCLE_NOT_CUT: " + pair);
    }
}
