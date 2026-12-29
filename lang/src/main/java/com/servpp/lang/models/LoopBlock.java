package com.servpp.lang.models;

import com.servpp.lang.general.NameUtil;
import java.util.List;

/**
 * A bounded, sequential orchestration loop of a scenario: {@code for (slot : slots, max 20) { ... }}. The body
 * statements are the block's own statements; they run once per element of a snapshot of the header collection, in
 * order. A collection longer than {@code max} refuses the request before the first item (never truncated). The loop variable is the current element (the same object, not a copy) and is in
 * scope only inside the body.
 *
 * <p>The block has no {@link com.servpp.lang.general.IConstance.ScenarioType}: it is neither a serial nor a parallel
 * group, so code that tests {@code getScenarioType() == serial/parallel} does not take it for a group that runs its body
 * once, and {@link #getUpperType()} fails loudly. Every walker handles it explicitly (or descends through
 * {@link ServiceBaseBody}, which treats the body as statements of the scenario).
 */
public final class LoopBlock extends ExecuteBlock {
    private final String variable;
    private final String declaredType;
    private final String header;
    private final String bound;
    private final int line;
    private final int column;
    private SppLocalVar collection;
    private SppLocalVar element;
    private int maximum;

    public LoopBlock(String variable, String declaredType, String header, String bound, int line, int column) {
        this.variable = variable;
        this.declaredType = declaredType;
        this.header = header;
        this.bound = bound;
        this.line = line;
        this.column = column;
    }

    /** The loop variable name ({@code slot}). */
    public String getVariable() { return variable; }

    /** The element type written before the variable (an error, SPP_SCENARIO_LOOP_FORM), or null. */
    public String getDeclaredType() { return declaredType; }

    /** The header expression as written ({@code slots}, {@code req.lines}). */
    public String getHeader() { return header; }

    /** The bound as written after {@code max} (a literal or a constant name), or null when missing. */
    public String getBound() { return bound; }

    public int getLine() { return line; }

    public int getColumn() { return column; }

    /** The resolved header collection (a one-dimensional participant collection), or null when the header is illegal. */
    public SppLocalVar getCollection() { return collection; }

    /** The header path in the scenario's participant space ({@code slots}, {@code req.lines}). */
    public String getCollectionPath() { return NameUtil.normalizeParticipantReference(header); }

    /** The element participant the loop variable names, or null when the header is illegal. */
    public SppLocalVar getElement() { return element; }

    /** The resolved compile-time bound (at least 1), or 0 when it is missing or illegal. */
    public int getMaximum() { return maximum; }

    public void setMaximum(int maximum) { this.maximum = maximum; }

    /** Resolves the header against the enclosing scope; the element is a scalar participant of the header's element type. */
    public void resolveHeader() {
        if (getParent() == null || header == null) return;
        var resolved = getParent().getQualifieField(getCollectionPath());
        collection = resolved;
        if (resolved != null && resolved.getArrayDimension() == 1 && resolved.getType() instanceof SppClass type
                && type.getType() != null) {
            element = new SppLocalVar(type, variable);
        }
    }

    public List<IServiceBodyStatement> getBody() {
        return getSppServiceCallList() == null ? List.of() : getSppServiceCallList();
    }

    /** The loop variable and its members resolve to the element; every other name to the enclosing scope. */
    @Override
    public SppLocalVar getQualifieField(String qualifiedName) {
        String name = NameUtil.normalizeParticipantReference(qualifiedName);
        String[] parts = name.split("\\.");
        if (parts[0].equals(variable)) {
            if (element == null) resolveHeader();
            if (element == null) return null;
            SppLocalVar current = element;
            for (int index = 1; index < parts.length; index++) {
                if (current.getArrayDimension() != 0 || !(current.getType() instanceof SppClass type)) return null;
                current = type.getField(parts[index]);
                if (current == null) return null;
            }
            return current;
        }
        return super.getQualifieField(qualifiedName);
    }

    @Override
    public String checkQualifiedName(String qualifiedName) {
        String name = NameUtil.normalizeParticipantReference(qualifiedName);
        if (name.split("\\.")[0].equals(variable))
            return getQualifieField(name) == null ? "Var " + name + " not found!" : null;
        return super.checkQualifiedName(qualifiedName);
    }

    /** The innermost loop around {@code statement} whose variable is {@code name}, or null. */
    public static LoopBlock declaring(IServiceBodyStatement statement, String name) {
        String root = NameUtil.normalizeParticipantReference(name).split("\\.")[0];
        for (ServiceBaseBody body = statement == null ? null : statement.getParent(); body != null; body = body.getParent())
            if (body instanceof LoopBlock loop && loop.variable.equals(root)) return loop;
        return null;
    }

    /** The innermost loop that encloses {@code statement}, or null. */
    public static LoopBlock enclosing(IServiceBodyStatement statement) {
        for (ServiceBaseBody body = statement == null ? null : statement.getParent(); body != null; body = body.getParent())
            if (body instanceof LoopBlock loop) return loop;
        return null;
    }

    @Override
    public String getParentUpperType() {
        return getParent() instanceof ExecuteBlock group ? group.getParentUpperType() : "";
    }

    @Override
    public String getUpperType() {
        throw new IllegalStateException("SPP_SCENARIO_LOOP: the scenario loop over " + header
                + " reached a serial/parallel group path; every target emits LoopBlock explicitly");
    }

    @Override
    public String toString() {
        return "LoopBlock{for (" + variable + " : " + header + ", max " + bound + "), body=" + sppServiceCallList + '}';
    }
}
