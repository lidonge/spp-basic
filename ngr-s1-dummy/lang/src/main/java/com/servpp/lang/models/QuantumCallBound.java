package com.servpp.lang.models;

import com.servpp.lang.models.app.expr.IExpression;

/** A caller's post-trade interval; endpoints are captured before invocation. */
public final class QuantumCallBound {
    public final String path;
    public final IExpression minimum, maximum;
    public SppLocalVar participant;
    public String participantPath, property;
    /** An endpoint that reads a field of each member of a collection participant (accounts.floor) is evaluated per member. */
    public boolean perMemberMinimum, perMemberMaximum;
    public QuantumCallBound(String path, IExpression minimum, IExpression maximum) {
        this.path = path; this.minimum = minimum; this.maximum = maximum;
    }
}
