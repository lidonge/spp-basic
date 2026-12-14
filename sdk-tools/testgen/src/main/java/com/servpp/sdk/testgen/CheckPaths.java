package com.servpp.sdk.testgen;

import com.servpp.lang.antlr.SppBaseListener;
import com.servpp.lang.antlr.SppParser;
import org.antlr.v4.runtime.tree.ParseTreeWalker;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Guides scalar check inputs into branches before the native runner validates the expected code. */
final class CheckPaths {
    private static final int MAX_EVALUATIONS = 8000;
    private record Observation(int start, int stop, boolean value) { }

    private final Model.Service service;
    private final Expr expr;
    private final Set<Observation> path = new HashSet<>();
    private final Set<Observation> visited = new HashSet<>();

    CheckPaths(Model model, Model.Service service) {
        this.service = service;
        this.expr = new Expr(model, service, (condition, value) ->
                path.add(new Observation(condition.getStart().getTokenIndex(), condition.getStop().getTokenIndex(), value)));
    }

    Map<String, Map<String, Object>> rejections() {
        var body = service.tree().calculationBody();
        var candidates = new LinkedHashMap<String, Set<Object>>();
        var numericFields = new LinkedHashSet<String>();
        var codes = new HashSet<String>();
        ParseTreeWalker.DEFAULT.walk(new SppBaseListener() {
            @Override public void enterCalculationStatement(SppParser.CalculationStatementContext statement) {
                if (statement.rejectionCode() != null) codes.add(code(statement));
            }
            @Override public void enterEveryRule(org.antlr.v4.runtime.ParserRuleContext node) {
                if (!(node instanceof SppParser.ExpressionContext condition)) return;
                if (condition instanceof SppParser.PrimExprContext) {
                    try {
                        String field = expr.path(condition);
                        if (field != null && expr.fieldType(field).numeric()) numericFields.add(field);
                    } catch (Expr.Unsupported unsupported) { /* Objects and collections are evaluated by the runner. */ }
                }
                try { expr.candidates(condition, candidates); }
                catch (Expr.Unsupported | ArithmeticException unsupported) { /* Child expressions can still offer boundaries. */ }
            }
        }, body);
        for (String field : numericFields) {
            var type = expr.fieldType(field);
            var values = candidates.computeIfAbsent(field, k -> new LinkedHashSet<>());
            for (var value : List.of(BigDecimal.ZERO, BigDecimal.ONE, BigDecimal.ONE.negate()))
                values.add(Expr.scaled(value, type));
        }
        if (codes.isEmpty() || candidates.isEmpty()) return Map.of();

        // Vary known branch inputs, retaining witnesses that evaluate a new predicate or reach a new outcome.
        var start = new LinkedHashMap<String, Object>();
        candidates.forEach((field, values) -> {
            var type = service.param(field.split("\\.")[0]);
            if (type != null && type.type().unit() instanceof com.servpp.lang.models.SppClass cls) {
                Object value = ScenarioFixtures.at(Generator.fieldMap(cls, 0, 0), field.substring(field.indexOf('.') + 1));
                if (value != null) start.put(field, value);
            }
        });
        var queue = new ArrayDeque<Map<String, Object>>();
        queue.add(Map.of());
        queue.add(start);
        var tried = new HashSet<Map<String, Object>>();
        var result = new LinkedHashMap<String, Map<String, Object>>();
        for (int evaluations = 0; !queue.isEmpty() && evaluations < MAX_EVALUATIONS && result.size() < codes.size();) {
            var input = queue.removeFirst();
            if (!tried.add(input)) continue;
            evaluations++;
            path.clear();
            String rejected = null;
            try { rejected = execute(body.calculationStatement(), new LinkedHashMap<>(input)); }
            catch (Expr.Unsupported | ArithmeticException unsupported) { /* Retain predicates seen before the unsupported statement. */ }
            boolean newRejection = rejected != null && result.putIfAbsent(rejected, input) == null;
            if (visited.addAll(path) || newRejection || input == start || input.isEmpty()) {
                for (var entry : candidates.entrySet()) {
                    for (var value : entry.getValue()) {
                        if (value.equals(input.get(entry.getKey()))) continue;
                        var next = new LinkedHashMap<>(input);
                        if (value == Expr.UNSET) next.remove(entry.getKey());
                        else next.put(entry.getKey(), value);
                        if (!tried.contains(next)) queue.add(next);
                    }
                }
            }
        }
        return result;
    }

    private String execute(List<SppParser.CalculationStatementContext> statements, Map<String, Object> values) {
        for (var statement : statements) {
            String rejected = execute(statement, values);
            if (rejected != null) return rejected;
        }
        return null;
    }

    private String execute(SppParser.CalculationStatementContext statement, Map<String, Object> values) {
        return switch (statement.getStart().getText()) {
            case "require" -> Expr.truth(expr.eval(statement.expression(), values)) ? null : code(statement);
            case "if" -> {
                var branches = statement.calculationStatement();
                int branch = Expr.truth(expr.eval(statement.expression(), values)) ? 0 : 1;
                yield branch < branches.size() ? execute(branches.get(branch), values) : null;
            }
            case "{" -> execute(statement.calculationBody().calculationStatement(), values);
            case ";" -> null;
            default -> {
                if (statement.calculationLocal() != null) declare(statement.calculationLocal(), values);
                else if (statement.calculationAssignment() != null) assign(statement.calculationAssignment(), values);
                else throw new Expr.Unsupported(statement.getStart().getText());
                yield null;
            }
        };
    }

    private void declare(SppParser.CalculationLocalContext local, Map<String, Object> values) {
        var names = new ArrayList<String>();
        for (int i = 1; i < local.getChildCount(); i++) {
            var child = local.getChild(i);
            String value = child.getText();
            if (value.matches("[a-zA-Z_][a-zA-Z_0-9]*") && !(child instanceof SppParser.ExpressionContext)) names.add(value);
        }
        if (names.size() != 1 || local.expression().size() != 1)
            throw new Expr.Unsupported(local.getText());
        values.put(names.getFirst(), expr.eval(local.expression(0), values));
    }

    private void assign(SppParser.CalculationAssignmentContext assignment, Map<String, Object> values) {
        String name = assignment.qualifiedName().getText();
        if (assignment.expression() == null) throw new Expr.Unsupported(assignment.getText());
        Object rhs = expr.eval(assignment.expression(), values);
        String op = assignment.getChild(1).getText();
        if (op.equals("=")) values.put(name, rhs);
        else {
            BigDecimal left = Expr.number(expr.name(name, values)), right = Expr.number(rhs);
            values.put(name, switch (op) {
                case "+=" -> left.add(right);
                case "-=" -> left.subtract(right);
                case "*=" -> left.multiply(right);
                default -> throw new Expr.Unsupported(op);
            });
        }
    }

    private static String code(SppParser.CalculationStatementContext statement) {
        String name = statement.rejectionCode().getText();
        return name.substring(name.lastIndexOf('.') + 1);
    }
}
