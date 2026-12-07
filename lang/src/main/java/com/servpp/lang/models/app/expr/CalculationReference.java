package com.servpp.lang.models.app.expr;

import com.servpp.lang.models.SppLocalVar;

/** Resolved lexical symbol; local variables never become service API parameters. */
public final class CalculationReference extends Reference {
    public SppLocalVar field;
    public SppLocalVar root;
    public boolean local;
    public String collectionMember;
    public String filterReceiver;
    /** {@code length} or {@code isDigital} of a scalar String path. */
    public String textMember;
    @Override public String getExpr() {
        if (textMember != null) {
            String path = getValue().substring(0, getValue().length() - textMember.length() - 1);
            return "com.servpp.service.runtime.SppText." + textMember + "(" + com.servpp.lang.general.NameUtil.getNameCall(local ? "$sppLocal_" + path : path) + ")";
        }
        if (filterReceiver != null)
            return com.servpp.lang.general.NameUtil.getNameCall(filterReceiver + "." + getValue());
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
