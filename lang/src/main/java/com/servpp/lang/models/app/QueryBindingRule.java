package com.servpp.lang.models.app;

/**
 * APP binding of a query service result to a query provider: {@code query rows using mybatis "mappers/m.xml#stmt" svc;}.
 * The result is the service parameter at {@code argumentIndex}, or its {@code member} path.
 */
public record QueryBindingRule(String provider, String reference, int argumentIndex, String member,
                               com.servpp.lang.models.SppClass rowClass, boolean collection) {
    public QueryBindingRule(String provider, String reference, int argumentIndex, String member) {
        this(provider, reference, argumentIndex, member, null, false);
    }
    public QueryBindingRule {
        member = member == null ? "" : member;
    }
}
