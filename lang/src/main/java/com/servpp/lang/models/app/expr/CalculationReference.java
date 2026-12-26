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
    /** {@code length} or {@code isDigital} of a scalar String path. */
    public String textMember;
    /** {@code year}, {@code monthEnd}, ... of a scalar Date path. */
    public String dateMember;
    /** t.at for t.at.date or t.at.date.year: the DateTime path whose UTC day the reference reads. */
    public String instantPath;
    /** A quantum bound endpoint's {@code collection.field}: the member field, read from each member of the bound collection. */
    public SppLocalVar boundMemberField;
    @Override public String getExpr() {
        if (textMember != null) {
            String path = getValue().substring(0, getValue().length() - textMember.length() - 1);
            return "com.servpp.service.runtime.SppText." + textMember + "(" + checked(local ? "$sppLocal_" + path : path) + ")";
        }
        if (dateMember != null) {
            String path = getValue().substring(0, getValue().length() - dateMember.length() - 1);
            return "com.servpp.service.runtime.SppDates." + dateMember + "(" + read(path) + ")";
        }
        if (instantPath != null) return read(getValue());
        if (filterReceiver != null)
            return checked(filterReceiver + "." + getValue());
        if (collectionMember != null && (projectionField != null || !java.util.Set.of("length", "first", "last").contains(collectionMember))
                || collectionMember == null && projectionField != null)
            return CollectionChain.of(this).java(checked(local ? "$sppLocal_" + CollectionChain.of(this).basePath
                    : CollectionChain.of(this).basePath), null);
        if (collectionMember != null) {
            String path = getValue().substring(0, getValue().length() - collectionMember.length() - 1);
            return "com.servpp.service.runtime.ParticipantCollections." + collectionMember + "(" + checked(local ? "$sppLocal_" + path : path) + ")";
        }
        if (field instanceof com.servpp.lang.models.SppConstant constant) return constant.getJavaValue();
        if (!local) return checked(getValue());
        String value = "$sppLocal_" + getValue();
        return checked(value);
    }

    /** True when the root is a local bound from a .first or .last, so a path through it checks that local too. */
    public boolean checkedRoot() { return local && root != null && root.isEndpointLocal(); }

    private String checked(String path) {
        return com.servpp.lang.general.NameUtil.getCheckedCall(path, false, checkedRoot());
    }

    /** The Java read of a path; through a DateTime's .date it is the UTC day of that instant. */
    private String read(String path) {
        if (instantPath != null && path.equals(instantPath + ".date"))
            return "com.servpp.service.runtime.SppDateTimes.date(" + checked(local ? "$sppLocal_" + instantPath : instantPath) + ")";
        return checked(local ? "$sppLocal_" + path : path);
    }
}
