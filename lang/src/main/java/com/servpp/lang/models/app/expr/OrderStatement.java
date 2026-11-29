package com.servpp.lang.models.app.expr;

import com.servpp.lang.models.IContainer;

import java.util.ArrayList;
import java.util.List;

/**
 * The one statement of a {@code quantum order} service: a place statement
 * {@code Pay.fact => Receive.fact on Market limit|market { clauses }} or a cancel statement
 * {@code cancel on Market { order; owner; result }}. The statement is an intent, not a transfer: the order
 * engine expands it into same-asset transfers.
 */
public final class OrderStatement implements IJavaStatement {
    /** A named clause. {@code expression} is null for {@code result} and for a {@code tif} literal. */
    public static final class Clause {
        public final String name;
        public final IExpression expression;
        /** The literal text of {@code tif: gtc}, or the participant type of {@code result: Type}. */
        public String text;
        public final String sourceLocation;
        public Clause(String name, IExpression expression, String text, String sourceLocation) {
            this.name = name; this.expression = expression; this.text = text; this.sourceLocation = sourceLocation;
        }
    }

    public enum Kind { LIMIT, MARKET, CANCEL }

    private final Kind kind;
    private final Reference pay;
    private final Reference receive;
    private String market;
    private final List<Clause> clauses = new ArrayList<>();
    private final String sourceLocation;
    private IContainer parent;

    public OrderStatement(Kind kind, Reference pay, Reference receive, String market, String sourceLocation) {
        this.kind = kind; this.pay = pay; this.receive = receive; this.market = market; this.sourceLocation = sourceLocation;
    }

    public Kind kind() { return kind; }
    public boolean isCancel() { return kind == Kind.CANCEL; }
    /** The debited endpoint (null for a cancel). */
    public Reference pay() { return pay; }
    /** The credited endpoint (null for a cancel). */
    public Reference receive() { return receive; }
    /** The market participant type named after {@code on}. */
    public String market() { return market; }
    public void setMarket(String market) { this.market = market; }
    public List<Clause> clauses() { return clauses; }
    public String sourceLocation() { return sourceLocation; }

    public Clause clause(String name) {
        return clauses.stream().filter(clause -> clause.name.equals(name)).findFirst().orElse(null);
    }

    @Override public String getJavaStatement() { throw new IllegalStateException("A quantum order requires PHY lowering."); }
    @Override public IContainer getParent() { return parent; }
    @Override public void setParent(IContainer parent) { this.parent = parent; }
}
