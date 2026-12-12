package com.servpp.lang.models.app.expr;

import com.servpp.lang.models.IContainer;
import com.servpp.lang.models.SppLocalVar;
import java.util.*;

/** Java control structure whose expressions retain business numeric semantics. */
public final class CalculationControl implements IJavaStatement {
    public enum Kind { BLOCK, WHILE, FOR, EACH, SWITCH, CASE, LOCAL, BREAK, CONTINUE, EMPTY, PICK }
    public enum PickMode { ONE, FIRST, LAST }
    /** One key of a pick: the element field, the value it must equal, and the comparison the validator types. */
    public record PickKey(String field, IExpression value, OperationExpression match) { }
    /** Name of the hidden for-each element a pick key compares against. */
    public static final String PICK_ELEMENT = "$pick";
    public final Kind kind;
    public IExpression condition;
    public SppLocalVar local;
    public String sourceLocation;
    public String sourceText = "";
    public final List<IJavaStatement> body = new ArrayList<>();
    public final List<IJavaStatement> init = new ArrayList<>();
    public final List<IJavaStatement> update = new ArrayList<>();
    public PickMode pickMode = PickMode.ONE;
    public final List<PickKey> pickKeys = new ArrayList<>();
    public String collectionName;
    /** For a block built from {@code xs += {a: x}}: the collection path and the listed field names. */
    public String appendTarget;
    public final List<String> literalFields = new ArrayList<>();
    private IContainer parent;
    public CalculationControl(Kind kind) { this.kind = kind; }
    public List<IJavaStatement> children() {
        List<IJavaStatement> all = new ArrayList<>(init); all.addAll(body); all.addAll(update); return all;
    }
    @Override public String getJavaStatement() { throw new IllegalStateException("Business control requires PHY lowering."); }
    @Override public IContainer getParent() { return parent; }
    @Override public void setParent(IContainer parent) { this.parent = parent; }
}
