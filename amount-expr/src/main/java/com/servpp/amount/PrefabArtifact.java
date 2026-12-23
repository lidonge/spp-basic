package com.servpp.amount;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * A compiled prefab function: a named, versioned, pure decimal function of decimal parameters, identified by
 * the SHA-256 of its canonical form. The body is an {@link AmountExpr}-grammar expression over {@code @parameter}
 * names only: no balances, no prefab calls, no loops, so it is deterministic, side-effect free and bounded by
 * construction. The compiler produces the artifact and emits each one as a typed {@code <Domain>Prefabs} method; the LOCAL
 * store evaluates a {@code name#hash} call against a {@link PrefabRegistry}.
 */
public final class PrefabArtifact {
    public static final String FORMAT = "spp-prefab/1";

    private final String name;
    private final int version;
    private final List<String> parameters;
    private final AmountExpr body;
    private final String hash;

    private PrefabArtifact(String name, int version, List<String> parameters, AmountExpr body) {
        this.name = name;
        this.version = version;
        this.parameters = parameters;
        this.body = body;
        this.hash = sha256(canonicalText(name, version, parameters, body));
    }

    /** Verifies and builds the artifact; a body that breaks a rule is an {@code QUANTUM_AMOUNT_EXPRESSION_INVALID}. */
    public static PrefabArtifact of(String name, int version, List<String> parameters, String bodyText) {
        if (name == null || !name.matches("[A-Za-z_][A-Za-z0-9_]*")) throw AmountExpr.invalid("bad prefab name " + name);
        if (version < 1) throw AmountExpr.invalid("prefab version must be positive");
        List<String> declared = List.copyOf(parameters);
        if (declared.stream().distinct().count() != declared.size()) throw AmountExpr.invalid("duplicate prefab parameter");
        AmountExpr body = AmountExpr.parse(bodyText);
        if (!body.operands().isEmpty()) throw AmountExpr.invalid("a prefab reads no balances, only its parameters");
        if (!body.calls().isEmpty()) throw AmountExpr.invalid("a prefab cannot call another prefab");
        for (String used : body.params())
            if (!declared.contains(used)) throw AmountExpr.invalid("prefab body uses undeclared parameter @" + used);
        return new PrefabArtifact(name, version, declared, body);
    }

    public String name() { return name; }

    public int version() { return version; }

    public List<String> parameters() { return parameters; }

    public String body() { return body.canonical(); }

    /** The content hash a call names: {@code name#hash(...)}. */
    public String hash() { return hash; }

    /** The reference an expression writes to call this exact artifact. */
    public String reference() { return name + "#" + hash; }

    public String canonicalText() { return canonicalText(name, version, parameters, body); }

    private static String canonicalText(String name, int version, List<String> parameters, AmountExpr body) {
        return FORMAT + "\n" + name + "\n" + version + "\n" + String.join(",", parameters) + "\n" + body.canonical();
    }

    /** The body as a Java expression over {@link AmountOps}, parameters named by {@code parameter} (a prefab calls no prefab). */
    public String toJava(java.util.function.Function<String, String> parameter) {
        return body.toJava(parameter, (reference, arguments) -> null);
    }

    public BigDecimal apply(List<BigDecimal> arguments) {
        if (arguments.size() != parameters.size())
            throw new AmountException(AmountException.EXPRESSION, name + " takes " + parameters.size() + " arguments");
        Map<String, BigDecimal> bound = new HashMap<>();
        for (int i = 0; i < parameters.size(); i++) bound.put(parameters.get(i), arguments.get(i));
        return body.evaluate(new AmountExpr.Env() {
            @Override public BigDecimal operand(String ignored) { return null; }
            @Override public BigDecimal param(String parameter) { return bound.get(parameter); }
        });
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
