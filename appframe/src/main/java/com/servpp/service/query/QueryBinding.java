package com.servpp.service.query;

/**
 * An APP declaration that binds one S++ query service to a query provider.
 *
 * @param methodName    the bound service
 * @param provider      the provider name, for example {@code mybatis}
 * @param reference     provider-specific reference, for example {@code mappers/market.xml#stats}
 * @param argumentIndex index of the result participant among the service parameters
 * @param member        path of the result inside that participant, empty for the participant itself
 */
public record QueryBinding(String methodName, String provider, String reference, int argumentIndex, String member) {
    public QueryBinding {
        member = member == null ? "" : member;
    }
}
