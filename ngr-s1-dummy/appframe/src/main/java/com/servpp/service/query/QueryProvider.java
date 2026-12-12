package com.servpp.service.query;

/**
 * Service provider interface for APP query bindings ({@code query result using <name> "<reference>"}).
 * Generated business code depends only on the S++ query contract; a provider supplies the data.
 * Register implementations in {@code META-INF/services/com.servpp.service.query.QueryProvider}
 * or with {@link QueryProviders#register}. The default {@code repository} path (attribute-equality
 * repository queries) is not a provider and needs no registration.
 */
public interface QueryProvider {
    /** The name written after {@code using} in the APP file. */
    String name();

    /** Validate the binding and prepare an executor. Fail fast on an unusable reference. */
    QueryExecutor bind(QueryBinding binding);
}
