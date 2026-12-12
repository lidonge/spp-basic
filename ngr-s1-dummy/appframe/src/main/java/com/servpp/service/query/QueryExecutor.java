package com.servpp.service.query;

import java.util.List;

/** Runs one bound query. Obtained once per binding from {@link QueryProvider#bind}. */
@FunctionalInterface
public interface QueryExecutor {
    /** Rows of {@link QueryCall#rowType()}; a scalar result expects at most one row. */
    List<?> execute(QueryCall call);
}
