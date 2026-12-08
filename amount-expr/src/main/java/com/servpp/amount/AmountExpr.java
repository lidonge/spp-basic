package com.servpp.amount;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The amount expression of a balance-dependent transfer, in its wire form, and its evaluation.
 *
 * <pre>
 * expr    := or ( '?' expr ':' expr )?
 * or      := and ( '||' and )*        and := cmp ( '&amp;&amp;' cmp )*
 * cmp     := add ( ('&lt;'|'&lt;='|'&gt;'|'&gt;='|'=='|'!=') add )?
 * add     := mul ( ('+'|'-') mul )*   mul := unary ( ('*'|'/'|'%') unary )*
 * unary   := ('-'|'!') unary | power
 * power   := primary ('^' unary)?
 * primary := number | '$' name | '@' name | name '(' args ')' | name '#' hash '(' args ')' | '(' expr ')'
 * </pre>
 *
 * {@code $name} is the balance a position holds at the start of the command, {@code @name} a decimal the
 * scenario supplied. Built-ins: abs, min, max, floor, ceil, roundHalfUp, roundHalfEven, roundDown, roundUp
 * (value, places; a division argument is divided straight to the places). {@code name#hash(...)} calls a
 * deployed prefab function. Arithmetic is exact decimal; a quotient that does not terminate is taken at
 * decimal128 precision, as everywhere in S++. There are no loops, no I/O and no state.
 */
public final class AmountExpr {
    public static final int MAX_LENGTH = 2000;
    public static final int MAX_NODES = 256;
    public static final int MAX_DEPTH = 32;
    /** Digits an intermediate may carry. */
    public static final int MAX_PRECISION = 100;
    /** Digits the final amount may carry. */
    public static final int MAX_AMOUNT_PRECISION = 38;

    /** What an expression reads. */
    public interface Env {
        /** The start-of-command balance of an operand, or null when unknown. */
        BigDecimal operand(String name);

        /** A scenario-supplied decimal, or null when unknown. */
        BigDecimal param(String name);

        /** The deployed prefab function {@code name} with this content hash. */
        default PrefabArtifact prefab(String name, String hash) { return null; }
    }

    private sealed interface Node permits Num, Operand, Param, Neg, Not, Bin, Cond, Call { }
    private record Num(BigDecimal value) implements Node { }
    private record Operand(String name) implements Node { }
    private record Param(String name) implements Node { }
    private record Neg(Node x) implements Node { }
    private record Not(Node x) implements Node { }
    private record Bin(String op, Node l, Node r) implements Node { }
    private record Cond(Node c, Node a, Node b) implements Node { }
    private record Call(String name, String hash, List<Node> args) implements Node { }

    private final Node root;
    private final String canonical;
    private final Set<String> operands = new LinkedHashSet<>();
    private final Set<String> params = new LinkedHashSet<>();
    private final Set<String> calls = new LinkedHashSet<>();

    private AmountExpr(Node root) {
        this.root = root;
        collect(root);
        this.canonical = render(root);
    }

    public static AmountExpr parse(String text) {
        if (text == null || text.isBlank()) throw invalid("empty expression");
        if (text.length() > MAX_LENGTH) throw invalid("expression longer than " + MAX_LENGTH + " characters");
        Parser parser = new Parser(text);
        Node node = parser.expr(1);
        parser.end();
        if (parser.nodes > MAX_NODES) throw invalid("expression has more than " + MAX_NODES + " nodes");
        if (type(node) != Type.NUMBER) throw invalid("an amount expression must be numeric");
        return new AmountExpr(node);
    }

    /** The normalized text: fully parenthesized, parsed back to the same expression. */
    public String canonical() { return canonical; }

    public Set<String> operands() { return operands; }

    public Set<String> params() { return params; }

    /** Prefab calls as {@code name#hash}. */
    public Set<String> calls() { return calls; }

    @Override public String toString() { return canonical; }

    /** The exact amount; the sign and scale rules are those of {@link AmountResolver}. */
    public BigDecimal evaluate(Env env) {
        Object value = eval(root, env, 0);
        return (BigDecimal) value;
    }

    // ---------------------------------------------------------------- evaluation

    private static Object eval(Node node, Env env, int depth) {
        if (depth > MAX_DEPTH + 8) throw new AmountException(AmountException.EXPRESSION, "evaluation too deep");
        return switch (node) {
            case Num n -> n.value();
            case Operand o -> {
                BigDecimal value = env.operand(o.name());
                if (value == null) throw new AmountException(AmountException.OPERAND_MISSING, "$" + o.name());
                yield value;
            }
            case Param p -> {
                BigDecimal value = env.param(p.name());
                if (value == null) throw new AmountException(AmountException.OPERAND_MISSING, "@" + p.name());
                yield value;
            }
            case Neg n -> ((BigDecimal) eval(n.x(), env, depth + 1)).negate();
            case Not n -> !(Boolean) eval(n.x(), env, depth + 1);
            case Cond c -> (Boolean) eval(c.c(), env, depth + 1) ? eval(c.a(), env, depth + 1) : eval(c.b(), env, depth + 1);
            case Bin b -> binary(b, env, depth);
            case Call c -> call(c, env, depth);
        };
    }

    private static Object binary(Bin b, Env env, int depth) {
        switch (b.op()) {
            case "&&": return (Boolean) eval(b.l(), env, depth + 1) && (Boolean) eval(b.r(), env, depth + 1);
            case "||": return (Boolean) eval(b.l(), env, depth + 1) || (Boolean) eval(b.r(), env, depth + 1);
            default: break;
        }
        Object left = eval(b.l(), env, depth + 1), right = eval(b.r(), env, depth + 1);
        if (left instanceof Boolean x) {
            return switch (b.op()) {
                case "==" -> x.equals(right);
                case "!=" -> !x.equals(right);
                default -> throw invalid("operator " + b.op() + " on booleans");
            };
        }
        BigDecimal x = (BigDecimal) left, y = (BigDecimal) right;
        return switch (b.op()) {
            case "+" -> bounded(x.add(y));
            case "-" -> bounded(x.subtract(y));
            case "*" -> bounded(x.multiply(y));
            case "/" -> bounded(divide(x, y));
            case "%" -> bounded(guard(() -> x.remainder(y)));
            case "^" -> bounded(guard(() -> DecimalMath.pow(x, y, MAX_PRECISION)));
            case "<" -> x.compareTo(y) < 0;
            case "<=" -> x.compareTo(y) <= 0;
            case ">" -> x.compareTo(y) > 0;
            case ">=" -> x.compareTo(y) >= 0;
            case "==" -> x.compareTo(y) == 0;
            case "!=" -> x.compareTo(y) != 0;
            default -> throw invalid("operator " + b.op());
        };
    }

    /** Terminating quotients stay exact; a repeating one is taken at decimal128 precision. */
    static BigDecimal divide(BigDecimal x, BigDecimal y) {
        if (y.signum() == 0) throw new AmountException(AmountException.ARITHMETIC, "division by zero");
        try {
            return x.divide(y);
        } catch (ArithmeticException nonTerminating) {
            return x.divide(y, MathContext.DECIMAL128);
        }
    }

    private static BigDecimal guard(java.util.function.Supplier<BigDecimal> operation) {
        try {
            return operation.get();
        } catch (ArithmeticException failure) {
            throw new AmountException(AmountException.ARITHMETIC, failure.getMessage());
        }
    }

    private static BigDecimal bounded(BigDecimal value) {
        if (value.precision() > MAX_PRECISION || Math.abs((long) value.scale()) > MAX_PRECISION)
            throw new AmountException(AmountException.ARITHMETIC, "intermediate result exceeds " + MAX_PRECISION + " digits", true);
        return value;
    }

    private static Object call(Call c, Env env, int depth) {
        if (c.hash() != null) {
            PrefabArtifact artifact = env.prefab(c.name(), c.hash());
            if (artifact == null) throw new AmountException(AmountException.FUNCTION_UNKNOWN, c.name() + "#" + c.hash());
            List<BigDecimal> arguments = new ArrayList<>();
            for (Node argument : c.args()) arguments.add((BigDecimal) eval(argument, env, depth + 1));
            return bounded(artifact.apply(arguments));
        }
        if (c.name().startsWith("math_")) {
            var args = new BigDecimal[c.args().size()];
            for (int i = 0; i < args.length; i++) args[i] = (BigDecimal) eval(c.args().get(i), env, depth + 1);
            return bounded(guard(() -> DecimalMath.apply(MAX_PRECISION, "." + c.name().substring(5), args)));
        }
        List<Object> args = new ArrayList<>();
        // A round of a division divides straight to the places; its operands are evaluated here, not the quotient.
        if (c.name().startsWith("round") && c.args().get(0) instanceof Bin division && division.op().equals("/")) {
            BigDecimal a = (BigDecimal) eval(division.l(), env, depth + 1), b = (BigDecimal) eval(division.r(), env, depth + 1);
            int places = places(eval(c.args().get(1), env, depth + 1));
            if (b.signum() == 0) throw new AmountException(AmountException.ARITHMETIC, "division by zero");
            return bounded(guard(() -> a.divide(b, places, mode(c.name()))));
        }
        for (Node argument : c.args()) args.add(eval(argument, env, depth + 1));
        return switch (c.name()) {
            case "abs" -> ((BigDecimal) args.get(0)).abs();
            case "min" -> ((BigDecimal) args.get(0)).min((BigDecimal) args.get(1));
            case "max" -> ((BigDecimal) args.get(0)).max((BigDecimal) args.get(1));
            case "floor" -> ((BigDecimal) args.get(0)).setScale(0, RoundingMode.FLOOR);
            case "ceil" -> ((BigDecimal) args.get(0)).setScale(0, RoundingMode.CEILING);
            default -> {
                BigDecimal value = (BigDecimal) args.get(0);
                int places = places(args.get(1));
                yield bounded(guard(() -> value.setScale(places, mode(c.name()))));
            }
        };
    }

    private static int places(Object value) {
        try {
            int places = ((BigDecimal) value).intValueExact();
            if (places < 0 || places > MAX_PRECISION) throw new ArithmeticException("places " + places);
            return places;
        } catch (ArithmeticException bad) {
            throw new AmountException(AmountException.ARITHMETIC, "rounding places must be an integer from 0 to "
                    + MAX_PRECISION);
        }
    }

    private static RoundingMode mode(String name) {
        return switch (name) {
            case "roundHalfUp" -> RoundingMode.HALF_UP;
            case "roundHalfEven" -> RoundingMode.HALF_EVEN;
            case "roundDown" -> RoundingMode.DOWN;
            case "roundUp" -> RoundingMode.UP;
            default -> throw invalid("unknown function " + name);
        };
    }

    // ---------------------------------------------------------------- typing, rendering

    private enum Type { NUMBER, BOOLEAN }

    private static Type type(Node node) {
        return switch (node) {
            case Num n -> Type.NUMBER;
            case Operand o -> Type.NUMBER;
            case Param p -> Type.NUMBER;
            case Neg n -> Type.NUMBER;
            case Not n -> Type.BOOLEAN;
            case Cond c -> type(c.a());
            case Call c -> Type.NUMBER;
            case Bin b -> switch (b.op()) {
                case "+", "-", "*", "/", "%", "^" -> Type.NUMBER;
                default -> Type.BOOLEAN;
            };
        };
    }

    private static void expect(Node node, Type expected, String where) {
        if (type(node) != expected) throw invalid(where + " must be " + expected.name().toLowerCase());
    }

    private void collect(Node node) {
        switch (node) {
            case Operand o -> operands.add(o.name());
            case Param p -> params.add(p.name());
            case Neg n -> collect(n.x());
            case Not n -> collect(n.x());
            case Bin b -> { collect(b.l()); collect(b.r()); }
            case Cond c -> { collect(c.c()); collect(c.a()); collect(c.b()); }
            case Call c -> {
                if (c.hash() != null) calls.add(c.name() + "#" + c.hash());
                c.args().forEach(this::collect);
            }
            case Num n -> { }
        }
    }

    private static String render(Node node) {
        return switch (node) {
            case Num n -> n.value().toPlainString();
            case Operand o -> "$" + o.name();
            case Param p -> "@" + p.name();
            case Neg n -> "(-" + render(n.x()) + ")";
            case Not n -> "(!" + render(n.x()) + ")";
            case Bin b -> "(" + render(b.l()) + " " + b.op() + " " + render(b.r()) + ")";
            case Cond c -> "(" + render(c.c()) + " ? " + render(c.a()) + " : " + render(c.b()) + ")";
            case Call c -> c.name() + (c.hash() == null ? "" : "#" + c.hash()) + "("
                    + String.join(", ", c.args().stream().map(AmountExpr::render).toList()) + ")";
        };
    }

    static AmountException invalid(String detail) { return new AmountException(AmountException.EXPRESSION, detail); }

    // ---------------------------------------------------------------- parser

    private static final Set<String> BUILTIN_ARITY_1 = Set.of("abs", "floor", "ceil");
    private static final Set<String> BUILTIN_ARITY_2 = Set.of("min", "max", "roundHalfUp", "roundHalfEven", "roundDown", "roundUp");

    private static final class Parser {
        private final String text;
        private int pos;
        int nodes;

        Parser(String text) { this.text = text; }

        private void skip() { while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) pos++; }

        private boolean accept(String token) {
            skip();
            if (!text.startsWith(token, pos)) return false;
            // "<" must not eat the head of "<=", "!" not the head of "!=", "=" is never alone
            if (token.equals("<") || token.equals(">") || token.equals("!")) {
                if (pos + 1 < text.length() && text.charAt(pos + 1) == '=') return false;
            }
            if (token.equals("&") || token.equals("|")) return false;
            pos += token.length();
            return true;
        }

        void end() {
            skip();
            if (pos != text.length()) throw invalid("unexpected '" + text.charAt(pos) + "' at " + pos);
        }

        private Node count(Node node, int depth) {
            if (++nodes > MAX_NODES) throw invalid("expression has more than " + MAX_NODES + " nodes");
            if (depth > MAX_DEPTH) throw invalid("expression nested deeper than " + MAX_DEPTH);
            return node;
        }

        Node expr(int depth) {
            Node condition = or(depth);
            if (accept("?")) {
                Node a = expr(depth + 1);
                if (!accept(":")) throw invalid("':' expected at " + pos);
                Node b = expr(depth + 1);
                expect(condition, Type.BOOLEAN, "a condition");
                if (type(a) != type(b)) throw invalid("both branches must have the same type");
                return count(new Cond(condition, a, b), depth);
            }
            return condition;
        }

        private Node or(int depth) {
            Node left = and(depth);
            while (accept("||")) {
                Node right = and(depth);
                expect(left, Type.BOOLEAN, "an operand of ||");
                expect(right, Type.BOOLEAN, "an operand of ||");
                left = count(new Bin("||", left, right), depth);
            }
            return left;
        }

        private Node and(int depth) {
            Node left = cmp(depth);
            while (accept("&&")) {
                Node right = cmp(depth);
                expect(left, Type.BOOLEAN, "an operand of &&");
                expect(right, Type.BOOLEAN, "an operand of &&");
                left = count(new Bin("&&", left, right), depth);
            }
            return left;
        }

        private Node cmp(int depth) {
            Node left = add(depth);
            for (String op : new String[] {"<=", ">=", "==", "!=", "<", ">"}) {
                if (accept(op)) {
                    Node right = add(depth);
                    if (type(left) != type(right)) throw invalid("operands of " + op + " differ in type");
                    if (type(left) == Type.BOOLEAN && !op.equals("==") && !op.equals("!="))
                        throw invalid("booleans cannot be ordered");
                    return count(new Bin(op, left, right), depth);
                }
            }
            return left;
        }

        private Node add(int depth) {
            Node left = mul(depth);
            while (true) {
                String op = accept("+") ? "+" : accept("-") ? "-" : null;
                if (op == null) return left;
                Node right = mul(depth);
                expect(left, Type.NUMBER, "an operand of " + op);
                expect(right, Type.NUMBER, "an operand of " + op);
                left = count(new Bin(op, left, right), depth);
            }
        }

        private Node mul(int depth) {
            Node left = unary(depth);
            while (true) {
                String op = accept("*") ? "*" : accept("/") ? "/" : accept("%") ? "%" : null;
                if (op == null) return left;
                Node right = unary(depth);
                expect(left, Type.NUMBER, "an operand of " + op);
                expect(right, Type.NUMBER, "an operand of " + op);
                left = count(new Bin(op, left, right), depth);
            }
        }

        private Node unary(int depth) {
            if (accept("-")) {
                Node x = unary(depth + 1);
                expect(x, Type.NUMBER, "the operand of -");
                return count(new Neg(x), depth);
            }
            if (accept("!")) {
                Node x = unary(depth + 1);
                expect(x, Type.BOOLEAN, "the operand of !");
                return count(new Not(x), depth);
            }
            Node left = primary(depth);
            if (!accept("^")) return left;
            Node right = unary(depth + 1);
            expect(left, Type.NUMBER, "an operand of ^");
            expect(right, Type.NUMBER, "an operand of ^");
            return count(new Bin("^", left, right), depth);
        }

        private Node primary(int depth) {
            skip();
            if (pos >= text.length()) throw invalid("operand expected at " + pos);
            char c = text.charAt(pos);
            if (c == '(') {
                pos++;
                Node inner = expr(depth + 1);
                if (!accept(")")) throw invalid("')' expected at " + pos);
                return inner;
            }
            if (Character.isDigit(c) || c == '.') return count(new Num(number()), depth);
            if (c == '$' || c == '@') {
                pos++;
                String name = identifier();
                return count(c == '$' ? new Operand(name) : new Param(name), depth);
            }
            if (Character.isLetter(c) || c == '_') {
                String name = identifier();
                String hash = null;
                if (pos < text.length() && text.charAt(pos) == '#') {
                    pos++;
                    int start = pos;
                    while (pos < text.length() && Character.digit(text.charAt(pos), 16) >= 0) pos++;
                    hash = text.substring(start, pos);
                    if (hash.length() != 64) throw invalid("a prefab hash is 64 hex digits");
                }
                if (!accept("(")) throw invalid("'(' expected after function " + name);
                List<Node> args = new ArrayList<>();
                if (!accept(")")) {
                    do { args.add(expr(depth + 1)); } while (accept(","));
                    if (!accept(")")) throw invalid("')' expected at " + pos);
                }
                for (Node argument : args) expect(argument, Type.NUMBER, "an argument of " + name);
                if (hash == null) {
                    int arity = name.startsWith("math_") ? DecimalMath.arity("." + name.substring(5))
                            : BUILTIN_ARITY_1.contains(name) ? 1 : BUILTIN_ARITY_2.contains(name) ? 2 : -1;
                    if (arity < 0) throw invalid("unknown function " + name);
                    if (args.size() != arity) throw invalid(name + " takes " + arity + " arguments");
                }
                return count(new Call(name, hash, List.copyOf(args)), depth);
            }
            throw invalid("unexpected '" + c + "' at " + pos);
        }

        private String identifier() {
            int start = pos;
            while (pos < text.length() && (Character.isLetterOrDigit(text.charAt(pos)) || text.charAt(pos) == '_')) pos++;
            if (start == pos) throw invalid("name expected at " + pos);
            return text.substring(start, pos);
        }

        private BigDecimal number() {
            int start = pos;
            while (pos < text.length() && (Character.isDigit(text.charAt(pos)) || text.charAt(pos) == '.')) pos++;
            try {
                return new BigDecimal(text.substring(start, pos));
            } catch (NumberFormatException bad) {
                throw invalid("bad number '" + text.substring(start, pos) + "'");
            }
        }
    }
}
