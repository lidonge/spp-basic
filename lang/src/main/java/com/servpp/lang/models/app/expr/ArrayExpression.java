package com.servpp.lang.models.app.expr;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppLocalVar;

/** A collection filter or property selection in a business expression. */
public final class ArrayExpression extends Expression {
    public final IExpression source;
    public final IExpression condition;
    public final String member;
    public final String elementName;
    SppLocalVar field;
    /** a.field: an array of the element field's values (set by the validator). */
    public boolean projection;
    /** a[i]: the condition is an integer position, not a predicate (set by the validator from the type of the bracket expression). */
    public boolean index;
    /** a[i].field: a field of the element at a position (set by the validator). */
    public boolean indexedField;
    /** {@code length} or {@code isDigital} of a String-valued source such as {@code s<i:j>}. */
    String textMember;
    /** A date property (year, monthEnd, ...) of a Date-valued source such as {@code (d + 1 month).year}. */
    String dateMember;
    /** {@code (t + 1 hour).date}: the UTC day of a DateTime-valued source (set by the validator). */
    public boolean instantDate;

    public ArrayExpression(IExpression source, IExpression condition, String member, String elementName) {
        this.source = source;
        this.condition = condition;
        this.member = member;
        this.elementName = elementName;
    }

    @Override public String getExpr() {
        return member == null ? source.getExpr() + "[...]" : source.getExpr() + "." + member;
    }

    @Override public void check(SppDomain domain) { }
}
