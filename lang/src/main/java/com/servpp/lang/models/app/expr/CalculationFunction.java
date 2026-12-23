package com.servpp.lang.models.app.expr;

import com.servpp.lang.models.SppDomain;
import java.util.List;

/** A business operation, independent of the Java representation. */
public final class CalculationFunction extends Expression {
    private final String name;
    private final List<IExpression> arguments;
    // A dotted name can denote an existing attribute. Resolve it before interpreting a suffix as a property.
    public CalculationReference qualifiedReference;
    public boolean useQualifiedReference;
    /** Set by the validator when the call stands for another expression, such as an enum member's value lookup. */
    public IExpression lowered;
    /** What an emitter renders when {@link #useQualifiedReference}: the lowered expression or the qualified attribute. */
    public IExpression substitute() { return lowered != null ? lowered : qualifiedReference; }
    /** {@code file:line:column} of the call, when it was written in source. */
    public String sourceLocation;
    /** Set by the validator for {@code x in a}: the right side is an array (a field, a filtered projection a[c].f ...), not a String. */
    public boolean membership;
    /** {@code t in [a, b]} over DateTime values (set by the validator). */
    public boolean instant;

    public CalculationFunction(String name, List<IExpression> arguments) {
        this.name = name;
        this.arguments = List.copyOf(arguments);
    }
    public String getName() { return useQualifiedReference ? ".reference" : name; }
    public List<IExpression> getArguments() { return useQualifiedReference ? List.of(substitute()) : arguments; }
    @Override public String getExpr() { throw new IllegalStateException("Calculation functions require PHY lowering."); }
    @Override public void check(SppDomain domain) { }
}
