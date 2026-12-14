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
        /** "unit" (atomic service, given participants) or "scenario" (functional, given = the request). */
        String form = "unit";
        /** The outcome (and the probes) are recorded from the current build. */
        boolean record;
        /** Cross-domain calls a functional test fakes with an empty reply (domain.service). */
        final List<String> fakes = new ArrayList<>();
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
                    case "check" -> {
                        try { boundary(service); }
                        catch (Expr.Unsupported unsupported) { recordedCheck(service, unsupported.getMessage()); }
                    }
                    case "quantum" -> conservation(service);
                    case "calculate" -> calculation(service);
                    default -> { }
                }
            } catch (Expr.Unsupported unsupported) {
                skipped.add(new Skip(service.name(), service.kind(), unsupported.getMessage()));
            }
        }
        for (Model.Scenario scenario : model.scenarios.values()) {
            try { functional(scenario); }
            catch (Expr.Unsupported unsupported) { skipped.add(new Skip(scenario.name(), "scenario", unsupported.getMessage())); }
        }
        return this;
    }

    // ------------------------------------------------------------------ rule boundary tests (atomic check)
    private record Require(SppParser.ExpressionContext condition, String code) { }

    /** The rules of one check, the boundary candidates and a baseline that satisfies every require. */
    private record Analysis(Model.Service service, Expr expr, List<Require> requires, List<String> paths,
                            Map<String, Set<Object>> candidates, Map<String, Object> baseline) { }

    private Analysis analyze(Model.Service service) {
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
        return new Analysis(service, expr, requires, paths, candidates, baseline);
    }

    /** Baseline plus each candidate value of each path in turn, deduplicated, baseline first. */
    private static Map<String, Map<String, Object>> cases(Analysis a) {
        var cases = new LinkedHashMap<String, Map<String, Object>>();
        cases.put(a.baseline().toString(), new LinkedHashMap<>(a.baseline()));
        for (String path : a.paths())
            for (Object value : a.candidates().get(path)) {
                var variant = new LinkedHashMap<>(a.baseline());
                variant.put(path, value);
                cases.putIfAbsent(variant.toString(), variant);
            }
        return cases;
    }

    private void boundary(Model.Service service) {
        var a = analyze(service);
        int index = 0;
        for (var assignment : cases(a).values()) {
            String outcome = outcome(a.expr(), a.requires(), assignment);
            String varied = describe(assignment, a.baseline());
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
                    else if (type != null && type.array() == 0 && type.kind() == Model.Kind.OBJECT && type.unit() instanceof SppClass nested) {
                        int taken = 0;                       // an assigned participant: its first scalar facts stand for it
                        for (var field : Model.scalarFields(nested)) if (taken++ < 4) outputs.add(target + "." + field.getKey());
                    }
                    else if (type != null && type.array() > 0 && type.kind() == Model.Kind.OBJECT && type.unit() instanceof SppClass element) {
                        outputs.add(target + ".size");
                        for (var field : Model.scalarFields(element)) outputs.add(target + "[0]." + field.getKey());
                    }
                }
            }
        }, service.tree().calculationBody());
        if (outputs.isEmpty()) throw new Expr.Unsupported("no scalar participant output");
        boolean structure = service.params().stream().anyMatch(p -> p.type().unit() instanceof SppClass c && structured(c));
        for (int profile = 0; profile < (structure ? 3 : 2); profile++) {
            Map<String, Map<String, Object>> given = givenFor(service.params(), profile);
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

    // ------------------------------------------------------------------ participant data profiles
    /**
     * Test data for a participant class. Profile 0: small typical scalars; 1: zero/blank scalars and the last enum member;
     * 2: profile 0 plus nested participants (same values as the top-level object of that class, so identity checks
     * hold) and one element in every collection; 3: like 2 but nested participants carry different values.
     */
    private Map<String, Object> fieldMap(SppClass owner, int profile, int depth) { return fieldMap(owner, profile, depth, 0); }

    private Map<String, Object> fieldMap(SppClass owner, int profile, int depth, int offset) {
        var map = new LinkedHashMap<String, Object>();
        int scalars = offset;
        for (var field : owner.getSppFieldList()) {
            Model.Type type = Model.type(field);
            if (type.kind() == Model.Kind.OBJECT && type.unit() instanceof SppClass inner) {
                if (profile < 2 || depth >= 2) continue;
                // profile 2: nested participants repeat the top-level values (identity holds); 3: they differ
                Map<String, Object> value = fieldMap(inner, 2, depth + 1, profile == 3 && type.array() == 0 ? 7 : 0);
                map.put(field.getName(), type.array() > 0 ? List.of(value) : value);
                continue;
            }
            if (type.array() != 0 || type.kind() == Model.Kind.OTHER || type.kind() == Model.Kind.DATE) continue;
            Object value = typical(type, profile < 2 ? profile : 0, scalars);
            if (value != Expr.UNSET) { map.put(field.getName(), value); scalars++; }
        }
        return map;
    }

    private static boolean structured(SppClass owner) {
        for (var field : owner.getSppFieldList())
            if (Model.type(field).kind() == Model.Kind.OBJECT) return true;
        return false;
    }

    private Map<String, Map<String, Object>> givenFor(List<Model.Param> params, int profile) {
        Map<String, Map<String, Object>> given = new LinkedHashMap<>();
        for (Model.Param param : params)
            given.put(param.name(), param.type().unit() instanceof SppClass owner && param.type().array() == 0
                    ? fieldMap(owner, profile, 0) : new LinkedHashMap<>());
        return given;
    }

    // ------------------------------------------------------------------ recorded checks (rules the evaluator cannot read)
    /** Loops, locals and participant identity are outside the evaluator: run the check on four profiles, record the outcome. */
    private void recordedCheck(Model.Service service, String reason) {
        if (service.params().stream().anyMatch(p -> p.type().array() != 0 || p.type().kind() != Model.Kind.OBJECT))
            throw new Expr.Unsupported("participant collection (" + reason + ")");
        boolean nested = service.params().stream().anyMatch(p -> p.type().unit() instanceof SppClass c && structured(c));
        for (int profile = 0; profile < (nested ? 4 : 2); profile++) {
            var test = new Test("recorded-check", service.name(), service.name() + " profile " + (char) ('A' + profile)
                    + " [recorded]", givenFor(service.params(), profile));
            test.record = true;
            tests.add(test);
        }
    }

    // ------------------------------------------------------------------ functional tests (scenario)
    private static final List<String> READ_PREFIXES = List.of("find", "locate", "read", "get", "load", "search", "list",
            "insert", "update", "delete", "save");

    private static boolean related(String a, String b) {
        return a.equals(b) || a.startsWith(b + ".") || b.startsWith(a + ".");
    }

    private record Bound(Analysis analysis) { }

    /**
     * Per scenario: request-level negative tests, one per rejection code of every check whose inputs are still the
     * request's own values when the check runs (no read or calculation touched them before). The request that breaks
     * one rule satisfies the baselines of the checks before it. Plus one recorded request on two input profiles
     * (typical, zero/blank) that fixes the scenario's outcome from an empty store. Everything is validated against the
     * current build; a scenario test it disagrees with is dropped and listed.
     */
    private void functional(Model.Scenario scenario) {
        Set<String> tainted = new LinkedHashSet<>();
        var bound = new ArrayList<Bound>();
        for (String step : scenario.steps()) {
            Model.Service service = model.services.get(step);
            if (service != null && service.kind().equals("check")) {
                if (service.params().stream().anyMatch(p -> scenario.param(p.name()) == null)) continue;
                Analysis analysis;
                try { analysis = analyze(service); } catch (Expr.Unsupported unsupported) { continue; }
                boolean blocked = false;
                for (String path : analysis.paths())
                    for (String taint : tainted) if (related(path, taint)) blocked = true;
                if (!blocked) bound.add(new Bound(analysis));
            } else if (service != null && service.kind().equals("calculate")) {
                org.antlr.v4.runtime.tree.ParseTreeWalker.DEFAULT.walk(new com.servpp.lang.antlr.SppBaseListener() {
                    @Override public void enterCalculationAssignment(SppParser.CalculationAssignmentContext ctx) {
                        tainted.add(ctx.qualifiedName().getText());
                    }
                }, service.tree().calculationBody());
            } else if (step.equals("identify")) {
                continue;
            } else {
                String rest = step;
                for (String prefix : READ_PREFIXES) if (step.startsWith(prefix) && step.length() > prefix.length()) { rest = step.substring(prefix.length()); break; }
                String head = Character.toLowerCase(rest.charAt(0)) + rest.substring(1);
                if (service == null && scenario.param(head) != null) tainted.add(head);
                else for (Model.Param p : scenario.params()) tainted.add(p.name());
            }
        }
        Map<String, Object> merged = new LinkedHashMap<>();
        for (Bound b : bound) b.analysis().baseline().forEach(merged::putIfAbsent);
        Set<String> seen = new LinkedHashSet<>();
        for (int position = 0; position < bound.size(); position++) {
            Analysis a = bound.get(position).analysis();
            for (var assignment : cases(a).values()) {
                String outcome = outcome(a.expr(), a.requires(), assignment);
                if (outcome.equals("accepted") || !seen.add(outcome)) continue;
                Map<String, Object> request = new LinkedHashMap<>();
                for (int earlier = 0; earlier < position; earlier++) request.putAll(bound.get(earlier).analysis().baseline());
                request.putAll(assignment);
                var test = new Test("functional", scenario.name(), scenario.name() + " " + outcome + " via "
                        + a.service().name() + " " + describe(assignment, a.baseline()), nest(request));
                test.form = "scenario";
                test.expectations.add("expect " + outcome + ";");
                test.expectations.add("expect journal count 0;");
                tests.add(test);
            }
        }
        for (int profile = 0; profile < 2; profile++) {
            Map<String, Map<String, Object>> given = givenFor(scenario.params().stream()
                    .filter(p -> p.type().array() == 0 && p.type().kind() == Model.Kind.OBJECT).toList(), profile);
            nest(merged).forEach((participant, fields) -> {
                if (given.containsKey(participant)) given.get(participant).putAll(fields);
            });
            var test = new Test("functional-recorded", scenario.name(), scenario.name() + " request profile "
                    + (char) ('A' + profile) + " [recorded]", given);
            test.form = "scenario";
            test.record = true;
            tests.add(test);
        }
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
        if (value instanceof List<?> list) {
            var parts = new ArrayList<String>();
            list.forEach(v -> parts.add(literal(v)));
            return "[" + String.join(", ", parts) + "]";
        }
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
            if (withProbes && (test.record || !test.probes.isEmpty())) {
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
        if (test.form.equals("scenario")) {
            out.append("\ntest \"").append(name.replace("\"", "'")).append("\" scenario ").append(test.service).append(" {\n");
            for (String fake : test.fakes) out.append("    fake ").append(fake).append(" returns {}\n");
            out.append("    request ").append(literal(test.given)).append("\n");
            for (String expectation : expectations) out.append("    ").append(expectation).append("\n");
            return out.append("}\n").toString();
        }
        out.append("\nunit test \"").append(name.replace("\"", "'")).append("\" for ").append(test.service).append(" {\n");
        test.given.forEach((participant, fields) ->
                out.append("    given ").append(participant).append(" ").append(fields.isEmpty() ? "{}" : literal(fields)).append("\n"));
        for (String expectation : expectations) out.append("    ").append(expectation).append("\n");
        out.append("}\n");
        return out.toString();
    }
}
