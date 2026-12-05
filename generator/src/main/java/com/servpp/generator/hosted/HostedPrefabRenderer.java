package com.servpp.generator.hosted;

import com.servpp.amount.PrefabArtifact;
import com.servpp.calc.CalcNumbers;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Renders the fully parenthesized canonical expression of a verified prefab. */
final class HostedPrefabRenderer {
    private static final Pattern TOKEN = Pattern.compile(
            "@[\\p{L}\\p{N}_]+|[\\p{L}_][\\p{L}\\p{N}_]*|[0-9]+(?:\\.[0-9]*)?|==|!=|<=|>=|&&|\\|\\||[()?:,+*/%<>!\\-]");

    private record Expression(String java, String operator, Expression left, Expression right) {
        Expression(String java) { this(java, null, null, null); }
    }

    private final List<String> tokens = new ArrayList<>();
    private final List<String> parameters;
    private final Function<String, String> literal;
    private int position;

    private HostedPrefabRenderer(PrefabArtifact prefab, Function<String, String> literal) {
        this.parameters = prefab.parameters();
        this.literal = literal;
        String body = prefab.body();
        var matcher = TOKEN.matcher(body);
        int offset = 0;
        while (matcher.find()) {
            if (!body.substring(offset, matcher.start()).isBlank()) throw invalid();
            tokens.add(matcher.group());
            offset = matcher.end();
        }
        if (!body.substring(offset).isBlank()) throw invalid();
    }

    static String render(PrefabArtifact prefab, Function<String, String> literal) {
        var renderer = new HostedPrefabRenderer(prefab, literal);
        var result = renderer.expression();
        if (renderer.position != renderer.tokens.size()) throw invalid();
        return result.java();
    }

    private Expression expression() {
        String token = next();
        if (token.equals("(")) return group();
        if (token.startsWith("@")) {
            int slot = parameters.indexOf(token.substring(1));
            if (slot < 0) throw invalid();
            return new Expression("p" + slot);
        }
        if (Character.isDigit(token.charAt(0))) return new Expression(literal.apply(token));
        return function(token);
    }

    private Expression group() {
        if (accept("-")) {
            var operand = expression();
            expect(")");
            return new Expression("(" + operand.java() + ").negate()");
        }
        if (accept("!")) {
            var operand = expression();
            expect(")");
            return new Expression("!(" + operand.java() + ")");
        }
        var left = expression();
        String operator = next();
        var right = expression();
        if (operator.equals("?")) {
            expect(":");
            var alternative = expression();
            expect(")");
            return new Expression("(" + left.java() + " ? " + right.java() + " : " + alternative.java() + ")");
        }
        expect(")");
        return new Expression(HostedJavaGenerator.binary(operator, left.java(), right.java()), operator, left, right);
    }

    private Expression function(String name) {
        expect("(");
        var value = expression();
        String rendered = switch (name) {
            case "abs" -> "(" + value.java() + ").abs()";
            case "min", "max" -> {
                expect(",");
                yield "(" + value.java() + ")." + name + "(" + expression().java() + ")";
            }
            case "floor", "ceil" -> "CalcNumbers.round(" + value.java() + ", BigDecimal.ZERO, java.math.RoundingMode."
                    + CalcNumbers.rounding(name) + ")";
            case "roundUp", "roundDown", "roundHalfUp", "roundHalfEven" -> {
                expect(",");
                String places = expression().java();
                String mode = "java.math.RoundingMode." + CalcNumbers.rounding(name);
                if ("/".equals(value.operator()))
                    yield "CalcNumbers.divideRounded(" + value.left().java() + ", " + value.right().java() + ", "
                            + places + ", " + mode + ")";
                yield "CalcNumbers.round(" + value.java() + ", " + places + ", " + mode + ")";
            }
            default -> throw invalid();
        };
        expect(")");
        return new Expression(rendered);
    }

    private String next() {
        if (position == tokens.size()) throw invalid();
        return tokens.get(position++);
    }

    private void expect(String token) {
        if (!accept(token)) throw invalid();
    }

    private boolean accept(String token) {
        if (position == tokens.size() || !tokens.get(position).equals(token)) return false;
        position++;
        return true;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Malformed canonical prefab expression");
    }
}
