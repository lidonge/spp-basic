package com.servpp.service.trace;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.servpp.service.repository.ObjectPropertyAccess;
import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.runtime.GeneratedServiceKind;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Logger;

/** Appframe observers for generated S++ and repository execution. */
public final class ExecutionTrace {
    public static final String HEADER = "X-SPP-Trace-Id";
    public static final String COLLECT_HEADER = "X-SPP-Trace-Collect";
    private static final Logger LOG = Logger.getLogger("spp.invocations");
    private static final ThreadLocal<Cursor> CURRENT = new ThreadLocal<>();

    public enum Level {
        OFF, FAILURES, FULL;
        public static Level configured(String value) {
            return valueOf(value.strip().toUpperCase(Locale.ROOT));
        }
    }

    private record Cursor(Run run, Node node, Frame frame, String callSite, Decision decision) { }
    private record Decision(String location, String condition) { }
    record Frame(TraceSite site, String location, Object[] arguments, Frame parent, String parentLocation) { }

    private static final class Node {
        private final SppTrace.Step step;
        private final List<Node> children = new ArrayList<>();

        Node(SppTrace.Step step) { this.step = step; }

        synchronized Node add(SppTrace.Step value) {
            var child = new Node(value);
            children.add(child);
            return child;
        }

        synchronized void collect(List<SppTrace.Step> output) {
            if (step != null) output.add(step);
            for (var child : children) child.collect(output);
        }
    }

    private static final class Run {
        // Count both steps and their facts. One participant can contain thousands of rows.
        private static final int TEST_BUDGET = 262_144;
        final String id;
        final Level level;
        final Node root = new Node(null);
        private final boolean bounded;
        private int remaining = TEST_BUDGET;
        private volatile boolean truncated;
        private SppTrace.Step outcome;
        final Map<Throwable, SppFailure> failures = new IdentityHashMap<>();
        final Map<String, SppFailure> rejections = new HashMap<>();
        volatile SppFailure reported;

        Run(String id, Level level, boolean bounded) {
            this.id = id;
            this.level = level;
            this.bounded = bounded;
        }

        Node add(Node parent, SppTrace.Step step) {
            if (!bounded) return parent.add(step);
            return retain(parent, step);
        }

        private synchronized Node retain(Node parent, SppTrace.Step step) {
            if (!truncated && --remaining >= 0 && (step == null || fits(step.facts())))
                return parent.add(step);
            if (!truncated) {
                truncated = true;
                parent.add(step(null, "truncated", step == null ? "" : step.location(),
                        facts("reason", "Native test trace budget exceeded")));
            }
            if (step != null && step.type().equals("outcome")) outcome = step;
            return parent;
        }

        private boolean fits(JsonNode value) {
            // Charge long strings as well as container entries and scalar nodes.
            remaining -= 1 + (value.isTextual() ? value.textValue().length() / 64 : 0);
            if (remaining < 0) return false;
            for (var child : value) if (!fits(child)) return false;
            return true;
        }

        synchronized SppFailure failure(Throwable failure, Cursor cursor) {
            var seen = java.util.Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
            for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
                var details = failures.get(cause);
                if (details != null) return details;
            }
            var details = detail(cursor, message(failure), failure);
            failures.put(failure, details);
            return details;
        }

        synchronized SppFailure rejection(String code, Cursor cursor, boolean remember) {
            var previous = rejections.get(code);
            if (previous != null && (!remember || cursor.decision() == null)) return previous;
            var details = level == Level.OFF ? new SppFailure(id, true, code, List.of(),
                    SppTrace.JSON.createObjectNode(), null) : detail(cursor, code, null);
            if (remember) rejections.put(code, details);
            return details;
        }

