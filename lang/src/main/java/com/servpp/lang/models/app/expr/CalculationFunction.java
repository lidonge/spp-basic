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
    /** {@code file:line:column} of the call, when it was written in source. */
    public String sourceLocation;

    public CalculationFunction(String name, List<IExpression> arguments) {
        this.name = name;
        this.arguments = List.copyOf(arguments);
    }
    public String getName() { return useQualifiedReference ? ".reference" : name; }
    public List<IExpression> getArguments() { return useQualifiedReference ? List.of(qualifiedReference) : arguments; }
    @Override public String getExpr() { throw new IllegalStateException("Calculation functions require PHY lowering."); }
    @Override public void check(SppDomain domain) { }
}
