package com.servpp.lang.models;

import com.servpp.amount.AmountException;
import com.servpp.amount.PrefabArtifact;
import com.servpp.lang.models.app.expr.IExpression;
import com.servpp.lang.models.app.expr.PrefabLowering;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A top-level {@code prefab} declaration of the SPP business layer: a pure decimal function of value parameters with a
 * declared result type, whose body is one {@code return} of an amount-grammar expression. The compiler verifies it
 * ({@link #compile()}) and builds the hashed {@link PrefabArtifact}; a transfer amount calls it as {@code name#hash}.
 * APP and PHY only register and transport the artifact.
 */
public final class SppPrefab {
    /** The stable rule ids of the prefab checks. */
    public static final String DUPLICATE = "SPP_PREFAB_DUPLICATE";
    public static final String BODY_SHAPE = "SPP_PREFAB_BODY_SHAPE";
    public static final String PARAMETER_TYPE = "SPP_PREFAB_PARAMETER_TYPE";
    public static final String MISUSED = "SPP_PREFAB_MISUSED";
    public static final String UNKNOWN = "SPP_PREFAB_UNKNOWN";
    public static final String ARGUMENTS = "SPP_PREFAB_ARGUMENTS";
    /** Version of the artifact the compiler builds; versions coexist in a store, a call names one by hash. */
    public static final int VERSION = 1;

    private static final Set<String> NUMERIC_TYPES = Set.of("short", "int", "long", "float", "double", "decimal", "BigDecimal", "BigInteger");
    private static final Pattern PRECISION = Pattern.compile("\\((\\d+),(\\d+)(?:,\\w+)?\\)");

    /** A value parameter; {@code precision} is the written {@code (p,s)} or null. */
    public record Parameter(String type, String precision, String name, String location) { }

    /** One statement of the body: a {@code return} (with its expression) or something else the compiler refuses. */
    public record Statement(boolean isReturn, String keyword, IExpression expression, String location, String parseError) { }

    private final String name;
    private final String resultType;
    private final String resultPrecision;
    private final String location;
    private final List<Parameter> parameters;
    private final List<Statement> statements;
    private boolean compiled;
    private PrefabArtifact artifact;
    private final List<String> diagnostics = new ArrayList<>();

    public SppPrefab(String name, String resultType, String resultPrecision, String location,
                     List<Parameter> parameters, List<Statement> statements) {
        this.name = name;
        this.resultType = resultType;
        this.resultPrecision = resultPrecision;
        this.location = location;
        this.parameters = List.copyOf(parameters);
        this.statements = List.copyOf(statements);
    }

    public String getName() { return name; }
    public String getLocation() { return location; }
    public String getResultType() { return resultType; }
    public List<Parameter> getParameters() { return parameters; }

    /** The verified return expression shared by compiler targets. */
    public IExpression getReturnExpression() {
        if (artifact() == null) throw new IllegalStateException("Invalid prefab " + name);
        return statements.getFirst().expression();
    }

    /** The artifact, or null when the declaration has errors (see {@link #diagnostics()}). */
    public synchronized PrefabArtifact artifact() { compile(); return artifact; }

    /** The compile errors of this declaration, each {@code Prefab name: location [RULE] message}. */
    public synchronized List<String> diagnostics() { compile(); return diagnostics; }

    public static boolean isNumericType(String type) { return NUMERIC_TYPES.contains(type); }

    private void fail(String rule, String where, String message) {
        diagnostics.add("Prefab " + name + ": " + where + " [" + rule + "] " + message);
    }

    /** Checks the declaration and builds its artifact; idempotent. {@code prefabNames} are all prefabs of the domain. */
    public synchronized void compile() { compile(Set.of()); }

    public synchronized void compile(Set<String> prefabNames) {
        if (compiled) return;
        compiled = true;
        Set<String> names = new LinkedHashSet<>();
        for (Parameter parameter : parameters) {
            if (!names.add(parameter.name())) fail(DUPLICATE, parameter.location(), "duplicate parameter " + parameter.name());
            if (!isNumericType(parameter.type())) fail(PARAMETER_TYPE, parameter.location(), "parameter " + parameter.name()
                    + " has type " + parameter.type() + "; a prefab takes numeric value parameters (short, int, long, float, double, decimal, BigDecimal, BigInteger)");
            else if (!validPrecision(parameter.precision())) fail(PARAMETER_TYPE, parameter.location(), "parameter "
                    + parameter.name() + " has precision " + parameter.precision() + "; use (precision,scale) with scale <= precision <= 38");
        }
        if (!isNumericType(resultType)) fail(PrefabLowering.TYPE_MISMATCH, location, "result type " + resultType
                + " is not numeric; a prefab returns a decimal amount");
        else if (!validPrecision(resultPrecision)) fail(PrefabLowering.TYPE_MISMATCH, location, "result precision "
                + resultPrecision + " is invalid; use (precision,scale) with scale <= precision <= 38");
        int returns = (int) statements.stream().filter(Statement::isReturn).count();
        for (Statement statement : statements)
            if (!statement.isReturn()) fail(BODY_SHAPE, statement.location(), "a prefab body is exactly one return of an "
                    + "expression; " + statement.keyword() + " is not allowed (no loops, assignments, locals, calls or I/O)");
        if (returns == 0 && statements.isEmpty()) fail(BODY_SHAPE, location, "a prefab body is exactly one return of an expression; the body is empty");
        else if (returns > 1) fail(BODY_SHAPE, statements.get(1).location(), "a prefab body is exactly one return; found " + returns);
        if (returns == 1 && statements.size() == 1) {
            Statement only = statements.get(0);
            if (only.parseError() != null) fail(PrefabLowering.EXPRESSION_UNSUPPORTED, only.location(), only.parseError());
            else try {
                String text = PrefabLowering.lower(only.expression(), names, prefabNames);
                try {
                    // the compiler, QService and LOCAL share one grammar: what the evaluator cannot parse is never deployed
                    com.servpp.amount.AmountExpr.parse(text);
                    if (diagnostics.isEmpty()) artifact = PrefabArtifact.of(name, VERSION, List.copyOf(names), text);
                } catch (AmountException invalid) {
                    fail(PrefabLowering.TYPE_MISMATCH, only.location(), invalid.detail());
                }
            } catch (PrefabLowering.Problem problem) {
                fail(problem.rule(), only.location(), problem.getMessage());
            }
        }
        if (!diagnostics.isEmpty()) artifact = null;
    }

    private static boolean validPrecision(String precision) {
        if (precision == null) return true;
        Matcher matcher = PRECISION.matcher(precision.replace(" ", ""));
        if (!matcher.matches()) return false;
        int digits = Integer.parseInt(matcher.group(1)), scale = Integer.parseInt(matcher.group(2));
        return digits >= 1 && digits <= 38 && scale <= digits;
    }
}
