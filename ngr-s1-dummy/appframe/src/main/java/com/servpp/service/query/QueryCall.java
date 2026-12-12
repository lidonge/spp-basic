package com.servpp.service.query;

import com.servpp.service.repository.ObjectRepository;

import java.util.Map;

/**
 * One invocation of a bound query.
 *
 * @param parameters the service inputs by parameter name (participant objects, so providers can navigate paths)
 * @param rowType    the declared result type of one row
 * @param scalar     true when the declared result is a single participant
 * @param repository the application's repository; providers on JDBC use its transaction connection
 */
public record QueryCall(Map<String, Object> parameters, Class<?> rowType, boolean scalar, ObjectRepository repository) {
    public QueryCall {
        parameters = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(parameters));
    }

    /** Run with the connection of the open business transaction, or a short-lived one when none is open. */
    public <T> T withConnection(ObjectRepository.ConnectionWork<T> work) {
        return repository.withQueryConnection(work);
    }
}
