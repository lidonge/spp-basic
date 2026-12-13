package com.servpp.sdk.testgen;

import com.servpp.lang.antlr.SppParser;
import com.servpp.lang.models.SppClass;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Generates native S++ tests ({@code .spptest}) from the compiled model of one domain, by rule (no AI):
 * <ul>
 * <li>{@code boundary}: every {@code require} of an atomic check, on and either side of each boundary, each enum
 *     member and each blank/unset text; the expected outcome is derived from the rule itself.</li>
 * <li>{@code conservation}: every straight-line quantum update; expected positions are derived from the transfers,
 *     and the test runner asserts conservation on every run (E4).</li>
 * <li>{@code calculation}: every atomic calculate over scalar participants, with two input profiles; the expected
 *     values are recorded from the current build (C18: business values come from current behaviour and must be
 *     confirmed by the developer).</li>
 * </ul>
 * Rule-derived expectations are also run once against the current build; a test the build disagrees with is
 * reported, never silently rewritten.
 */
final class Generator {
    /** One generated test; {@code probes} are output paths still to be recorded from the current build. */
    static final class Test {
        final String kind, service, name;
        final Map<String, Map<String, Object>> given;
        final List<String> expectations = new ArrayList<>();
        final List<String> probes = new ArrayList<>();
        Test(String kind, String service, String name, Map<String, Map<String, Object>> given) {
            this.kind = kind; this.service = service; this.name = name; this.given = given;
        }
    }

    record Skip(String service, String kind, String reason) { }

    final Model model;
    final List<Test> tests = new ArrayList<>();
    final List<Skip> skipped = new ArrayList<>();

    Generator(Model model) { this.model = model; }

    Generator generate() {
        for (Model.Service service : model.services.values()) {
            try {
                switch (service.kind()) {
                    case "check" -> boundary(service);
                    case "quantum" -> conservation(service);
                    case "calculate" -> calculation(service);
                    default -> { }
                }
            } catch (Expr.Unsupported unsupported) {
                skipped.add(new Skip(service.name(), service.kind(), unsupported.getMessage()));
            }
        }
        return this;
    }

    // ------------------------------------------------------------------ rule boundary tests (atomic check)
    private record Require(SppParser.ExpressionContext condition, String code) { }

    private void boundary(Model.Service service) {
        var requires = new ArrayList<Require>();
        for (var statement : service.tree().calculationBody().calculationStatement()) {
            if (statement.getStart().getText().equals("require") && statement.expression() != null) {
                String code = statement.rejectionCode().getText();
                requires.add(new Require(statement.expression(), code.substring(code.lastIndexOf('.') + 1)));
            } else throw new Expr.Unsupported("statement other than require: " + statement.getStart().getText());
        }
        if (requires.isEmpty()) throw new Expr.Unsupported("no require");
        var expr = new Expr(model, service);
        Map<String, Set<Object>> candidates = new LinkedHashMap<>();
        for (Require require : requires) expr.candidates(require.condition(), candidates);
        if (candidates.isEmpty()) throw new Expr.Unsupported("no participant field in the rules");
        var paths = new ArrayList<>(candidates.keySet());
        Map<String, Object> baseline = new LinkedHashMap<>();
        int[] budget = {20_000};
        if (!satisfy(expr, requires, paths, candidates, 0, baseline, budget))
            throw new Expr.Unsupported("no assignment satisfies every require");
        var cases = new LinkedHashMap<String, Map<String, Object>>();
        cases.put(baseline.toString(), new LinkedHashMap<>(baseline));
        for (String path : paths)
            for (Object value : candidates.get(path)) {
                var variant = new LinkedHashMap<>(baseline);
                variant.put(path, value);
                cases.putIfAbsent(variant.toString(), variant);
            }
        int index = 0;
        for (var assignment : cases.values()) {
            String outcome = outcome(expr, requires, assignment);
            String varied = describe(assignment, baseline);
            var test = new Test("boundary", service.name(),
                    service.name() + " #" + (++index) + " " + varied + " -> " + outcome, nest(assignment));
            test.expectations.add(outcome.equals("accepted") ? "expect accepted;" : "expect " + outcome + ";");
            tests.add(test);
        }
    }

    private boolean satisfy(Expr expr, List<Require> requires, List<String> paths, Map<String, Set<Object>> candidates,
                            int index, Map<String, Object> assignment, int[] budget) {
        if (--budget[0] < 0) return false;
        if (index == paths.size()) return outcome(expr, requires, assignment).equals("accepted");
        String path = paths.get(index);
        for (Object value : candidates.get(path)) {
            assignment.put(path, value);
            if (satisfy(expr, requires, paths, candidates, index + 1, assignment, budget)) return true;
        }
        assignment.remove(path);
        return false;
    }

