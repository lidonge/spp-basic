package com.servpp.lang.models.app.expr;

import com.servpp.lang.models.SppLocalVar;

/** Resolved lexical symbol; local variables never become service API parameters. */
public final class CalculationReference extends Reference {
    public SppLocalVar field;
    public SppLocalVar root;
    public boolean local;
    public String collectionMember;
    /** a.field of an array a (a projection), alone or followed by sum, min, max, first, last, length, exists, empty. */
    public String projectionField;
    public String filterReceiver;
    /** {@code length}, {@code isDigital} or {@code isAsciiDigits} of a scalar String path. */
    public String textMember;
    /** {@code year}, {@code monthEnd}, ... of a scalar Date path. */
    public String dateMember;
    /** A quantum bound endpoint's {@code collection.field}: the member field, read from each member of the bound collection. */
    public SppLocalVar boundMemberField;
    @Override public String getExpr() {
        if (textMember != null) {
            String path = getValue().substring(0, getValue().length() - textMember.length() - 1);
            return "com.servpp.service.runtime.SppText." + textMember + "(" + com.servpp.lang.general.NameUtil.getNameCall(local ? "$sppLocal_" + path : path) + ")";
        }
        if (dateMember != null) {
            String path = getValue().substring(0, getValue().length() - dateMember.length() - 1);
            return "com.servpp.service.runtime.SppDates." + dateMember + "(" + com.servpp.lang.general.NameUtil.getNameCall(local ? "$sppLocal_" + path : path) + ")";
        }
        if (filterReceiver != null)
            return com.servpp.lang.general.NameUtil.getNameCall(filterReceiver + "." + getValue());
        if (collectionMember != null && (projectionField != null || !java.util.Set.of("length", "first", "last").contains(collectionMember))
                || collectionMember == null && projectionField != null)
            return CollectionChain.of(this).java(com.servpp.lang.general.NameUtil.getNameCall(local ? "$sppLocal_" + CollectionChain.of(this).basePath
                    : CollectionChain.of(this).basePath), null);
        if (collectionMember != null) {
            String path = getValue().substring(0, getValue().length() - collectionMember.length() - 1);
            return "com.servpp.service.runtime.ParticipantCollections." + collectionMember + "(" + com.servpp.lang.general.NameUtil.getNameCall(local ? "$sppLocal_" + path : path) + ")";
        }
        if (field instanceof com.servpp.lang.models.SppConstant constant) return constant.getJavaValue();
        if (!local) { return super.getExpr(); }
        String value = "$sppLocal_" + getValue();
        return com.servpp.lang.general.NameUtil.getNameCall(value);
    }
}
