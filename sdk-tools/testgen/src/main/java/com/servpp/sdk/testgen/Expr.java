package com.servpp.sdk.testgen;

import com.servpp.lang.antlr.SppParser;
import com.servpp.lang.antlr.SppParser.ExpressionContext;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * A small evaluator for rule conditions over a concrete participant assignment, plus the boundary-candidate
 * extraction that drives rule boundary tests. Anything outside the supported subset throws {@link Unsupported};
 * the generator then skips that service and says so in its report (it never guesses).
 */
final class Expr {
    static final class Unsupported extends RuntimeException {
        Unsupported(String message) { super(message); }
    }

    /** The abstract empty text. */
    static final Object BLANK = new Object() { @Override public String toString() { return "BLANK"; } };
    /** A field left out of the test data. */
    static final Object UNSET = new Object() { @Override public String toString() { return "<unset>"; } };

    record EnumValue(String item) {
        @Override public String toString() { return item; }
    }

    private final Model model;
    private final Model.Service service;
    private final BiConsumer<ExpressionContext, Boolean> observed;

    Expr(Model model, Model.Service service) {
        this(model, service, null);
    }

    Expr(Model model, Model.Service service, BiConsumer<ExpressionContext, Boolean> observed) {
        this.model = model;
        this.service = service;
        this.observed = observed;
    }

    // ------------------------------------------------------------------ evaluation
    Object eval(ExpressionContext e, Map<String, Object> env) {
        Object value = evaluate(e, env);
        if (observed != null && value instanceof Boolean b) observed.accept(e, b);
        return value;
    }

    private Object evaluate(ExpressionContext e, Map<String, Object> env) {
        if (e instanceof SppParser.ParenthesesExprContext p) return eval(p.expression(), env);
        if (e instanceof SppParser.LogicAndExprContext a) return truth(eval(a.expression(0), env)) && truth(eval(a.expression(1), env));
        if (e instanceof SppParser.LogicOrExprContext o) return truth(eval(o.expression(0), env)) || truth(eval(o.expression(1), env));
        if (e instanceof SppParser.BitAndLogicNotExprContext n && n.getChild(0).getText().equals("!")) return !truth(eval(n.expression(), env));
        if (e instanceof SppParser.LogicEqualsExprContext q) {
            String op = q.getChild(1).getText();
            if (op.equals("~=")) throw new Unsupported("~=");
            boolean equal = equal(eval(q.expression(0), env), eval(q.expression(1), env));
            return op.equals("==") == equal;
        }
        if (e instanceof SppParser.LogicGreatLessExprContext g) {
            Object left = eval(g.expression(0), env), right = eval(g.expression(1), env);
            int c = left instanceof LocalDate date && right instanceof LocalDate other
                    ? date.compareTo(other) : number(left).compareTo(number(right));
            return switch (g.getChild(1).getText()) {
                case "<" -> c < 0; case "<=" -> c <= 0; case ">" -> c > 0; default -> c >= 0;
            };
        }
        if (e instanceof SppParser.InSetExprContext s) return inSet(eval(s.expression(), env), s.setLiteral(), env);
        if (e instanceof SppParser.NotInSetExprContext s) return !inSet(eval(s.expression(), env), s.setLiteral(), env);
        if (e instanceof SppParser.PlusMinusExprContext pm) {
            BigDecimal a = number(eval(pm.expression(0), env)), b = number(eval(pm.expression(1), env));
            return pm.getChild(1).getText().equals("+") ? a.add(b) : a.subtract(b);
        }
        if (e instanceof SppParser.DevMultModeExprContext m && m.getChild(1).getText().equals("*"))
            return number(eval(m.expression(0), env)).multiply(number(eval(m.expression(1), env)));
        if (e instanceof SppParser.LeftIncDecAndSignExprContext s && s.getChild(0).getText().equals("-"))
            return number(eval(s.expression(), env)).negate();
        if (e instanceof SppParser.PrimExprContext p) return primary(p.primaryExpr(), env);
        throw new Unsupported(e.getClass().getSimpleName() + " " + e.getText());
    }

    private boolean inSet(Object value, SppParser.SetLiteralContext set, Map<String, Object> env) {
        for (var element : set.expression()) if (equal(value, eval(element, env))) return true;
        return false;
    }

