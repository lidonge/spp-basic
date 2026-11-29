package com.servpp.service.transaction;

import java.util.List;

/**
 * Mirror of QService's {@code GET /logical/quanta/{namespace}/{attributeId}/{objectId}}: the committed
 * business value of one logical quantum, the spaces that hold exactly it and the number of replicas.
 */
public record LogicalQuantumValueResponse(
        LogicalQuantumServiceCommand.LogicalKey logicalKey,
        String value,
        String physicalValue,
        List<String> spaces,
        int replicas) {

    public LogicalQuantumValueResponse {
        if (logicalKey == null) {
            throw new IllegalArgumentException("logicalKey must not be null");
        }
        if (value == null || value.isBlank() || physicalValue == null || physicalValue.isBlank()) {
            throw new IllegalArgumentException("value and physicalValue must not be blank");
        }
        spaces = spaces == null ? List.of() : List.copyOf(spaces);
    }
}
