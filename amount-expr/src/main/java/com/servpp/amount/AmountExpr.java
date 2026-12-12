package com.servpp.amount;

import java.math.BigDecimal;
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
            case "+" -> AmountOps.add(x, y);
            case "-" -> AmountOps.subtract(x, y);
            case "*" -> AmountOps.multiply(x, y);
            case "/" -> AmountOps.divide(x, y);
            case "%" -> AmountOps.remainder(x, y);
            case "^" -> AmountOps.power(x, y);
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
    static BigDecimal divide(BigDecimal x, BigDecimal y) { return AmountOps.quotient(x, y); }

    private static Object call(Call c, Env env, int depth) {
        if (c.hash() != null) {
            PrefabArtifact artifact = env.prefab(c.name(), c.hash());
            if (artifact == null) throw new AmountException(AmountException.FUNCTION_UNKNOWN, c.name() + "#" + c.hash());
            List<BigDecimal> arguments = new ArrayList<>();
            for (Node argument : c.args()) arguments.add((BigDecimal) eval(argument, env, depth + 1));
            return AmountOps.result(artifact.apply(arguments));
        }
        if (c.name().startsWith("math_")) {
            var args = new BigDecimal[c.args().size()];
            for (int i = 0; i < args.length; i++) args[i] = (BigDecimal) eval(c.args().get(i), env, depth + 1);
            return AmountOps.math(c.name().substring(5), args);
        }
        // A round of a division divides straight to the places; its operands are evaluated here, not the quotient.
        if (c.name().startsWith("round") && c.args().get(0) instanceof Bin division && division.op().equals("/")) {
            BigDecimal a = (BigDecimal) eval(division.l(), env, depth + 1), b = (BigDecimal) eval(division.r(), env, depth + 1);
            return AmountOps.roundQuotient(c.name(), a, b, (BigDecimal) eval(c.args().get(1), env, depth + 1));
        }
        List<Object> args = new ArrayList<>();
        for (Node argument : c.args()) args.add(eval(argument, env, depth + 1));
        return switch (c.name()) {
            case "abs" -> AmountOps.abs((BigDecimal) args.get(0));
            case "min" -> AmountOps.min((BigDecimal) args.get(0), (BigDecimal) args.get(1));
            case "max" -> AmountOps.max((BigDecimal) args.get(0), (BigDecimal) args.get(1));
            case "floor" -> AmountOps.floor((BigDecimal) args.get(0));
            case "ceil" -> AmountOps.ceil((BigDecimal) args.get(0));
            default -> AmountOps.round(c.name(), (BigDecimal) args.get(0), (BigDecimal) args.get(1));
        };
    }

    // ---------------------------------------------------------------- compilation to Java

    /**
     * The expression as one Java expression over {@link AmountOps}, for a compiler that turns a prefab into a typed
     * method: {@code param} names the Java variable of a {@code @name} decimal, {@code prefab} the Java call of a
     * {@code name#hash(...)} prefab given its rendered arguments (null when it cannot resolve: the call then rejects
     * as the evaluator does). Same operations, order and rejections as {@link #evaluate}.
     */
    public String toJava(java.util.function.Function<String, String> param,
                         java.util.function.BiFunction<String, List<String>, String> prefab) {
        return java(root, param, prefab);
    }

    private static final String OPS = "com.servpp.amount.AmountOps";

    private static String java(Node node, java.util.function.Function<String, String> param,
                               java.util.function.BiFunction<String, List<String>, String> prefab) {
        java.util.function.Function<Node, String> j = n -> java(n, param, prefab);
        return switch (node) {
            case Num n -> "new java.math.BigDecimal(\"" + n.value().toString() + "\")";
            case Operand o -> OPS + ".missingOperand(\"" + o.name() + "\")";
            case Param p -> OPS + ".param(" + param.apply(p.name()) + ", \"" + p.name() + "\")";
            case Neg n -> "(" + j.apply(n.x()) + ").negate()";
            case Not n -> "(!" + j.apply(n.x()) + ")";
            case Cond c -> "(" + j.apply(c.c()) + " ? " + j.apply(c.a()) + " : " + j.apply(c.b()) + ")";
            case Bin b -> switch (b.op()) {
                case "&&", "||" -> "(" + j.apply(b.l()) + " " + b.op() + " " + j.apply(b.r()) + ")";
                case "+" -> OPS + ".add(" + j.apply(b.l()) + ", " + j.apply(b.r()) + ")";
                case "-" -> OPS + ".subtract(" + j.apply(b.l()) + ", " + j.apply(b.r()) + ")";
                case "*" -> OPS + ".multiply(" + j.apply(b.l()) + ", " + j.apply(b.r()) + ")";
                case "/" -> OPS + ".divide(" + j.apply(b.l()) + ", " + j.apply(b.r()) + ")";
                case "%" -> OPS + ".remainder(" + j.apply(b.l()) + ", " + j.apply(b.r()) + ")";
                case "^" -> OPS + ".power(" + j.apply(b.l()) + ", " + j.apply(b.r()) + ")";
                default -> type(b.l()) == Type.BOOLEAN
                        ? "(" + j.apply(b.l()) + " " + b.op() + " " + j.apply(b.r()) + ")"
                        : "((" + j.apply(b.l()) + ").compareTo(" + j.apply(b.r()) + ") " + b.op() + " 0)";
            };
            case Call c -> {
                List<String> args = c.args().stream().map(j).toList();
                if (c.hash() != null) {
                    String call = prefab.apply(c.name() + "#" + c.hash(), args);
                    yield call == null ? OPS + ".unknownFunction(\"" + c.name() + "#" + c.hash() + "\")" : OPS + ".result(" + call + ")";
                }
                if (c.name().startsWith("math_"))
                    yield OPS + ".math(\"" + c.name().substring(5) + "\"" + args.stream().map(a -> ", " + a).collect(java.util.stream.Collectors.joining()) + ")";
                if (c.name().startsWith("round") && c.args().get(0) instanceof Bin division && division.op().equals("/"))
                    yield OPS + ".roundQuotient(\"" + c.name() + "\", " + j.apply(division.l()) + ", " + j.apply(division.r()) + ", " + args.get(1) + ")";
                yield switch (c.name()) {
                    case "abs", "floor", "ceil" -> OPS + "." + c.name() + "(" + args.get(0) + ")";
                    case "min", "max" -> OPS + "." + c.name() + "(" + args.get(0) + ", " + args.get(1) + ")";
                    default -> OPS + ".round(\"" + c.name() + "\", " + args.get(0) + ", " + args.get(1) + ")";
                };
            }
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
