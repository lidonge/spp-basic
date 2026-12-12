package com.servpp.lang.models.app;

/**
 * APP binding of a query service result to a query provider: {@code query rows using mybatis "mappers/m.xml#stmt" svc;}.
 * The result is the service parameter at {@code argumentIndex}, or its {@code member} path.
 */
public record QueryBindingRule(String provider, String reference, int argumentIndex, String member) {
    public QueryBindingRule {
        member = member == null ? "" : member;
    }
}