        private SppFailure detail(Cursor cursor, String code, Throwable failure) {
            var decision = cursor.decision();
            return SppFailure.from(id, cursor.frame(), code, failure,
                    decision == null ? cursor.callSite() : decision.location(),
                    decision == null ? "" : decision.condition());
        }
    }

    public static final class Capture implements AutoCloseable {
        private final Cursor previous = CURRENT.get();
        private final Run run;
        private boolean closed;

        private Capture(String id, Level level) {
            this(id, level, false);
        }

        private Capture(String id, Level level, boolean bounded) {
            run = new Run(id, level, bounded);
            CURRENT.set(new Cursor(run, run.root, null, "", null));
        }

        public SppTrace trace() {
            var steps = new ArrayList<SppTrace.Step>();
            run.root.collect(steps);
            if (run.outcome != null) steps.add(run.outcome);
            return new SppTrace(1, run.id, steps);
        }

        public SppFailure failure() { return run.reported; }

        /** Finish a directly captured atomic test or authenticated remote invocation. */
        public void complete(Throwable failure, String rejection) {
            if (run.reported != null) return;
            var cursor = CURRENT.get();
            if (failure instanceof com.servpp.service.transaction.BusinessTransactionRejection && rejection != null)
                run.reported = run.rejection(rejection, cursor, false);
            else if (failure != null) run.reported = run.failure(failure, cursor);
            else if (rejection != null) run.reported = run.rejection(rejection, cursor, false);
        }

        public void publish() {
            var failure = run.reported;
            try {
                if (failure != null) {
                    String output = run.level == Level.OFF && failure.rejected() ? failure.summary()
                            : failure.format(Boolean.getBoolean("spp.trace.javaFrames"));
                    if (failure.rejected()) LOG.info(output); else LOG.warning(output);
                }
                if (run.level == Level.FULL) LOG.info(() -> SppTrace.JSON.valueToTree(trace()).toString());
            } catch (RuntimeException ignored) { /* Diagnostics cannot change a completed invocation. */ }
        }

        @Override public void close() {
            if (closed) return;
            closed = true;
            restore(previous);
        }
    }

    private ExecutionTrace() { }

    /** Captures one test or request without depending on application log configuration. */
    public static Capture capture() { return new Capture(UUID.randomUUID().toString(), Level.FULL); }

    /** Native tests keep a bounded prefix and the scenario outcome for each request. */
    public static Capture captureForTest() {
        return new Capture(UUID.randomUUID().toString(), Level.FULL, true);
    }

    public static Capture receive(String id, Level level) {
        if (id == null || !id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) return null;
        return new Capture(id, level);
    }

    public static String id() {
        var cursor = CURRENT.get();
        return cursor == null ? null : cursor.run().id;
    }

    public static boolean active() { return CURRENT.get() != null; }

    /** True when the running invocation keeps no trace detail (no capture, or level OFF): the generated direct path may run. */
    public static boolean quiet() {
        var cursor = CURRENT.get();
        return cursor == null || cursor.run().level == Level.OFF;
    }

    public static boolean enabled() {
        var cursor = CURRENT.get();
        return cursor != null && cursor.run().level == Level.FULL;
    }

    private static boolean recording() {
        var cursor = CURRENT.get();
        return cursor != null && cursor.run().level == Level.FULL && !cursor.run().truncated;
    }

    public static void append(SppTrace peer) {
        var cursor = CURRENT.get();
        if (recording() && peer != null && cursor.run().id.equals(peer.id())) {
            Node child = cursor.run().add(cursor.node(), null);
            for (var step : peer.steps()) {
                if (!recording()) break;
                if (step.location().isEmpty() && !location(cursor).isEmpty())
                    step = new SppTrace.Step(step.type(), step.service(), step.kind(), location(cursor), step.facts());
                cursor.run().add(child, step);
            }
        }
    }

    public static Object scenario(TraceSite.Provider service, Object[] arguments, Supplier<Object> action) {
        if (CURRENT.get() != null) return runScenario(service, arguments, action);
        try (var capture = new Capture(UUID.randomUUID().toString(), Level.configured(service.sppTraceLevel()))) {
            try { return runScenario(service, arguments, action); }
            finally { capture.publish(); }
        }
    }

    private static Object runScenario(TraceSite.Provider service, Object[] arguments, Supplier<Object> action) {
        TraceSite site = service.sppTraceSite();
        try (var scope = enter(site, unwrap(site, arguments))) {
            try {
                Object result = action.get();
                var business = BusinessChecks.scenarioResult();
                var cursor = CURRENT.get();
                if (!business.passed()) cursor.run().reported = cursor.run().rejection(business.code(), cursor, false);
                if (enabled()) event("outcome", "", facts("accepted", business.passed(), "code", business.code()));
                return result;
            } catch (RuntimeException | Error failure) {
                scope.failed(failure);
                var cursor = CURRENT.get();
                cursor.run().reported = cursor.run().failure(failure, cursor);
                throw failure;
            }
        }
    }

    /** Reads the generated request envelope when the service uses one. */
    public static Object[] unwrap(TraceSite site, Object[] arguments) {
        if (arguments == null || arguments.length == 0) return new Object[0];
        Object request = arguments[arguments.length - 1];
        if (request == null || !site.requestEnvelope()) return arguments;
        var values = new Object[site.participants().size()];
        try {
            for (int index = 0; index < values.length; index++)
                values[index] = ObjectPropertyAccess.read(request, site.participants().get(index));
            return values;
        } catch (RuntimeException unavailable) {
            return arguments;
        }
    }

    public static Scope enter(TraceSite site, Object[] arguments) {
        var cursor = CURRENT.get();
        if (cursor == null || (cursor.frame() != null && cursor.frame().site() == site)) return Scope.INACTIVE;
        String location = site.source().isEmpty() ? location(cursor) : TraceSite.location(site.source());
        var frame = new Frame(site, location, arguments == null ? new Object[0] : arguments, cursor.frame(), cursor.callSite());
        Node node = recording() ? cursor.run().add(cursor.node(), step(frame, "enter", location, participants(frame)))
                : cursor.node();
        CURRENT.set(new Cursor(cursor.run(), node, frame, "", null));
        return new Scope(cursor, frame, node);
    }

    public static final class Scope implements AutoCloseable {
        private static final Scope INACTIVE = new Scope(null, null, null);
        private final Cursor previous;
        private final Frame frame;
        private final Node node;

        private Scope(Cursor previous, Frame frame, Node node) {
            this.previous = previous;
            this.frame = frame;
            this.node = node;
        }

        public void failed(Throwable failure) {
            if (frame == null) return;
            if (failure instanceof com.servpp.service.transaction.BusinessTransactionRejection) {
                rejected(message(failure));
            } else {
                var cursor = CURRENT.get();
                var details = cursor.run().failure(failure, cursor);
                if (recording()) {
                    String location = details.frames().isEmpty() ? frame.location() : details.frames().getLast().location();
                    cursor.run().add(node, step(frame, "error", location, facts("message", message(failure))));
                }
            }
        }

        @Override public void close() {
            if (frame == null) return;
            try {
                if (recording()) previous.run().add(node, step(frame, "exit", frame.location(), participants(frame)));
            } finally { restore(previous); }
        }
    }

    public static void at(String source, Runnable action) {
        var cursor = CURRENT.get();
        if (cursor == null || source.isEmpty()) { action.run(); return; }
        CURRENT.set(new Cursor(cursor.run(), cursor.node(), cursor.frame(), TraceSite.location(source), null));
        try { action.run(); }
        finally { restore(cursor); }
    }

    /** Reserve the worker's position at submission, so parallel traces compare in submission order. */
    public static Runnable bind(Runnable action) {
        var cursor = CURRENT.get();
        if (cursor == null) return action;
        var branch = new Cursor(cursor.run(), recording() ? cursor.run().add(cursor.node(), null) : cursor.node(),
                cursor.frame(), cursor.callSite(), cursor.decision());
        return () -> {
            var previous = CURRENT.get();
            CURRENT.set(branch);
            try { action.run(); }
            finally { restore(previous); }
        };
    }

    public static boolean decision(boolean result, String source, String type, String text) {
        var cursor = CURRENT.get();
        if (cursor == null || cursor.run().level == Level.OFF) return result;
        String location = TraceSite.location(source);
        if (recording()) event(type, location, facts("passed", result, "expression", text));
        if (type.equals("require") || type.equals("check")) {
            var decision = result ? null : new Decision(location, text);
            CURRENT.set(new Cursor(cursor.run(), cursor.node(), cursor.frame(), cursor.callSite(), decision));
            if (!result && type.equals("check") && text.startsWith("identify("))
                rejected(BusinessChecks.lastResult().code());
        }
        return result;
    }

    public static void rejected(String code) {
        var cursor = CURRENT.get();
        if (cursor != null && cursor.run().level != Level.OFF && cursor.frame() != null)
            cursor.run().rejection(code, cursor, true);
    }

    public static void choice(String source, String label) {
        if (recording()) event("branch", TraceSite.location(source), facts("case", label));
    }

    public static void query(String target, Object keys, int rowCount) {
        if (!recording()) return;
        var cursor = CURRENT.get();
        if (cursor.frame() == null) return;
        event("query", "", facts("participant", target, "keys", keys, "rows", rowCount));
    }

    /** A typed key read of the generated direct path: one query step, rows by the identity the read confirmed. */
    public static void directRead(String target, Object participant) {
        if (recording()) query(target, java.util.List.of(), com.servpp.service.runtime.ParticipantIdentity.isIdentified(participant) ? 1 : 0);
    }

    public static void transfer(String source, String from, String to, Object amount,
                                Object fromBefore, Object fromAfter, Object toBefore, Object toAfter) {
        if (recording()) event("transfer", TraceSite.location(source), facts("from", from, "to", to, "amount", amount,
                "fromBefore", fromBefore, "fromAfter", fromAfter, "toBefore", toBefore, "toAfter", toAfter));
    }

    private static String location(Cursor cursor) {
        if (!cursor.callSite().isEmpty()) return cursor.callSite();
        return cursor.frame() == null ? "" : cursor.frame().location();
    }

    private static void event(String type, String location, JsonNode facts) {
        var cursor = CURRENT.get();
        Frame frame = cursor.frame();
        if (frame == null && cursor.callSite().isEmpty()) return;
        String source = location.isEmpty() && frame != null ? frame.location() : location;
        cursor.run().add(cursor.node(), step(frame, type, source, facts));
    }

    private static SppTrace.Step step(Frame frame, String type, String location, JsonNode facts) {
        return new SppTrace.Step(type, frame == null ? "" : frame.site().name(),
                frame == null ? GeneratedServiceKind.UNKNOWN.name() : frame.site().kind().name(), location, facts);
    }

    static String message(Throwable failure) {
        return failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
    }

    static ObjectNode participants(Frame frame) {
        var values = SppTrace.JSON.createObjectNode();
        for (int index = 0; index < frame.arguments().length; index++) {
            String name = index < frame.site().participants().size()
                    ? frame.site().participants().get(index) : "argument" + (index + 1);
            values.set(name, snapshot(frame.arguments()[index]));
        }
        return values;
    }

    private static ObjectNode facts(Object... pairs) {
        var facts = SppTrace.JSON.createObjectNode();
        for (int index = 0; index < pairs.length; index += 2)
            facts.set((String) pairs[index], snapshot(pairs[index + 1]));
        return facts;
    }

    private static JsonNode snapshot(Object value) {
        try { return SppTrace.JSON.valueToTree(value); }
        catch (RuntimeException unavailable) {
            return SppTrace.JSON.createObjectNode().put("$unavailable", value.getClass().getSimpleName());
        }
    }

    private static void restore(Cursor cursor) {
        if (cursor == null) CURRENT.remove();
        else CURRENT.set(cursor);
    }
}
