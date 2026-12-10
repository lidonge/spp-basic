package com.servpp.lang.models.app;

import java.util.List;

/**
 * An APP table whose rows the generated straight-line scenario path reads and writes with typed code
 * ({@code scenarioPath: straight}): the generator emitted {@code className} with {@code lock}, {@code save},
 * {@code copy} and {@code restore} for entity {@code entity}.
 */
public record StraightTable(String entity, String className, String tableName, List<String> keyFields) { }