    private Object primary(SppParser.PrimaryExprContext p, Map<String, Object> env) {
        if (p.primaryExprLiteral() != null) return literal(p.primaryExprLiteral().literal());
        var function = p.calculationFunction();
        if (function != null && function.expression().size() == 2 && function.Identifier() != null) {
            String name = function.Identifier().getText();
            if (name.equals("min") || name.equals("max")) {
                var left = number(eval(function.expression(0), env));
                var right = number(eval(function.expression(1), env));
                return name.equals("min") ? left.min(right) : left.max(right);
            }
        }
        if (p.primaryExprQualified() == null) throw new Unsupported(p.getText());
        String name = p.primaryExprQualified().qualifiedName().getText();
        if (name.contains("[")) throw new Unsupported(name);
        return name(name, env);
    }

    Object name(String name, Map<String, Object> env) {
        if (name.equals("BLANK")) return BLANK;
        if (env.containsKey(name) && service.param(name) == null && !name.contains(".") && !model.constants.containsKey(name))
            return env.get(name);
        String[] parts = name.split("\\.");
        if (parts.length == 2 && model.isEnumName(parts[0])) return new EnumValue(parts[1]);
        if (parts.length == 1 && model.constants.containsKey(name)) return constant(model.constants.get(name));
        if (service.param(parts[0]) == null) throw new Unsupported("unknown name " + name);
        Model.Type type = model.resolve(service, name);
        if (type == null || type.array() != 0 || type.kind() == Model.Kind.OBJECT || type.kind() == Model.Kind.OTHER)
            throw new Unsupported("non-scalar " + name);
        Object value = env.getOrDefault(name, UNSET);
        if (value != UNSET) return value;
        return switch (type.kind()) {          // S++ defaults (cheat sheet section 4)
            case INT, DECIMAL -> BigDecimal.ZERO;
            case BOOLEAN -> Boolean.FALSE;
            default -> null;
        };
    }

    static Object constant(String literal) {
        String text = literal.trim();
        if (text.startsWith("\"")) return text.substring(1, text.length() - 1);
        if (text.equals("true") || text.equals("false")) return Boolean.valueOf(text);
        try { return new BigDecimal(text.replace("_", "")); }
        catch (NumberFormatException bad) { throw new Unsupported("constant " + literal); }
    }

    static Object literal(SppParser.LiteralContext literal) {
        if (literal.NullLiteral() != null) return null;
        return constant(literal.getText());
    }

    static boolean truth(Object value) {
        if (value instanceof Boolean b) return b;
        throw new Unsupported("not a boolean: " + value);
    }

    static BigDecimal number(Object value) {
        if (value instanceof BigDecimal d) return d;
        throw new Unsupported("not a number: " + value);
    }

    static boolean equal(Object a, Object b) {
        if (a == BLANK || b == BLANK) {
            Object other = a == BLANK ? b : a;
            return other == null || other == BLANK || other instanceof String s && s.isBlank();
        }
        if (a instanceof BigDecimal x && b instanceof BigDecimal y) return x.compareTo(y) == 0;
        if (a == null || b == null) {
            // a numeric field is never null in S++ (unset reads 0)
            Object other = a == null ? b : a;
            return other == null;
        }
        return Objects.equals(a.toString(), b.toString());
    }