    private static String outcome(Expr expr, List<Require> requires, Map<String, Object> assignment) {
        for (Require require : requires)
            if (!Expr.truth(expr.eval(require.condition(), assignment))) return "rejected " + require.code();
        return "accepted";
    }

    private static String describe(Map<String, Object> assignment, Map<String, Object> baseline) {
        var parts = new ArrayList<String>();
        for (var entry : assignment.entrySet())
            if (!entry.getValue().equals(baseline.get(entry.getKey())) || assignment.equals(baseline))
                parts.add(entry.getKey() + "=" + entry.getValue());
        return assignment.equals(baseline) ? "baseline " + String.join(", ", parts) : String.join(", ", parts);
    }

    // ------------------------------------------------------------------ conservation tests (quantum update)
    private record Transfer(String from, String to, SppParser.ExpressionContext amount) { }

    private void conservation(Model.Service service) {
        if (!service.scalarParams()) throw new Expr.Unsupported("participant collection (loop over transfers)");
        var transfers = new ArrayList<Transfer>();
        for (var statement : service.tree().calculationBody().calculationStatement()) {
            if (statement.quantumTransfer() == null) throw new Expr.Unsupported("statement other than a transfer");
            var t = statement.quantumTransfer();
            transfers.add(new Transfer(t.qualifiedName(0).getText(), t.qualifiedName(1).getText(), t.expression()));
        }
        var expr = new Expr(model, service);
        // Positions start at 0: the runner treats some positions (e.g. a settlement account) as global, whose opening
        // value is not the unit test's given value, so only the movement is asserted. Bounds live at the call site.
        for (BigDecimal amount : List.of(new BigDecimal(30), BigDecimal.ONE)) {
            Map<String, Object> start = new LinkedHashMap<>();
            for (Transfer t : transfers) {
                start.putIfAbsent(t.from(), Expr.scaled(BigDecimal.ZERO, quantum(service, t.from())));
                start.putIfAbsent(t.to(), Expr.scaled(BigDecimal.ZERO, quantum(service, t.to())));
                String amountPath = expr.path(t.amount());
                if (amountPath != null) start.putIfAbsent(amountPath, Expr.scaled(amount, model.resolve(service, amountPath)));
            }
            Map<String, BigDecimal> end = new LinkedHashMap<>();
            for (Transfer t : transfers) {                       // every read sees the positions as they were at the start
                BigDecimal moved = Expr.number(expr.eval(t.amount(), start));
                end.merge(t.from(), Expr.number(start.get(t.from())).subtract(moved), (a, b) -> a.subtract(moved));
                end.merge(t.to(), Expr.number(start.get(t.to())).add(moved), (a, b) -> a.add(moved));
            }
            var test = new Test("conservation", service.name(), service.name() + " moves " + amount + " [conservation]", nest(start));
            test.expectations.add("expect accepted;");
            for (var entry : end.entrySet())
                test.expectations.add("expect " + entry.getKey() + " == " + literal(Expr.scaled(entry.getValue(),
                        quantum(service, entry.getKey()))) + ";");
            tests.add(test);
        }
    }

    private Model.Type quantum(Model.Service service, String path) {
        Model.Type type = model.resolve(service, path);
        if (type == null || !type.numeric()) throw new Expr.Unsupported("transfer endpoint " + path);
        return type;
    }

    // ------------------------------------------------------------------ calculation tests (recorded)
    private void calculation(Model.Service service) {
        if (!service.scalarParams()) throw new Expr.Unsupported("participant collection");
        Set<String> outputs = new LinkedHashSet<>();
        org.antlr.v4.runtime.tree.ParseTreeWalker.DEFAULT.walk(new com.servpp.lang.antlr.SppBaseListener() {
            @Override public void enterCalculationAssignment(SppParser.CalculationAssignmentContext ctx) {
                String target = ctx.qualifiedName().getText();
                if (target.contains(".") && service.param(target.split("\\.")[0]) != null) {
                    Model.Type type = model.resolve(service, target);
                    if (type != null && type.array() == 0 && type.kind() != Model.Kind.OBJECT && type.kind() != Model.Kind.OTHER
                            && type.kind() != Model.Kind.DATE)
                        outputs.add(target);
                }
            }
        }, service.tree().calculationBody());
        if (outputs.isEmpty()) throw new Expr.Unsupported("no scalar participant output");
        for (int profile = 0; profile < 2; profile++) {
            Map<String, Map<String, Object>> given = new LinkedHashMap<>();
            for (Model.Param param : service.params()) {
                var fields = new LinkedHashMap<String, Object>();
                if (param.type().unit() instanceof SppClass owner)
                    for (var field : Model.scalarFields(owner)) {
                        Object value = typical(field.getValue(), profile, fields.size());
                        if (value != Expr.UNSET) fields.put(field.getKey(), value);
                    }
                given.put(param.name(), fields);
            }
            var test = new Test("calculation", service.name(), service.name() + " profile " + (char) ('A' + profile)
                    + " [recorded]", given);
            test.probes.addAll(outputs);
            tests.add(test);
        }
    }

