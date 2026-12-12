package com.servpp.service.repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.function.Function;

import com.servpp.service.runtime.WireMappedEnum;

/** A bound repository condition. A range may compare several columns lexicographically. */
public record RepositoryPredicate(Condition condition, List<String> paths, List<?> values, boolean descending) {
    public enum Condition {
        EQ, IN, GT, GE, LT, LE;

        public boolean range() { return this != EQ && this != IN; }
    }

    public RepositoryPredicate(Condition condition, List<String> paths, List<?> values) {
        this(condition, paths, values, false);
    }

    public RepositoryPredicate {
        paths = List.copyOf(paths);
        values = List.copyOf(values);
        if (paths.isEmpty() || condition == Condition.IN && paths.size() != 1
                || condition != Condition.IN && paths.size() != values.size()
                || condition == Condition.EQ && paths.size() != 1) {
            throw new IllegalArgumentException("QUERY_PREDICATE_ARITY");
        }
    }

    boolean matches(Function<String, Object> read) {
        Object first = read.apply(paths.getFirst());
        if (first == null) return false;
        if (condition == Condition.IN) return values.stream().anyMatch(value -> compare(first, value) == 0);
        for (int i = 0; i < paths.size(); i++) {
            Object actual = i == 0 ? first : read.apply(paths.get(i));
            if (actual == null) return false;
            int result = compare(actual, values.get(i));
            if (result != 0) return switch (condition) {
                case GT, GE -> result > 0;
                case LT, LE -> result < 0;
                case EQ, IN -> false;
            };
        }
        return condition == Condition.EQ || condition == Condition.GE || condition == Condition.LE;
    }

    public record Order(String path, boolean descending) {
        int compareValues(Object left, Object right) {
            return descending ? compare(right, left) : compare(left, right);
        }
    }

    static List<Order> rangeOrder(List<RepositoryPredicate> predicates) {
        return predicates.stream().filter(predicate -> predicate.condition.range())
                .flatMap(predicate -> predicate.paths.stream().map(path -> new Order(path, predicate.descending)))
                .toList();
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    static int compare(Object left, Object right) {
        if (left == right) return 0;
        if (left == null) return -1;
        if (right == null) return 1;
        left = wireValue(left);
        right = wireValue(right);
        if (left instanceof Number a && right instanceof Number b) {
            return new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString()));
        }
        if (left instanceof Comparable comparable && left.getClass().isInstance(right)) {
            return comparable.compareTo(right);
        }
        return left.toString().compareTo(right.toString());
    }

    private static Object wireValue(Object value) {
        if (value instanceof WireMappedEnum mapped) return mapped.getValue();
        return value instanceof Enum<?> item ? item.name() : value;
    }
}
