package com.servpp.service.runtime;

import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.sql.DataSource;

import com.servpp.service.transaction.TransactionContext;

public interface PhysicalBackendAdapter {
    Set<String> backendNames();

    default boolean supportsBackend(String backendName) {
        return backendNames().contains(backendName);
    }

    default boolean supportsTransaction(String transactionKind, String targetName) {
        return true;
    }

    default List<String> validationErrors(String backendName) {
        return List.of();
    }

    default String implementationType() {
        return getClass().getName();
    }

    default Map<String, String> configuration() {
        return Map.of();
    }





    default DataSource wrapDataSource(String backendName, String resourceKind, String resourceName,
                                      DataSource dataSource) {
        return dataSource;
    }

    default void begin(PhysicalBackendAssignment assignment, TransactionContext context, Object[] arguments) {
    }

    default void beforeExecute(PhysicalBackendAssignment assignment, TransactionContext context, Object[] arguments) {
    }

    default void afterExecute(PhysicalBackendAssignment assignment, TransactionContext context, Object[] arguments) {
    }

    default void commit(PhysicalBackendAssignment assignment, TransactionContext context, Object[] arguments) {
    }

    default void rollback(PhysicalBackendAssignment assignment, TransactionContext context, Object[] arguments,
                          Throwable cause) {
    }




}