    /** Profile A: small positive values and the first enum member; profile B: zero/blank and the last member. */
    private static Object typical(Model.Type type, int profile, int position) {
        return switch (type.kind()) {
            case INT -> new BigDecimal(profile == 0 ? 3 + position : 0);
            case DECIMAL -> Expr.scaled(profile == 0 ? new BigDecimal("12.5").add(new BigDecimal(position)) : BigDecimal.ZERO, type);
            case STRING -> profile == 0 ? "T" + position : Expr.UNSET;
            case BOOLEAN -> profile == 0;
            case ENUM -> type.enumItems().isEmpty() ? Expr.UNSET
                    : new Expr.EnumValue(type.enumItems().get(profile == 0 ? 0 : type.enumItems().size() - 1));
            default -> Expr.UNSET;
        };
    }

    // ------------------------------------------------------------------ rendering
    private static Map<String, Map<String, Object>> nest(Map<String, Object> assignment) {
        Map<String, Map<String, Object>> given = new LinkedHashMap<>();
        for (var entry : assignment.entrySet()) {
            String[] parts = entry.getKey().split("\\.");
            Map<String, Object> node = given.computeIfAbsent(parts[0], k -> new LinkedHashMap<>());
            if (entry.getValue() == Expr.UNSET) continue;
            for (int index = 1; index < parts.length - 1; index++) {
                @SuppressWarnings("unchecked")
                var next = (Map<String, Object>) node.computeIfAbsent(parts[index], k -> new LinkedHashMap<String, Object>());
                node = next;
            }
            if (parts.length > 1) node.put(parts[parts.length - 1], entry.getValue());
        }
        return given;
    }

    static String literal(Object value) {
        if (value instanceof BigDecimal d) return d.toPlainString();
        if (value instanceof String s) return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        if (value instanceof Map<?, ?> map) {
            var parts = new ArrayList<String>();
            map.forEach((k, v) -> parts.add(k + " = " + literal(v)));
            return "{ " + String.join("; ", parts) + " }";
        }
        return String.valueOf(value);
    }

    static String render(String domain, String application, List<Test> tests, boolean withProbes) {
        return render(domain, application, tests, withProbes, new ArrayList<>());
    }

    /**
     * Renders the suite; {@code keys} receives one key per test block in order, because the JUnit method of the
     * n-th block is {@code test<n>_0} (surefire reports method names, not S++ test names).
     */
    static String render(String domain, String application, List<Test> tests, boolean withProbes, List<String> keys) {
        var out = new StringBuilder();
        out.append("// Generated by spp-testgen (C18) from the compiled model. Do not edit by hand: regenerate.\n")
           .append("// Rule-derived expectations are checked against the current build; recorded values are the current\n")
           .append("// behaviour and count only after a developer confirms them.\n")
           .append("domain ").append(domain).append(";\n");
        if (application != null) out.append("application ").append(application).append(";\n");
        for (Test test : tests) {
            if (withProbes && !test.probes.isEmpty()) {
                out.append(block(test, "probe outcome", List.of("expect rejected SPP_TESTGEN_PROBE;")));
                keys.add(test.name + " | probe outcome");
                for (String probe : test.probes) {
                    out.append(block(test, "probe " + probe, List.of("expect " + probe + " == \"spp-testgen-probe\";")));
                    keys.add(test.name + " | probe " + probe);
                }
                continue;
            }
            out.append(block(test, null, test.expectations));
            keys.add(test.name);
        }
        return out.toString();
    }

    private static String block(Test test, String suffix, List<String> expectations) {
        var out = new StringBuilder();
        String name = test.name + (suffix == null ? "" : " | " + suffix);
        out.append("\nunit test \"").append(name.replace("\"", "'")).append("\" for ").append(test.service).append(" {\n");
        test.given.forEach((participant, fields) ->
                out.append("    given ").append(participant).append(" ").append(fields.isEmpty() ? "{}" : literal(fields)).append("\n"));
        for (String expectation : expectations) out.append("    ").append(expectation).append("\n");
        out.append("}\n");
        return out.toString();
    }
}
