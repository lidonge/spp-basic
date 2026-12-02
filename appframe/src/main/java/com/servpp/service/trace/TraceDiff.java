package com.servpp.service.trace;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.Function;

/** Compares traces by logical execution order. Trace IDs and source-line movement do not affect equality. */
public final class TraceDiff {
    public record Difference(int step, SppTrace.Step expectedStep, SppTrace.Step actualStep,
                             String field, String expected, String actual) {
        public String format() {
            SppTrace.Step site = expectedStep == null ? actualStep : expectedStep;
            var text = new StringBuilder("First divergence at step ").append(step)
                    .append(" (").append(site.type()).append(' ').append(site.service()).append(")");
            if (!site.location().isEmpty()) text.append(" at ").append(site.location());
            if (expectedStep != null && actualStep != null && !actualStep.location().isEmpty()
                    && !expectedStep.location().equals(actualStep.location()))
                text.append(" [actual at ").append(actualStep.location()).append("]");
            if (!field.isEmpty()) text.append("\n  ").append(field);
            return text.append("\n  expected: ").append(expected).append("\n  actual:   ").append(actual).toString();
        }
    }

    public record Deployment<R>(String name, Function<R, SppTrace> run) { }

    public record Comparison(String expectedDeployment, String actualDeployment,
                             SppTrace expected, SppTrace actual) {
        public Optional<Difference> firstDivergence() { return first(expected, actual); }

        public void requireSame() {
            firstDivergence().ifPresent(difference -> {
                throw new AssertionError(expectedDeployment + " vs " + actualDeployment + "\n" + difference.format());
            });
        }
    }

    private record ValueDifference(String field, JsonNode expected, JsonNode actual) { }

    private TraceDiff() { }

    /** Each deployment callback constructs fresh participants and runs against its own seeded state. */
    public static <R> Comparison compareDeployments(R request, Deployment<R> local, Deployment<R> second) {
        return new Comparison(local.name(), second.name(), local.run().apply(request), second.run().apply(request));
    }

    public static Optional<Difference> first(SppTrace expected, SppTrace actual) {
        var left = expected.steps();
        var right = actual.steps();
        int common = Math.min(left.size(), right.size());
        for (int index = 0; index < common; index++) {
            var a = left.get(index);
            var b = right.get(index);
            if (!sameStep(a, b)) {
                if (index + 1 < right.size() && sameStep(a, right.get(index + 1)))
                    return Optional.of(missing(index, null, b));
                if (index + 1 < left.size() && sameStep(left.get(index + 1), b))
                    return Optional.of(missing(index, a, null));
                return Optional.of(missing(index, a, b));
            }
            var difference = compare("", a.facts(), b.facts());
            if (difference != null) {
                return Optional.of(new Difference(index + 1, a, b, difference.field(),
                        display(difference.expected()), display(difference.actual())));
            }
        }
        if (left.size() == right.size()) return Optional.empty();
        return Optional.of(missing(common, common < left.size() ? left.get(common) : null,
                common < right.size() ? right.get(common) : null));
    }

    private static boolean sameStep(SppTrace.Step a, SppTrace.Step b) {
        return a.type().equals(b.type()) && a.service().equals(b.service()) && a.kind().equals(b.kind());
    }

    private static Difference missing(int index, SppTrace.Step expected, SppTrace.Step actual) {
        return new Difference(index + 1, expected, actual, "execution step", describe(expected), describe(actual));
    }

    private static String describe(SppTrace.Step step) {
        return step == null ? "<no step>" : step.type() + " " + step.service()
                + (step.location().isEmpty() ? "" : " at " + step.location());
    }

    private static ValueDifference compare(String path, JsonNode left, JsonNode right) {
        if (left == null || right == null)
            return left == right ? null : new ValueDifference(path, left, right);
        if (left.isNumber() && right.isNumber()) {
            return left.decimalValue().compareTo(right.decimalValue()) == 0 ? null : new ValueDifference(path, left, right);
        }
        if (left.isObject() && right.isObject()) {
            var names = new TreeSet<String>();
            left.fieldNames().forEachRemaining(names::add);
            right.fieldNames().forEachRemaining(names::add);
            for (String name : names) {
                var mismatch = compare(path.isEmpty() ? name : path + "." + name, left.get(name), right.get(name));
                if (mismatch != null) return mismatch;
            }
            return null;
        }
        if (left.isArray() && right.isArray()) {
            for (int index = 0; index < Math.max(left.size(), right.size()); index++) {
                var mismatch = compare(path + "[" + index + "]", left.get(index), right.get(index));
                if (mismatch != null) return mismatch;
            }
            return null;
        }
        return left.equals(right) ? null : new ValueDifference(path, left, right);
    }

    private static String display(JsonNode value) { return value == null ? "<missing>" : value.toString(); }
}
