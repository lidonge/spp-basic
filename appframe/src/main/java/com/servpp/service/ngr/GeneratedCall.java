package com.servpp.service.ngr;

/**
 * Typed entry of a generated service for callers that hold its arguments as an array (a local delegate provider called
 * by {@code LocalDomainServices}): the generator emits {@code $call} as a direct call of the service method with
 * casts, and {@code $parameterTypes} as constants, so the runtime never looks up or invokes methods reflectively.
 */
public interface GeneratedCall {
    /** Calls the service method with the arguments in declaration order. */
    void $call(Object[] arguments);

    /** The declared (generic) parameter types in declaration order. The array is shared; do not modify it. */
    java.lang.reflect.Type[] $parameterTypes();
}
