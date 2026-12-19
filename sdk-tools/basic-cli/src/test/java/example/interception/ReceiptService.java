package example.interception;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.runtime.GeneratedServiceKind;
import com.servpp.service.technical.TechnicalInvocation;
import com.servpp.service.technical.TechnicalService;
import com.servpp.service.transaction.TransactionOutcomes;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;

public final class ReceiptService implements TechnicalService {
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final List<Event> EVENTS = new ArrayList<>();
    private static Object stored;

    private record Event(String phase, String code, boolean committed, boolean replay, Throwable failure) {}
    public record Reply(Object value, String rejection) {}
    @FunctionalInterface public interface Scenario { Reply receive(String reference, long units); }

    @Override public boolean critical() { return true; }

    @Override public void handle(TechnicalInvocation event) {
        var call = event.call();
        var facts = call.argumentFacts();
        check(facts.size() == 1 && facts.get(0).path("item").path("code").isTextual(), facts.toString());
        check(event.kind() == GeneratedServiceKind.SCENARIO && event.serviceName().equals("receipts.receive"),
                event.serviceName());
        var delivery = (ObjectNode) facts.get(0).path("delivery");
        String reference = delivery.path("reference").asText();
        EVENTS.add(new Event(event.phase().name(), event.businessResult().code(), call.hasCommittedStage(),
                call.replayed(), event.failure()));
        switch (event.phase()) {
            case BEFORE -> {
                // An attempted edit to detached facts cannot change the validation input.
                long units = delivery.path("units").asLong();
                delivery.put("units", -999);
                check(call.argumentFacts().get(0).path("delivery").path("units").asLong() == units, "detached input");
                switch (reference) {
                    case "replay" -> call.complete(stored);
                    case "refuse" -> call.complete(null, new BusinessChecks.Result(false, "RECEIPT_REFUSED"));
                    case "fail" -> throw new IllegalStateException("RECEIPT_BROKEN");
                    default -> { }
                }
            }
            case AFTER -> {
                if (reference.equals("critical")) throw new IllegalStateException("CRITICAL_AFTER_BROKEN");
                if (reference.equals("first")) {
                    var receipt = (ObjectNode) call.resultFacts();
                    if (receipt.has("delivery")) ((ObjectNode) receipt.get("delivery")).put("reference", "stored");
                    else receipt.put("technicalStatus", "stored");
                    stored = readReceipt(receipt, call.resultType());
                }
                if (reference.equals("replay")) check(call.resultFacts().equals(JSON.valueToTree(stored)), "stored outcome");
            }
            case FAILURE -> throw new IllegalStateException("FAILURE_OBSERVER_BROKEN");
        }
    }

    private static Object readReceipt(JsonNode json, String type) {
        try {
            return JSON.treeToValue(json, Class.forName(type, true, Thread.currentThread().getContextClassLoader()));
        } catch (ReflectiveOperationException | java.io.IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    public static void verify(Scenario scenario, IntSupplier rows, Runnable breakStorage) {
        EVENTS.clear();
        stored = null;
        check(scenario.receive("first", 5).rejection().isEmpty(), "initial write");
        events(new Event("BEFORE", "", false, false, null), new Event("AFTER", "", true, false, null));
        check(rows.getAsInt() == 1, "committed row");
        check(scenario.receive("replay", -1).value() == stored && stored != null, "returned the stored receipt");
        events(new Event("BEFORE", "", false, false, null), new Event("AFTER", "", false, true, null));
        check(rows.getAsInt() == 1, "replay skipped the scenario");
        check("RECEIPT_REFUSED".equals(scenario.receive("refuse", 5).rejection()), "before rejection");
        events(new Event("BEFORE", "", false, false, null), new Event("AFTER", "RECEIPT_REFUSED", false, true, null));
        check("INVALID_UNITS".equals(scenario.receive("invalid", -1).rejection()), "business rejection");
        events(new Event("BEFORE", "", false, false, null), new Event("AFTER", "INVALID_UNITS", false, false, null));
        check(rows.getAsInt() == 1, "rejected calls skipped writes");
        failure(scenario, "fail", "RECEIPT_BROKEN");
        RuntimeException critical = thrown(scenario, "critical");
        check("CRITICAL_AFTER_BROKEN".equals(critical.getMessage()), critical.toString());
        events(new Event("BEFORE", "", false, false, null), new Event("AFTER", "", true, false, null),
                new Event("FAILURE", "", true, false, critical));
        check(TransactionOutcomes.outcome(critical) == TransactionOutcomes.Outcome.UNKNOWN, "critical committed outcome");
        check(rows.getAsInt() == 2, "critical after failure left committed work intact");
        breakStorage.run();
        failure(scenario, "broken-storage", null);
    }

    private static void failure(Scenario scenario, String reference, String message) {
        RuntimeException failed = thrown(scenario, reference);
        check(message == null || message.equals(failed.getMessage()), failed.toString());
        events(new Event("BEFORE", "", false, false, null), new Event("FAILURE", "", false, false, failed));
        check(failed.getSuppressed().length == 1
                && "FAILURE_OBSERVER_BROKEN".equals(failed.getSuppressed()[0].getMessage()), "original failure preserved");
    }

    private static RuntimeException thrown(Scenario scenario, String reference) {
        try {
            scenario.receive(reference, 5);
            throw new AssertionError("Expected failure for " + reference);
        } catch (RuntimeException failure) {
            return failure;
        }
    }

    private static void events(Event... expected) {
        check(EVENTS.equals(List.of(expected)), EVENTS.toString());
        EVENTS.clear();
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
