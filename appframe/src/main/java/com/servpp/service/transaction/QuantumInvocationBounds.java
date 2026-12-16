package com.servpp.service.transaction;

import com.servpp.service.runtime.RoleArgumentAliases;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/** Invocation metadata. Enforcement belongs to the selected quantum commit implementation. */
public final class QuantumInvocationBounds {
    private static final ThreadLocal<List<Bound>> CURRENT = new ThreadLocal<>();
    private QuantumInvocationBounds() { }
    public record Bound(Object participant, String property, Object minimum, Object maximum,
                        com.servpp.service.numeric.NumericAdapter<?> adapter) { }
    /**
     * An endpoint that depends on the member it is checked for ({@code accounts.balance: [accounts.floor, null]}).
     * Applied to each member of a collection participant when the bounds are captured; it may return null (no limit).
     */
    public record PerMember<T>(java.util.function.Function<T, Object> endpoint) {
        @SuppressWarnings("unchecked")
        Object at(Object member) { return ((java.util.function.Function<Object, Object>) (java.util.function.Function<?, Object>) endpoint).apply(member); }
    }
    public static <T> PerMember<T> perMember(java.util.function.Function<T, Object> endpoint) { return new PerMember<>(endpoint); }
    public static List<Bound> current() {
        List<Bound> bounds = CURRENT.get();
        return bounds == null ? List.of() : bounds;
    }
    public static void execute(List<Bound> bounds, Runnable update) {
        List<Bound> previous = CURRENT.get();
        List<Bound> captured = expand(bounds);
        if (!captured.isEmpty()) SourceTransactionBoundary.requireQuantumExecution();
        CURRENT.set(captured);
        try { update.run(); }
        finally { if (previous == null) CURRENT.remove(); else CURRENT.set(previous); }
    }
    public static boolean hasLimits(List<Bound> bounds) {
        return bounds.stream().anyMatch(bound -> bound.minimum() != null || bound.maximum() != null);
    }
    /** Intersect declarations from every path that reached this object and field. */
    public static Bound find(Object participant, String property) {
        Bound result = null;
        for (Bound bound : current()) {
            if (!RoleArgumentAliases.matches(participant, property, bound.participant(), bound.property())) continue;
            if (result == null) {
                result = bound;
                continue;
            }
            Object minimum = result.minimum();
            Object maximum = result.maximum();
            if (bound.minimum() != null && (minimum == null || decimal(bound.minimum()).compareTo(decimal(minimum)) > 0))
                minimum = bound.minimum();
            if (bound.maximum() != null && (maximum == null || decimal(bound.maximum()).compareTo(decimal(maximum)) < 0))
                maximum = bound.maximum();
            result = new Bound(participant, property, minimum, maximum, result.adapter());
        }
        return result;
    }
    /** Local APP projection retains the bounds when the provider has a different Java model. */
    public static List<Bound> project(Object[] source, Object[] target) {
        List<Bound> result = new ArrayList<>();
        for (Bound bound : current()) {
            boolean mapped = false;
            for (int i = 0; i < source.length; i++) {
                List<Object> originals = members(source[i]), projected = members(target[i]);
                for (int j = 0; j < originals.size(); j++) {
                    if (originals.get(j) != bound.participant()) continue;
                    if (originals.size() != projected.size())
                        throw new IllegalStateException("QUANTUM_BOUND_PROJECTION_MISMATCH");
                    result.add(new Bound(projected.get(j), bound.property(), bound.minimum(), bound.maximum(), bound.adapter()));
                    mapped = true;
                }
            }
            if (!mapped) throw new IllegalStateException("QUANTUM_BOUND_PARTICIPANT_NOT_PROJECTED");
        }
        return List.copyOf(result);
    }
    private static List<Bound> expand(List<Bound> bounds) {
        List<Bound> captured = new ArrayList<>();
        for (Bound bound : bounds) {
            boolean perMember = bound.minimum() instanceof PerMember<?> || bound.maximum() instanceof PerMember<?>;
            if (!perMember) checkInterval(bound.minimum(), bound.maximum(), bound.adapter());
            for (Object member : members(bound.participant())) {
                if (member == null) throw new IllegalStateException("QUANTUM_PARTICIPANT_REQUIRED");
                Object minimum = bound.minimum() instanceof PerMember<?> function ? function.at(member) : bound.minimum();
                Object maximum = bound.maximum() instanceof PerMember<?> function ? function.at(member) : bound.maximum();
                if (perMember) checkInterval(minimum, maximum, bound.adapter());
                if (bound.property().indexOf('.') < 0) { captured.add(new Bound(member, bound.property(), minimum, maximum, bound.adapter())); continue; }
                // a graph path such as receive.balance: the position is the last field of the object the path reaches
                int cut = bound.property().lastIndexOf('.');
                Object holder = member;
                for (String step : bound.property().substring(0, cut).split("\\.")) {
                    if (holder == null) break;
                    holder = step(holder, step);
                }
                // an absent link holds no position, so nothing can be debited there
                if (holder != null) for (Object leaf : members(holder))
                    if (leaf != null) captured.add(new Bound(leaf, bound.property().substring(cut + 1), minimum, maximum, bound.adapter()));
            }
        }
        return List.copyOf(captured);
    }
    private static Object step(Object holder, String field) {
        String name = Character.toUpperCase(field.charAt(0)) + field.substring(1);
        for (String getter : new String[]{"get" + name, "is" + name, field}) {
            try {
                var method = holder.getClass().getMethod(getter);
                method.setAccessible(true);
                return method.invoke(holder);
            } catch (NoSuchMethodException skip) { continue; }
            catch (ReflectiveOperationException failure) { throw new IllegalStateException("QUANTUM_BOUND_PATH_UNREADABLE: " + field, failure); }
        }
        throw new IllegalStateException("QUANTUM_BOUND_PATH_UNREADABLE: " + holder.getClass().getSimpleName() + "." + field);
    }
    private static void checkInterval(Object minimum, Object maximum, com.servpp.service.numeric.NumericAdapter<?> adapter) {
        if (minimum != null && maximum != null && compare(minimum, maximum, adapter) > 0)
            SourceTransactionBoundary.rejectCurrent("QUANTUM_INTERVAL_INVALID");
    }
    private static List<Object> members(Object participant) {
        if (participant == null) throw new IllegalStateException("QUANTUM_PARTICIPANT_REQUIRED");
        List<Object> members = new ArrayList<>();
        if (participant instanceof Iterable<?> values) values.forEach(members::add);
        else if (participant.getClass().isArray()) {
            for (int i = 0; i < Array.getLength(participant); i++) members.add(Array.get(participant, i));
        } else members.add(participant);
        return members;
    }
    @SuppressWarnings("unchecked")
    private static int compare(Object left, Object right, com.servpp.service.numeric.NumericAdapter<?> adapter) {
        if (adapter != null) return ((com.servpp.service.numeric.NumericAdapter<Object>) adapter).compare(left, right);
        return decimal(left).compareTo(decimal(right));
    }
    /** Codec used by the existing decimal conservation ledger, not a universal SPP number type. */
    public static BigDecimal decimal(Object number) {
        if (number == null) return null;
        if (number instanceof BigDecimal value) return value;
        if (number instanceof BigInteger value) return new BigDecimal(value);
        if (number instanceof Number value) return new BigDecimal(value.toString());
        throw new IllegalStateException("QUANTUM_LEDGER_NUMBER_CODEC_UNSUPPORTED");
    }
}
