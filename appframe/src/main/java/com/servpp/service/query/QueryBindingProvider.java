package com.servpp.service.query;

import java.util.function.Supplier;

import com.servpp.service.repository.ObjectRepository;

/**
 * Implemented by generated query services that APP binds to a {@link QueryProvider}. The generated body fills its
 * results through {@link BoundQuery}; the runtime only hands over the repository once, when the service is installed.
 */
public interface QueryBindingProvider {
    void configureQueryRepository(Supplier<ObjectRepository> repository);
}
