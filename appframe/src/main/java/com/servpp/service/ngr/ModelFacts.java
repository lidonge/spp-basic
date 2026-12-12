package com.servpp.service.ngr;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Per-request data handling over generated models (NGR S4): reads, writes and deep copies through
 * {@link SppModel}, with maps standing in for deserialized snapshot facts. Nothing here decides behaviour from metadata.
 */
public final class ModelFacts {
    private static final String[] NONE = new String[0];

    private ModelFacts() { }

    public static boolean isModel(Object value) { return value instanceof SppModel; }

    /** The property names of a model; empty for anything else. */
    public static String[] properties(Object value) { return value instanceof SppModel model ? model.sppProperties() : NONE; }

    /** Visits the properties of a model; nothing for anything else. */
    public static void each(Object value, java.util.function.BiConsumer<String, Object> visitor) {
        if (value instanceof SppModel model) model.sppEach(visitor);
    }

    public static boolean has(Object value, String property) {
        if (!(value instanceof SppModel model)) return false;
        for (String name : model.sppProperties()) if (name.equals(property)) return true;
        return false;
    }

    /** A model property, or a map entry of a deserialized snapshot. */
    public static Object get(Object bean, String property) {
        if (bean instanceof Map<?, ?> facts) return facts.get(property);
        if (bean instanceof SppModel model) return model.sppGet(property);
        throw new IllegalArgumentException("MODEL_ACCESS_MISSING: " + (bean == null ? "null" : bean.getClass().getName()));
    }

    public static void set(Object bean, String property, Object value) {
        if (bean instanceof SppModel model) model.sppSet(property, value);
        else throw new IllegalArgumentException("MODEL_ACCESS_MISSING: " + (bean == null ? "null" : bean.getClass().getName()));
    }

    /** Values that are never entered or copied: JDK types, numbers, enums and wire-mapped enums. */
    private static final ClassValue<Boolean> IMMUTABLE = new ClassValue<>() {
        @Override protected Boolean computeValue(Class<?> type) {
            return type.isPrimitive() || type.isEnum() || Number.class.isAssignableFrom(type)
                    || com.servpp.service.runtime.WireMappedEnum.class.isAssignableFrom(type)
                    || (type.getName().startsWith("java.") && !java.util.Collection.class.isAssignableFrom(type)
                        && !Map.class.isAssignableFrom(type) && type != java.util.Date.class);
        }
    };

    /** Whether the walk over a graph of facts never enters a value of this class. */
    public static boolean leaf(Class<?> type) {
        return IMMUTABLE.get(type) && !type.isArray();
    }

    /** A deep copy of facts: models by their generated copy, collections, maps and arrays element by element. */
    @SuppressWarnings("unchecked")
    public static <T> T copy(T value) {
        if (value == null) return null;
        if (value instanceof SppModel model) return (T) model.sppCopy();
        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>(list.size());
            for (Object item : list) result.add(copy(item));
            return (T) result;
        }
        if (value instanceof Set<?> set) {
            Set<Object> result = new LinkedHashSet<>();
            for (Object item : set) result.add(copy(item));
            return (T) result;
        }
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> result = new LinkedHashMap<>();
            map.forEach((key, item) -> result.put(key, copy(item)));
            return (T) result;
        }
        if (value.getClass().isArray()) {
            int size = Array.getLength(value);
            Object result = Array.newInstance(value.getClass().getComponentType(), size);
            for (int i = 0; i < size; i++) Array.set(result, i, copy(Array.get(value, i)));
            return (T) result;
        }
        if (value instanceof java.util.Date date) return (T) date.clone();
        if (IMMUTABLE.get(value.getClass()) || value.getClass() == Object.class) return value;
        throw new IllegalStateException("MODEL_ACCESS_MISSING: " + value.getClass().getName());
    }

    /** An exact number narrowed to a numeric property type; an inexact narrowing fails. */
    @SuppressWarnings("unchecked")
    public static <T> T numberAs(java.math.BigDecimal value, Class<T> type) {
        if (value == null) return null;
        Object result;
        if (type == java.math.BigDecimal.class) result = value;
        else if (type == java.math.BigInteger.class) result = value.toBigIntegerExact();
        else if (type == Double.class) result = value.doubleValue();
        else if (type == Float.class) result = value.floatValue();
        else if (type == Long.class) result = value.longValueExact();
        else if (type == Integer.class) result = value.intValueExact();
        else if (type == Short.class) result = value.shortValueExact();
        else if (type == Byte.class) result = value.byteValueExact();
        else if (Number.class.isAssignableFrom(type)) result = value;
        else throw new IllegalArgumentException("MODEL_PROPERTY_NOT_NUMERIC: " + type.getName());
        return (T) result;
    }
}