    // ------------------------------------------------------------------ boundary candidates
    /** Collects, for every scalar participant path in the condition, the values on and around each boundary. */
    void candidates(ExpressionContext e, Map<String, Set<Object>> out) {
        if (e instanceof SppParser.ParenthesesExprContext p) { candidates(p.expression(), out); return; }
        if (e instanceof SppParser.LogicAndExprContext a) { candidates(a.expression(0), out); candidates(a.expression(1), out); return; }
        if (e instanceof SppParser.LogicOrExprContext o) { candidates(o.expression(0), out); candidates(o.expression(1), out); return; }
        if (e instanceof SppParser.BitAndLogicNotExprContext n) { candidates(n.expression(), out); return; }
        if (e instanceof SppParser.PrimExprContext p) {
            String path = path(p);
            if (path != null && model.resolve(service, path).kind() == Model.Kind.BOOLEAN)
                add(out, path, Boolean.TRUE, Boolean.FALSE);
            return;
        }
        if (e instanceof SppParser.InSetExprContext s) { setCandidates(s.expression(), s.setLiteral(), out); return; }
        if (e instanceof SppParser.NotInSetExprContext s) { setCandidates(s.expression(), s.setLiteral(), out); return; }
        ExpressionContext left, right;
        boolean ordered;
        if (e instanceof SppParser.LogicEqualsExprContext q) { left = q.expression(0); right = q.expression(1); ordered = false; }
        else if (e instanceof SppParser.LogicGreatLessExprContext g) { left = g.expression(0); right = g.expression(1); ordered = true; }
        else throw new Unsupported(e.getClass().getSimpleName() + " " + e.getText());
        String lp = path(left), rp = path(right);
        if (lp == null && rp == null) return;
        if (lp != null && rp != null) {
            Model.Type lt = model.resolve(service, lp), rt = model.resolve(service, rp);
            if (lt.kind() == Model.Kind.DATE && rt.kind() == Model.Kind.DATE) {
                LocalDate date = LocalDate.of(2026, 1, 15);
                add(out, lp, date.minusDays(1), date, date.plusDays(1));
                add(out, rp, date, date.minusDays(1), date.plusDays(1));
                return;
            }
            if (!ordered && lt.kind() == rt.kind()) {
                switch (lt.kind()) {
                    case STRING -> { add(out, lp, "X1", "X2", UNSET); add(out, rp, "X1", "X2", UNSET); return; }
                    case ENUM -> { setCandidates(left, null, out); setCandidates(right, null, out); return; }
                    case BOOLEAN -> { add(out, lp, true, false); add(out, rp, true, false); return; }
                    default -> { }
                }
            }
            if (!lt.numeric() || !rt.numeric()) throw new Unsupported("path comparison " + e.getText());
            BigDecimal base = new BigDecimal(100);
            add(out, rp, scaled(base, rt));
            add(out, lp, scaled(base.subtract(delta(lt)), lt), scaled(base, lt), scaled(base.add(delta(lt)), lt));
            return;
        }
        String path = lp != null ? lp : rp;
        Object value = eval(lp != null ? right : left, Map.of());
        Model.Type type = model.resolve(service, path);
        switch (type.kind()) {
            case INT, DECIMAL -> {
                if (value == null) return;                       // numeric != null is always true
                BigDecimal c = number(value), d = delta(type);
                add(out, path, scaled(c.subtract(d), type), scaled(c, type), scaled(c.add(d), type));
            }
            case ENUM -> {
                for (String item : type.enumItems()) add(out, path, new EnumValue(item));
                add(out, path, UNSET);
            }
            case STRING -> {
                if (value == BLANK || value == null) add(out, path, "X1", UNSET);
                else add(out, path, value, value + "X");
            }
            case BOOLEAN -> add(out, path, Boolean.TRUE, Boolean.FALSE);
            case DATE -> {
                if (value == null) add(out, path, LocalDate.of(2026, 1, 15), UNSET);
                else throw new Unsupported("date comparison " + e.getText());
            }
            default -> throw new Unsupported("type of " + path);
        }
        if (ordered && type.kind() != Model.Kind.INT && type.kind() != Model.Kind.DECIMAL && type.kind() != Model.Kind.DATE)
            throw new Unsupported("ordering on " + path);
    }

    private void setCandidates(ExpressionContext subject, SppParser.SetLiteralContext set, Map<String, Set<Object>> out) {
        String path = path(subject);
        if (path == null) throw new Unsupported("in-set subject " + subject.getText());
        Model.Type type = model.resolve(service, path);
        if (type.numeric() && set != null) {
            for (var element : set.expression()) {
                var value = number(eval(element, Map.of()));
                add(out, path, scaled(value, type), scaled(value.add(delta(type)), type), scaled(value.subtract(delta(type)), type));
            }
            return;
        }
        if (type.kind() != Model.Kind.ENUM) throw new Unsupported("in-set on " + path);
        for (String item : type.enumItems()) add(out, path, new EnumValue(item));
        add(out, path, UNSET);
    }

    /** The participant path of a bare name, or null for constants, enum members, BLANK and literals. */
    String path(ExpressionContext e) {
        if (e instanceof SppParser.ParenthesesExprContext p) return path(p.expression());
        if (!(e instanceof SppParser.PrimExprContext p) || p.primaryExpr().primaryExprQualified() == null) return null;
        String name = p.primaryExpr().primaryExprQualified().qualifiedName().getText();
        String head = name.split("\\.")[0];
        if (service.param(head) == null) return null;
        name(name, Map.of());                                   // validates: scalar participant field
        return name;
    }

    static BigDecimal delta(Model.Type type) {
        return type.kind() == Model.Kind.INT ? BigDecimal.ONE : BigDecimal.ONE.movePointLeft(Math.max(type.scale(), 0));
    }

    Model.Type fieldType(String path) { return model.resolve(service, path); }

    static BigDecimal scaled(BigDecimal value, Model.Type type) {
        return type.kind() == Model.Kind.INT ? value.setScale(0, java.math.RoundingMode.UNNECESSARY)
                : value.setScale(Math.max(type.scale(), value.scale()), java.math.RoundingMode.UNNECESSARY);
    }

    private static void add(Map<String, Set<Object>> out, String path, Object... values) {
        var set = out.computeIfAbsent(path, k -> new LinkedHashSet<>());
        for (Object value : values) set.add(value);
    }
}
