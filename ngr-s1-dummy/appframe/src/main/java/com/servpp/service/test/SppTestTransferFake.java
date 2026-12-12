package com.servpp.service.test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.repository.ObjectPropertyAccess;
import com.servpp.service.transaction.QuantumTransferExecution;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Declares the ledger effects of a faked quantum provider inside its existing settlement. */
final class SppTestTransferFake {
    private static final Pattern ENDPOINT = Pattern.compile("([a-zA-Z_][a-zA-Z_0-9]*)(?:\\[([0-9]+)])?\\.([a-zA-Z_][a-zA-Z_0-9]*)");

    private SppTestTransferFake() { }

    static void apply(Object value, List<String> names, Object[] participants, ObjectMapper mapper) {
        if (!(value instanceof List<?> transfers)) throw new IllegalArgumentException("transfers must be a list");
        for (Object transfer : transfers) {
            if (!(transfer instanceof Map<?, ?> fields) || !(fields.get("amount") instanceof BigDecimal amount)
                    || amount.signum() < 0)
                throw new IllegalArgumentException("Each transfer requires from, to and a non-negative decimal amount");
            Endpoint from = endpoint(fields.get("from"), names, participants);
            Endpoint to = endpoint(fields.get("to"), names, participants);
            // The generated direct path has no settlement boundary: its provider locks and settles the positions around the fake.
            boolean settling = QuantumTransferExecution.settling();
            if (settling) QuantumTransferExecution.requireDistinct(from.owner(), from.field(), to.owner(), to.field());
            else if (from.owner() == to.owner() && from.field().equals(to.field()))
                throw new IllegalArgumentException("QUANTUM_SELF_TRANSFER: both endpoints resolve to the same quantum position");
            from.add(amount.negate(), mapper);
            to.add(amount, mapper);
            if (settling) QuantumTransferExecution.applied();
        }
    }

    private static Endpoint endpoint(Object input, List<String> names, Object[] participants) {
        var match = ENDPOINT.matcher(String.valueOf(input));
        if (!match.matches() || !names.contains(match.group(1)))
            throw new IllegalArgumentException("Invalid transfer endpoint " + input + ". Use participant.field or participant[index].field");
        Object owner = participants[names.indexOf(match.group(1))];
        if (match.group(2) != null) {
            int index = Integer.parseInt(match.group(2));
            if (!(owner instanceof List<?> list) || index >= list.size())
                throw new IllegalArgumentException("No collection element at " + input);
            owner = list.get(index);
        }
        return new Endpoint(owner, match.group(3));
    }

    private record Endpoint(Object owner, String field) {
        void add(BigDecimal delta, ObjectMapper mapper) {
            Object value = ObjectPropertyAccess.read(owner, field);
            if (!(value instanceof Number number))
                throw new IllegalArgumentException("Quantum endpoint " + field + " must have a numeric value");
            try {
                mapper.updateValue(owner, Map.of(field, new BigDecimal(number.toString()).add(delta)));
            } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
                throw new IllegalArgumentException("Cannot set quantum endpoint " + field, failure);
            }
        }
    }
}
