package com.servpp.service.transaction;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

public record LogicalQuantumServiceCommand(
        Operation operation,
        String namespace,
        String resourceName,
        String requestKey,
        String originalRequestKey,
        AtomicGroupShape atomicGroupShape,
        List<Mutation> mutations,
        /** Asks for the post-settlement balances; sent only to a service that advertises SETTLE_RETURNS_BALANCES. */
        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean returnBalances,
        /** Amount transfers the service evaluates itself (SERVER_SIDE_AMOUNT); absent from the wire when empty. */
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<AmountTransfer> transfers) {

    public LogicalQuantumServiceCommand(Operation operation, String namespace, String resourceName,
            String requestKey, String originalRequestKey, AtomicGroupShape atomicGroupShape,
            List<Mutation> mutations, Boolean returnBalances) {
        this(operation, namespace, resourceName, requestKey, originalRequestKey, atomicGroupShape, mutations,
                returnBalances, null);
    }

    public LogicalQuantumServiceCommand(Operation operation, String namespace, String resourceName,
            String requestKey, String originalRequestKey, AtomicGroupShape atomicGroupShape,
            List<Mutation> mutations) {
        this(operation, namespace, resourceName, requestKey, originalRequestKey, atomicGroupShape, mutations, null, null);
    }

    /** {@code from -> to : expr}; {@code $name} reads the start balance of an operand, {@code @name} a decimal. */
    public record AmountTransfer(LogicalKey from, LogicalKey to, String expr,
                                 java.util.Map<String, LogicalKey> operands, java.util.Map<String, String> params) {
    }

    public enum Operation {
        ENTANGLE,
        REVERSE_ENTANGLE
    }

    public enum AtomicGroupShape {
        NONE,
        ONE_CONTRIBUTOR_MANY_RECIPIENTS,
        MANY_CONTRIBUTORS_ONE_RECIPIENT,
        NETTED_GROUP
    }

    public record LogicalKey(String namespace, String attributeId, String objectId) {
    }

    public record Definition(String numberType, String minValue, String maxValue, int scale) {
    }

    /** The caller's interval on the value a quantum takes after the command; either end may be null, not both. */
    public record Interval(@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String min,
                           @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String max) {
        public Interval {
            if (min == null && max == null) {
                throw new IllegalArgumentException("invocation bounds require a minimum or a maximum");
            }
        }
    }

    public record Mutation(LogicalKey logicalKey, Definition definition, String delta,
                           @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                           Interval invocationBounds) {
        public Mutation(LogicalKey logicalKey, Definition definition, String delta) {
            this(logicalKey, definition, delta, null);
        }
    }

    public LogicalQuantumServiceCommand {
        operation = requireNonNull(operation, "operation");
        namespace = requireText(namespace, "namespace");
        resourceName = requireText(resourceName, "resourceName");
        requestKey = requireText(requestKey, "requestKey");
        if (operation == Operation.ENTANGLE) {
            if (originalRequestKey != null) {
                throw new IllegalArgumentException("ENTANGLE must not declare originalRequestKey");
            }
        } else {
            originalRequestKey = requireText(originalRequestKey, "originalRequestKey");
            if (requestKey.equals(originalRequestKey)) {
                throw new IllegalArgumentException("reversal requestKey must differ from originalRequestKey");
            }
        }
        atomicGroupShape = requireNonNull(atomicGroupShape, "atomicGroupShape");
        if (mutations == null || mutations.size() < 2) {
            throw new IllegalArgumentException("logical quantum command requires at least two mutations");
        }
        mutations = List.copyOf(mutations);
        transfers = transfers == null || transfers.isEmpty() ? null : List.copyOf(transfers);
        if (returnBalances != null && !returnBalances) returnBalances = null;
    }

    private static String requireText(String value, String fieldName) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return value.trim();
    }

    private static <T> T requireNonNull(T value, String fieldName) {
        if (value == null) {
            throw new IllegalArgumentException(fieldName + " must not be null");
        }
        return value;
    }
}
