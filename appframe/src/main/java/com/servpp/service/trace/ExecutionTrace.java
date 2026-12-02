package com.servpp.service.trace;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.servpp.service.repository.ObjectPropertyAccess;
import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.runtime.GeneratedServiceKind;
import com.servpp.service.runtime.PhysicalRuntimeCatalog;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Logger;

/** Appframe observers for generated S++ and repository execution. */
public final class ExecutionTrace {
    public static final String HEADER = "X-SPP-Trace-Id";
    private static final Logger LOG = Logger.getLogger("spp.invocations");
    private static final ThreadLocal<Cursor> CURRENT = new ThreadLocal<>();

    public enum Level {
        OFF, FAILURES, FULL;
        public static Level configured(String value) {
            return valueOf(PhysicalRuntimeCatalog.resolveConfigValue(value).strip().toUpperCase(Locale.ROOT));
        }
    }

    private record Cursor(Run run, Node node, Frame frame, String callSite) { }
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
        final String id;
        final Level level;
        final Node root = new Node(null);
        Run(String id, Level level) { this.id = id; this.level = level; }
    }

    public static final class Capture implements AutoCloseable {
        private final Cursor previous = CURRENT.get();
        private final Run run;
        private boolean closed;

        private Capture(String id, Level level) {
            run = new Run(id, level);
            CURRENT.set(new Cursor(run, run.root, null, ""));
        }

        public SppTrace trace() {
            var steps = new ArrayList<SppTrace.Step>();
            run.root.collect(steps);
            return new SppTrace(1, run.id, steps);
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

    public static Capture receive(String id, Level level) {
        if (id == null || !id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) return null;
        return new Capture(id, level);
    }

    public static String id() {
        var cursor = CURRENT.get();
        return cursor == null ? null : cursor.run().id;
    }

    public static boolean active() { return CURRENT.get() != null; }

    public static boolean enabled() {
        var cursor = CURRENT.get();
        return cursor != null && cursor.run().level == Level.FULL;
    }

    public static void append(SppTrace peer) {
        var cursor = CURRENT.get();
        if (enabled() && peer != null && cursor.run().id.equals(peer.id())) {
            Node child = cursor.node().add(null);
            for (var step : peer.steps()) {
                if (step.location().isEmpty() && !cursor.callSite().isEmpty())
                    step = new SppTrace.Step(step.type(), step.service(), step.kind(), cursor.callSite(), step.facts());
                child.add(step);
            }
        }
    }

    public static Object scenario(TraceSite.Provider service, Object[] arguments, Supplier<Object> action) {
        if (CURRENT.get() != null) return runScenario(service, arguments, action);
        try (var capture = new Capture(UUID.randomUUID().toString(), Level.configured(service.sppTraceLevel()))) {
            try { return runScenario(service, arguments, action); }
            finally {
                if (enabled()) LOG.info(() -> SppTrace.JSON.valueToTree(capture.trace()).toString());
            }
        }
    }

    private static Object runScenario(TraceSite.Provider service, Object[] arguments, Supplier<Object> action) {
        TraceSite site = service.sppTraceSite();
        try (var scope = enter(site, unwrap(site, arguments))) {
            try {
                Object result = action.get();
                var business = BusinessChecks.scenarioResult();
                if (enabled()) event("outcome", "", facts("accepted", business.passed(), "code", business.code()));
                return result;
            } catch (RuntimeException | Error failure) {
                scope.failed(failure);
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
        String location = site.source().isEmpty() ? cursor.callSite() : TraceSite.location(site.source());
        var frame = new Frame(site, location, arguments, cursor.frame(), cursor.callSite());
        Node node = enabled() ? cursor.node().add(step(frame, "enter", location, participants(frame))) : cursor.node();
        CURRENT.set(new Cursor(cursor.run(), node, frame, ""));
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
            if (frame != null && enabled() && !(failure instanceof com.servpp.service.transaction.BusinessTransactionRejection))
                node.add(step(frame, "error", frame.location(), facts("message", message(failure))));
        }

        @Override public void close() {
            if (frame == null) return;
            try {
                if (enabled()) node.add(step(frame, "exit", frame.location(), participants(frame)));
            } finally { restore(previous); }
        }
    }

    public static void at(String source, Runnable action) {
        var cursor = CURRENT.get();
        if (cursor == null || source.isEmpty()) { action.run(); return; }
        CURRENT.set(new Cursor(cursor.run(), cursor.node(), cursor.frame(), TraceSite.location(source)));
        try { action.run(); }
        finally { restore(cursor); }
    }

    /** Reserve the worker's position at submission, so parallel traces compare in submission order. */
    public static Runnable bind(Runnable action) {
        var cursor = CURRENT.get();
        if (cursor == null) return action;
        var branch = new Cursor(cursor.run(), enabled() ? cursor.node().add(null) : cursor.node(),
                cursor.frame(), cursor.callSite());
        return () -> {
            var previous = CURRENT.get();
            CURRENT.set(branch);
            try { action.run(); }
            finally { restore(previous); }
        };
    }

    public static boolean decision(boolean result, String source, String type, String text) {
        if (enabled())
            event(type, TraceSite.location(source), facts("passed", result, "expression", text));
        return result;
    }

    public static void query(String target, Object keys, int rowCount) {
        if (!enabled()) return;
        var cursor = CURRENT.get();
        if (cursor.frame() == null) return;
        event("query", "", facts("participant", target, "keys", keys, "rows", rowCount));
    }

    public static void transfer(String source, String from, String to, Object amount,
                                Object fromBefore, Object fromAfter, Object toBefore, Object toAfter) {
        if (enabled()) event("transfer", TraceSite.location(source), facts("from", from, "to", to, "amount", amount,
                "fromBefore", fromBefore, "fromAfter", fromAfter, "toBefore", toBefore, "toAfter", toAfter));
    }

    private static void event(String type, String location, JsonNode facts) {
        var cursor = CURRENT.get();
        Frame frame = cursor.frame();
        if (frame == null && cursor.callSite().isEmpty()) return;
        String source = location.isEmpty() && frame != null ? frame.location() : location;
        cursor.node().add(step(frame, type, source, facts));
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
