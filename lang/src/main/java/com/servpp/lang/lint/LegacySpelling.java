package com.servpp.lang.lint;

import com.servpp.lang.antlr.SppLexer;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * syntax consolidation: finds the retired spellings and, where the replacement is mechanical, rewrites them
 * while keeping every other character (whitespace, comments) as it was. It works on tokens, not on the parse tree,
 * so it also handles fragments and SPP embedded in strings. The compiler uses {@link #check} to reject old spellings
 * with a message naming the new one; the spp-migrate tool uses {@link #migrate} to apply the rewrite.
 */
public final class LegacySpelling {
    public record Finding(int line, int column, String message, String hint, boolean fixable) { }

    public record Result(String text, List<Finding> findings) { }

    private static final Pattern UPPER_SNAKE = Pattern.compile("[A-Z][A-Z0-9]*(_[A-Z0-9]+)*");
    private static final Set<String> ROUNDING = Set.of("roundDown", "roundUp", "roundHalfUp", "roundHalfEven");
    private static final Set<String> PROPERTY_FUNCTIONS = Set.of("abs", "floor", "ceil", "copy");

    private final String text;
    private final List<Token> tokens = new ArrayList<>();
    private final List<Integer> defaults = new ArrayList<>(); // indexes into tokens of default-channel tokens
    private final Map<Integer, Integer> defaultPosition = new HashMap<>();
    private final List<Finding> findings = new ArrayList<>();
    private final Map<String, String> enumRenames;
    private final Map<Integer, String> renameAt = new HashMap<>();
    private final Map<String, String> simpleRenames = new HashMap<>();
    private final org.antlr.v4.runtime.Vocabulary vocabulary;
    private int pos;

    private LegacySpelling(String text, Map<String, String> enumRenames) {
        this.text = text;
        this.enumRenames = enumRenames;
        var lexer = new SppLexer(CharStreams.fromString(text));
        lexer.removeErrorListeners();
        lexer.addErrorListener(new BaseErrorListener() {
            @Override public void syntaxError(Recognizer<?, ?> r, Object s, int l, int c, String m, RecognitionException e) { }
        });
        vocabulary = lexer.getVocabulary();
        for (var token = lexer.nextToken(); token.getType() != Token.EOF; token = lexer.nextToken()) {
            tokens.add(token);
            if (token.getChannel() == Token.DEFAULT_CHANNEL) {
                defaultPosition.put(tokens.size() - 1, defaults.size());
                defaults.add(tokens.size() - 1);
            }
        }
        for (var entry : enumRenames.entrySet()) {
            var member = entry.getKey().substring(entry.getKey().indexOf('.') + 1);
            simpleRenames.merge(member, entry.getValue(), (a, b) -> a.equals(b) ? a : "");
        }
    }

    /** Reports the retired spellings found in SPP source text; nothing is changed. */
    public static List<Finding> check(String text) {
        return new LegacySpelling(text, Map.of()).run().findings();
    }

    private static final Set<String> RETIRED_BUILTINS = Set.of("isAsciiDigits", "parseUnsignedInteger", "isGregorianDate",
            "dateYear", "dateMonth", "dateDay", "dateEpochDay", "addUtcMonths");

    /**
     * Syntax consolidation, item 14: the retired indexed APP forms argument(i, T.f), platform(i, T.f), singleton(i, T) and the bracketed
     * persist(op, target) write. Token based, so a name that happens to be argument or platform stays legal.
     */
    public static List<Finding> checkApp(String text) {
        var lexer = new com.servpp.lang.antlr.AppLexer(CharStreams.fromString(text));
        lexer.removeErrorListeners();
        var tokens = new ArrayList<Token>();
        for (var token = lexer.nextToken(); token.getType() != Token.EOF; token = lexer.nextToken())
            if (token.getChannel() == Token.DEFAULT_CHANNEL) tokens.add(token);
        var found = new ArrayList<Finding>();
        for (int i = 0; i + 1 < tokens.size(); i++) {
            var t = tokens.get(i);
            String word = t.getText();
            boolean open = tokens.get(i + 1).getText().equals("(");
            boolean indexed = open && i + 2 < tokens.size() && tokens.get(i + 2).getText().matches("[0-9]+");
            if (indexed && Set.of("argument", "platform", "singleton").contains(word)) {
                found.add(new Finding(t.getLine(), t.getCharPositionInLine() + 1,
                        word + "(i, ...): indexed APP targets are retired. Name the signature parameter: repository <result> where (column == param.field), "
                                + "persist <param> <operation> keys (columns), snapshot(param.field), number(param.field, \"P\"), compareVersion(param.field).",
                        "First run migrate-app-syntax from the pre-consolidation build on the sources.", false));
            } else if (open && word.equals("persist") && (i == 0 || !tokens.get(i - 1).getText().equals("."))) {
                found.add(new Finding(t.getLine(), t.getCharPositionInLine() + 1,
                        "persist(operation, target): write persist <param> <operation> keys (columns).",
                        "First run migrate-app-syntax from the pre-consolidation build on the sources.", false));
            }
        }
        return found;
    }

    /** Rewrites what can be rewritten mechanically; the findings are what was found (rewritten or not). */
    public static Result migrate(String text, Map<String, String> enumRenames) {
        return new LegacySpelling(text, enumRenames).run();
    }

    /** The enum members that are not UPPER_SNAKE, keyed Enum.Member, with their new spelling. */
    public static Map<String, String> enumRenames(String text) {
        var parser = new LegacySpelling(text, Map.of());
        parser.run();
        return parser.collectedRenames;
    }

    private final Set<Integer> filterEquals = new HashSet<>();
    private final Map<String, String> collectedRenames = new HashMap<>();

    public static String upperSnake(String name) {
        var out = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            var c = name.charAt(i);
            if (i > 0 && Character.isUpperCase(c)
                    && (Character.isLowerCase(name.charAt(i - 1)) || Character.isDigit(name.charAt(i - 1))
                    || (i + 1 < name.length() && Character.isLowerCase(name.charAt(i + 1)) && name.charAt(i - 1) != '_')))
                out.append('_');
            out.append(Character.toUpperCase(c));
        }
        return out.toString();
    }

    private Result run() {
        pos = 0;
        var out = rewrite(0, tokens.size());
        out += text.substring(Math.min(pos, text.length()));
        return new Result(out, List.copyOf(findings));
    }

    // ---- token helpers

    private String txt(int i) { return tokens.get(i).getText(); }

    private boolean isDefault(int i) { return tokens.get(i).getChannel() == Token.DEFAULT_CHANNEL; }

    private int nextDefault(int i) {
        for (int j = i + 1; j < tokens.size(); j++) if (isDefault(j)) return j;
        return -1;
    }

    private int prevDefault(int i) {
        for (int j = i - 1; j >= 0; j--) if (isDefault(j)) return j;
        return -1;
    }

    private String prevText(int i) { var p = prevDefault(i); return p < 0 ? "" : txt(p); }

    private String nextText(int i) { var n = nextDefault(i); return n < 0 ? "" : txt(n); }

    private String symbol(int i) { return vocabulary.getSymbolicName(tokens.get(i).getType()); }

    private boolean isIdentifier(int i) { return i >= 0 && "Identifier".equals(symbol(i)); }

    private void report(int i, String message, String hint, boolean fixable) {
        var token = tokens.get(i);
        findings.add(new Finding(token.getLine(), token.getCharPositionInLine() + 1, message, hint, fixable));
    }

    /** Index of the token closing the bracket opened at {@code open}, or -1. */
    private int closing(int open) {
        int depth = 0;
        for (int j = open; j < tokens.size(); j++) {
            if (!isDefault(j)) continue;
            var t = txt(j);
            if (t.equals("(") || t.equals("[") || t.equals("{")) depth++;
            else if (t.equals(")") || t.equals("]") || t.equals("}")) { depth--; if (depth == 0) return j; }
        }
        return -1;
    }

    /** Token ranges [from, to) of the top-level arguments between the brackets at open and close. */
    private List<int[]> arguments(int open, int close) {
        var args = new ArrayList<int[]>();
        int depth = 0, start = open + 1;
        for (int j = open + 1; j < close; j++) {
            if (!isDefault(j)) continue;
            var t = txt(j);
            if (t.equals("(") || t.equals("[") || t.equals("{")) depth++;
            else if (t.equals(")") || t.equals("]") || t.equals("}")) depth--;
            else if (t.equals(",") && depth == 0) { args.add(new int[]{start, j}); start = j + 1; }
        }
        args.add(new int[]{start, close});
        return args;
    }

    private String normalized(int from, int to) {
        var sb = new StringBuilder();
        for (int j = from; j < to; j++) if (isDefault(j)) sb.append(txt(j));
        return sb.toString();
    }

    /** True when a receiver can take a member access without parentheses. */
    private boolean atomic(int from, int to) {
        int j = from;
        while (j < to && !isDefault(j)) j++;
        if (j >= to || !isIdentifier(j)) return false;
        j = nextDefaultBefore(j, to);
        while (j >= 0) {
            var t = txt(j);
            if (t.equals(".")) {
                var n = nextDefaultBefore(j, to);
                if (n < 0 || !isIdentifier(n)) return false;
                j = nextDefaultBefore(n, to);
            } else if (t.equals("(") || t.equals("[")) {
                var c = closing(j);
                if (c < 0 || c >= to) return false;
                j = nextDefaultBefore(c, to);
            } else return false;
        }
        return true;
    }

    private int nextDefaultBefore(int i, int to) {
        var n = nextDefault(i);
        return n >= 0 && n < to ? n : -1;
    }

    private String receiver(int from, int to) {
        var raw = rewriteIsolated(from, to);
        if (atomic(from, to)) return raw;
        if (raw.startsWith("(") && closing(firstDefault(from)) == lastDefault(to - 1) && txt(firstDefault(from)).equals("(")) return raw;
        return "(" + raw + ")";
    }

    private int firstDefault(int from) { int j = from; while (j < tokens.size() && !isDefault(j)) j++; return j; }

    private int lastDefault(int to) { int j = to; while (j > 0 && !isDefault(j)) j--; return j; }

    /** Rewrites a token range on its own, trimmed of surrounding blanks. */
    private String rewriteIsolated(int from, int to) {
        int a = firstDefault(from), b = lastDefault(to - 1);
        if (a > b) return "";
        var saved = pos;
        pos = tokens.get(a).getStartIndex();
        var out = rewrite(a, b + 1);
        pos = saved;
        return out.strip();
    }

    // ---- the rewrite

    private String rewrite(int from, int to) {
        var out = new StringBuilder();
        for (int i = from; i < to; i++) {
            var token = tokens.get(i);
            if (token.getStartIndex() > pos) out.append(text, pos, token.getStartIndex());
            pos = token.getStopIndex() + 1;
            if (!isDefault(i)) { out.append(token.getText()); continue; }
            var t = token.getText();
            var replaced = handle(i, t, to, out);
            if (replaced >= 0) { i = replaced; continue; }
            out.append(renamed(i, t));
        }
        return out.toString();
    }

    private String renamed(int i, String t) {
        if (filterEquals.contains(i)) return "==";
        var fixed = renameAt.get(i);
        if (fixed != null) return fixed;
        if (isIdentifier(i) && prevText(i).equals(".")) {
            var dot = prevDefault(i);
            var owner = prevDefault(dot);
            if (owner >= 0 && isIdentifier(owner)) {
                var to = enumRenames.get(txt(owner) + "." + t);
                if (to != null) return to;
            }
        } else if (isIdentifier(i) && prevText(i).equals("case")) {
            var to = simpleRenames.get(t);
            if (to != null && !to.isEmpty()) return to;
        }
        return t;
    }

    /** Handles a default-channel token; returns the last token index consumed, or -1 for an ordinary token. */
    private int handle(int i, String t, int limit, StringBuilder out) {
        var type = symbol(i);
        var next = nextText(i);
        var prev = prevText(i);
        if (isNameUse(t, prev, next)) return -1;
        switch (t) {
            case "Scenario" -> {
                var n = nextDefault(i);
                var afterSerial = n > 0 ? nextText(n) : "";
                if (n > 0 && txt(n).equals("serial") && !afterSerial.equals("(") && !afterSerial.isEmpty()) {
                    report(n, "Scenario serial: scenarios are serial by default. Write Scenario name(...) (Scenario parallel for a parallel one).",
                            "Remove the word serial.", true);
                    out.append(t);
                    pos = tokens.get(n).getStopIndex() + 1;
                    return n;
                }
            }
            case "quantum" -> {
                var n = nextDefault(i);
                if (n > 0 && txt(n).equals("atomic") && nextText(n).equals("update")) {
                    report(n, "quantum atomic update: write quantum update; the atomic keyword is dropped.",
                            "Remove the word atomic.", true);
                    out.append(t);
                    pos = tokens.get(n).getStopIndex() + 1;
                    return n;
                }
            }
            case "Entity" -> {
                for (int j = nextDefault(i); j > 0 && j < tokens.size(); j = nextDefault(j)) {
                    var u = txt(j);
                    if (u.equals(";") || u.equals("{")) break;
                    if (u.equals("from")) {
                        report(j, "Entity ... from: from belongs to Reference only. Write Reference X from d.Y.",
                                "Declare the type with Reference, or drop from.", false);
                        break;
                    }
                }
            }
            case "Enum" -> enumDeclaration(i);
            case "pick" -> {
                var done = pickStatement(i, out);
                if (done >= 0) return done;
            }
            case "BigDecimal" -> {
                report(i, "BigDecimal: write decimal (decimal(15,2), decimal(15,0,DOWN)).", "Replace BigDecimal with decimal.", true);
                out.append("decimal");
                return i;
            }
            case "float", "double" -> {
                report(i, t + " is not an S++ type: money and quantities are decimal(p,s); counts are int/long.",
                        "Use decimal(p,s), int or long.", true);
                out.append("decimal");
                return i;
            }
            case "char" -> {
                report(i, "char is not an S++ type: use String.", "Use String.", true);
                out.append("String");
                return i;
            }
            case "BigInteger" -> { if (!prev.equals("as")) report(i, "BigInteger is not an S++ type: use long, or decimal(p,0) for wide integers.", "Use long or decimal(p,0).", false); }
            case "short" -> {
                if (Set.of(";", "{", "}", "(", ",", "const", "", "quantum", ")").contains(prev))
                    report(i, "short is not an S++ type: use int.", "Use int.", false);
            }
            case "++", "--" -> {
                var op = t.equals("++") ? "+=" : "-=";
                var p = prevDefault(i);
                if (p >= 0 && (isIdentifier(p) || txt(p).equals("]") || txt(p).equals(")")) && (next.equals(";") || next.equals(")"))) {
                    report(i, t + ": write " + op + " 1.", "Replace " + t + " with " + op + " 1.", true);
                    if (out.length() > 0 && !Character.isWhitespace(out.charAt(out.length() - 1))) out.append(' ');
                    out.append(op).append(" 1");
                    return i;
                }
                report(i, t + " is removed: write " + op + " 1 as a statement.", "Use " + op + " 1.", false);
            }
            case "~", "&", "&=", "|=", "^=", "<<=", ">>=", ">>>=" -> report(i, "Bit operator " + t + " is removed from S++.",
                    "Business arithmetic has no bit operations.", false);
            case "[" -> {
                var before = prevDefault(i);
                if (before >= 0 && (isIdentifier(before) || txt(before).equals("]") || txt(before).equals(")"))) {
                    var close = closing(i);
                    if (close > 0) {
                        int depth = 0;
                        for (int j = i + 1; j < close; j++) {
                            if (!isDefault(j)) continue;
                            var u = txt(j);
                            if (u.equals("(") || u.equals("[") || u.equals("{")) depth++;
                            else if (u.equals(")") || u.equals("]") || u.equals("}")) depth--;
                            else if (u.equals("=") && depth == 0) {
                                report(j, "Filter equality: compare with == inside [ ] (write ==, not =).", "Replace = with ==.", true);
                                filterEquals.add(j);
                            }
                        }
                    }
                }
            }
            case "|" -> report(i, "|x| absolute value is removed: write (x).abs.", "Write (expression).abs.", false);
            case "<", ">" -> {
                int n = nextDefault(i);
                if (n > 0 && txt(n).equals(t) && tokens.get(n).getStartIndex() == token(i).getStopIndex() + 1)
                    report(i, "Shift operators are removed from S++.", "Business arithmetic has no bit operations.", false);
            }
            default -> { }
        }
        switch (type == null ? "" : type) {
            case "IntegerLiteral" -> {
                if ((t.length() > 1 && t.charAt(0) == '0') || t.endsWith("l") || t.endsWith("L"))
                    report(i, "Integer literal " + t + ": only decimal integers without a suffix are allowed (010 was octal 8).",
                            "Write the decimal value.", false);
            }
            case "FloatingPointLiteral" -> {
                if (t.matches("\\.[0-9]+")) {
                    report(i, "Decimal literal " + t + ": write 0" + t + ".", "Add the leading zero.", true);
                    out.append("0").append(t);
                    return i;
                }
                if (t.startsWith(".") || t.endsWith(".") || t.contains("e") || t.contains("E") || t.contains("x") || t.contains("X")
                        || Set.of('f', 'F', 'd', 'D').contains(t.charAt(t.length() - 1)))
                    report(i, "Decimal literal " + t + ": write digits.digits (for example 0.5, 3.0, 1000).", "Spell the number in full.", false);
            }
            case "CharacterLiteral" -> report(i, "Character literals are removed: use a one-character String.", "Use \"c\".", false);
            default -> { }
        }
        if (t.equals("isGregorianDate") && next.equals("(") && operandPosition(prev)) {
            var rewritten = encodedDateTest(i, out);
            if (rewritten >= 0) return rewritten;
        }
        if (RETIRED_BUILTINS.contains(t) && next.equals("(") && operandPosition(prev)) {
            report(i, retiredBuiltin(t), "Keep dates in a Date field and check digits with s.isAsciiDigits before #s.", false);
        }
        if (ROUNDING.contains(t) || PROPERTY_FUNCTIONS.contains(t)) {
            if (next.equals("(") && !prev.equals(".")) return functionCall(i, t, out);
        }
        if (t.equals("round") && prev.equals(".") && next.equals("(")) {
            report(i, "x.round(n): write x.roundHalfEven(n).", "Rename round to roundHalfEven.", true);
            out.append("roundHalfEven");
            return i;
        }
        if (t.equals("append") && next.equals("(") && !prev.equals(".")) {
            report(i, "append(xs, x): write xs += x.", "Use a += statement.", false);
        }
        if (statementStart(prev)) {
            var done = appendStatement(i, out);
            if (done >= 0) return done;
        }
        return -1;
    }

    /** A function name in an expression follows an operator or an opening bracket, never a statement start or a declaration word. */
    private static boolean operandPosition(String prev) {
        return Set.of("(", ",", "=", "==", "!=", "!", "&&", "||", "?", ":", "+", "-", "*", "/", "%", "<", ">", "<=", ">=",
                "+=", "-=", "*=", "/=", "[", "return").contains(prev);
    }

    private static String retiredBuiltin(String name) {
        return switch (name) {
            case "isAsciiDigits" -> "isAsciiDigits(s) is a legacy encoding helper and is retired: use s.isAsciiDigits.";
            case "parseUnsignedInteger" -> "parseUnsignedInteger(s) is a legacy encoding helper and is retired: write #s, after s.isAsciiDigits.";
            case "isGregorianDate" -> "isGregorianDate(n) decodes an 8-digit date and is retired: keep the field a Date, or test parts with isDate(y, m, d).";
            case "addUtcMonths" -> "addUtcMonths(epoch, n) is retired: use Date arithmetic, d + n months.";
            default -> name + "(n) decodes an 8-digit date and is retired: keep the field a Date and use d.year, d.month, d.day, or Date(y, m, d).";
        };
    }

    private static final Set<String> TYPE_WORDS = Set.of("BigDecimal", "float", "double", "char", "BigInteger", "short");
    private static final Set<String> AFTER_NAME = Set.of(";", "=", ",", ".", "+=", "-=", "*=", "/=", "%=", "==", "!=", "<=", ">=",
            "<", ">", "+", "-", "*", "/", "%", "}", ":", "?", "&&", "||", ")", "]", "[");

    /**
     * every keyword is a legal field/local/member name. A legacy type word is a name, not a type, when it is a member
     * access ({@code x.double}) or is followed by something only a name can be followed by (an operator, ';', ',').
     * Type positions are followed by a name, '(' (precision) or '[' (array).
     */
    private boolean isNameUse(String t, String prev, String next) {
        if (!TYPE_WORDS.contains(t)) return false;
        if (prev.equals(".")) return true;
        if (prev.equals("as")) return false;
        if (next.equals("[") || next.equals("(")) return false;
        // In a field declaration, '?' marks a nullable type. A field can also follow business("...").
        if (t.equals("short") && next.equals("?") && Set.of("{", ";", ")", "quantum").contains(prev)) return false;
        return AFTER_NAME.contains(next);
    }

    private Token token(int i) { return tokens.get(i); }

    private boolean statementStart(String prev) { return prev.equals(";") || prev.equals("{") || prev.equals("}") || prev.isEmpty(); }

    private int functionCall(int i, String name, StringBuilder out) {
        var open = nextDefault(i);
        var close = closing(open);
        if (close < 0) return -1;
        var args = arguments(open, close);
        boolean rounding = ROUNDING.contains(name);
        int expected = rounding ? 2 : 1;
        if (args.size() != expected) return -1;
        var self = receiver(args.get(0)[0], args.get(0)[1]);
        if (rounding) {
            report(i, name + "(x, n): write x." + name + "(n).", "Make the first argument the receiver.", true);
            out.append(self).append('.').append(name).append('(').append(rewriteIsolated(args.get(1)[0], args.get(1)[1])).append(')');
        } else {
            report(i, name + "(x): write x." + name + ".", "Make the argument the receiver.", true);
            out.append(self).append('.').append(name);
        }
        pos = tokens.get(close).getStopIndex() + 1;
        return close;
    }

    /** Tests an encoded YYYYMMDD date, with whole-number year and month extracted using decimal division. */
    private int encodedDateTest(int i, StringBuilder out) {
        var open = nextDefault(i);
        var close = closing(open);
        if (close < 0) return -1;
        var args = arguments(open, close);
        if (args.size() != 1 || !atomic(args.get(0)[0], args.get(0)[1])) return -1;
        var n = rewriteIsolated(args.get(0)[0], args.get(0)[1]);
        var dateCheck = "(%1$s != null && %1$s >= 10101 && %1$s <= 99991231"
                + " && isDate((%1$s / 10000).floor, (%1$s / 100).floor %% 100, %1$s %% 100))";
        report(i, "isGregorianDate(n) is retired: write " + dateCheck.formatted("n") + ".",
                "Check the encoded date range and test its parts with isDate.", true);
        out.append(dateCheck.formatted(n));
        pos = tokens.get(close).getStopIndex() + 1;
        return close;
    }

    /** xs = append(xs, e); becomes xs += e; */
    private int appendStatement(int i, StringBuilder out) {
        int j = i;
        while (j >= 0 && j < tokens.size()) {
            if (isDefault(j)) {
                var u = txt(j);
                if (u.equals("=")) break;
                if (u.equals(";") || u.equals("{") || u.equals("}") || u.equals("(")) return -1;
            }
            j++;
        }
        if (j < 0 || j >= tokens.size() || j - i > 24) return -1;
        var call = nextDefault(j);
        if (call < 0 || !txt(call).equals("append")) return -1;
        var open = nextDefault(call);
        if (open < 0 || !txt(open).equals("(")) return -1;
        var close = closing(open);
        if (close < 0 || !nextText(close).equals(";")) return -1;
        var args = arguments(open, close);
        if (args.size() != 2 || !normalized(args.get(0)[0], args.get(0)[1]).equals(normalized(i, j))) return -1;
        report(call, "xs = append(xs, x): write xs += x.", "Replace the assignment with +=.", true);
        var lhs = text.substring(tokens.get(i).getStartIndex(), tokens.get(prevDefault(j)).getStopIndex() + 1);
        out.append(lhs).append(" += ").append(rewriteIsolated(args.get(1)[0], args.get(1)[1]));
        pos = tokens.get(close).getStopIndex() + 1;
        return close;
    }

    private boolean word(int i) { return i >= 0 && isDefault(i) && txt(i).matches("[A-Za-z_][A-Za-z0-9_]*"); }

    /** True when the expression tokens need parentheses to become one term of a && chain. */
    private boolean needsParentheses(int from, int to) {
        int depth = 0;
        for (int j = from; j < to; j++) {
            if (!isDefault(j)) continue;
            var u = txt(j);
            if (u.equals("(") || u.equals("[") || u.equals("{")) { depth++; continue; }
            if (u.equals(")") || u.equals("]") || u.equals("}")) { depth--; continue; }
            if (depth != 0) continue;
            if (u.equals("in") || u.equals("not")) return true;
            if (word(j) || ".+-*/%#^,".contains(u) && u.length() == 1) continue;
            var kind = symbol(j);
            if (kind != null && kind.endsWith("Literal")) continue;
            return true;
        }
        return false;
    }

    /** Type x = pick [first|last] coll by f = e and g = e2;  becomes  Type x = coll[f == e && g == e2].one|first|last; */
    private int pickStatement(int i, StringBuilder out) {
        if (!prevText(i).equals("=")) return -1;
        int eq = prevDefault(i), name = prevDefault(eq), type = name < 0 ? -1 : prevDefault(name);
        if (!word(name) || !word(type)) return -1;
        int first = nextDefault(i);
        String mode = null;
        if (word(first) && (txt(first).equals("first") || txt(first).equals("last"))) {
            int after = nextDefault(first);
            if (after > 0 && !txt(after).equals("by")) { mode = txt(first); first = after; }
        }
        if (!word(first)) return -1;
        int last = first;
        while (nextText(last).equals(".")) {
            last = nextDefault(nextDefault(last));
            if (!word(last)) return -1;
        }
        int by = nextDefault(last);
        if (by < 0 || !txt(by).equals("by")) return -1;
        var terms = new ArrayList<String>();
        int key = nextDefault(by), end = -1;
        while (true) {
            if (!word(key)) return -1;
            int assign = nextDefault(key);
            if (assign < 0 || !txt(assign).equals("=")) return -1;
            int from = nextDefault(assign), depth = 0, stop = -1;
            for (int j = from; j > 0 && j < tokens.size(); j++) {
                if (!isDefault(j)) continue;
                var u = txt(j);
                if (u.equals("(") || u.equals("[") || u.equals("{")) depth++;
                else if (u.equals(")") || u.equals("]") || u.equals("}")) depth--;
                else if (depth == 0 && (u.equals(";") || u.equals("and"))) { stop = j; break; }
                else if (depth < 0) return -1;
            }
            if (stop < 0 || from >= stop) return -1;
            int lastToken = prevDefault(stop);
            var value = rewriteIsolated(from, lastToken + 1);
            terms.add(txt(key) + " == " + (needsParentheses(from, lastToken + 1) ? "(" + value + ")" : value));
            end = lastToken;
            if (txt(stop).equals(";")) break;
            key = nextDefault(stop);
        }
        String terminal = mode == null ? "one" : mode;
        report(i, "pick: write " + text.substring(tokens.get(first).getStartIndex(), tokens.get(last).getStopIndex() + 1)
                + "[field == value && ...]." + terminal + (mode == null ? " (.first / .last for pick first / pick last)." : "."),
                "Replace pick ... by with a filter and ." + terminal + ".", true);
        out.append(text, tokens.get(first).getStartIndex(), tokens.get(last).getStopIndex() + 1)
                .append('[').append(String.join(" && ", terms)).append("].").append(terminal);
        pos = tokens.get(end).getStopIndex() + 1;
        return end;
    }

    private void enumDeclaration(int i) {
        var name = nextDefault(i);
        var open = name < 0 ? -1 : nextDefault(name);
        if (open > 0 && txt(open).equals("(")) {
            var headerClose = closing(open);
            open = headerClose < 0 ? -1 : nextDefault(headerClose);
        }
        if (open < 0 || !txt(open).equals("{") || !isIdentifier(name)) return;
        int depth = 0;
        boolean member = true;
        for (int j = open; j < tokens.size(); j = nextDefault(j)) {
            if (j < 0) break;
            var u = txt(j);
            if (u.equals("{") || u.equals("(")) { depth++; if (depth == 1) member = true; continue; }
            if (u.equals("}") || u.equals(")")) { depth--; if (depth == 0) break; continue; }
            if (depth == 1 && u.equals(",")) { member = true; continue; }
            if (depth == 1 && member && isIdentifier(j)) {
                member = false;
                if (!UPPER_SNAKE.matcher(u).matches()) {
                    var fixed = upperSnake(u);
                    report(j, "Enum member " + u + ": members are UPPER_SNAKE. Write " + txt(name) + "." + fixed + ".",
                            "Rename to " + fixed + ".", true);
                    collectedRenames.put(txt(name) + "." + u, fixed);
                    if (enumRenames.containsKey(txt(name) + "." + u)) {
                        // the old spelling stays the external (wire) value of the member
                        var after = nextDefault(j);
                        boolean plain = after >= 0 && (txt(after).equals(",") || txt(after).equals("}"));
                        renameAt.put(j, enumRenames.get(txt(name) + "." + u) + (plain ? ":\"" + u + "\"" : ""));
                    }
                }
            }
        }
    }
}
