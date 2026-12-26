package com.servpp.service.ngr;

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
        if (value.getClass().isArray()) return (T) copyArray(value, ModelFacts::copy);
        if (value instanceof java.util.Date date) return (T) date.clone();
        if (IMMUTABLE.get(value.getClass()) || value.getClass() == Object.class) return value;
        throw new IllegalStateException("MODEL_ACCESS_MISSING: " + value.getClass().getName());
    }

    /**
     * A deep copy of a model whose type lies on a reference cycle (its generated {@code sppCopy}): one identity map for
     * the whole copy, so a fact referred to twice is copied once and a cycle in the facts becomes the same cycle in the
     * copy instead of a copy without end. Models on no cycle keep their plain generated copy.
     */
    @SuppressWarnings("unchecked")
    public static <T extends SppModel> T copyGraph(T model) {
        return (T) copyGraph(model, new java.util.IdentityHashMap<>());
    }

    /**
     * A deep copy of a model or of a list, set, map or array of them, with one identity map for the whole copy: an object
     * referred to twice in the value is copied once, and a cycle becomes the same cycle in the copy.
     */
    @SuppressWarnings("unchecked")
    public static <T> T copyShared(T value) {
        return (T) copyGraph(value, new java.util.IdentityHashMap<>());
    }

    private static Object copyGraph(Object value, Map<Object, Object> copies) {
        if (value == null) return null;
        Object existing = copies.get(value);
        if (existing != null) return existing;
        if (value instanceof SppModel model) {
            SppModel result = model.sppNew();
            copies.put(value, result);
            model.sppEach((property, fact) -> result.sppSet(property, copyGraph(fact, copies)));
            return result;
        }
        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>(list.size());
            copies.put(value, result);
            for (Object item : list) result.add(copyGraph(item, copies));
            return result;
        }
        if (value instanceof Set<?> set) {
            Set<Object> result = new LinkedHashSet<>();
            copies.put(value, result);
            for (Object item : set) result.add(copyGraph(item, copies));
            return result;
        }
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> result = new LinkedHashMap<>();
            copies.put(value, result);
            map.forEach((key, item) -> result.put(key, copyGraph(item, copies)));
            return result;
        }
        if (value instanceof Object[] items) {
            Object[] result = items.clone();
            copies.put(value, result);
            for (int i = 0; i < result.length; i++) result[i] = copyGraph(result[i], copies);
            return result;
        }
        return copy(value);
    }

    /** The code with which a stored participant whose facts contain a reference cycle is refused. */
    public static final String REFERENCE_CYCLE = "PARTICIPANT_REFERENCE_CYCLE";

    /**
     * Refuses a graph of facts that refers back to an object on its own path ({@code a.peer = a}, {@code a.peer = b;
     * b.peer = a}) before it is stored: a stored document is a tree, and cutting the cycle would lose facts (a reply or a
     * trace cuts it instead, {@link CycleCut}). Throws {@code IllegalStateException(REFERENCE_CYCLE)}. An object
     * reached twice on different paths is not a cycle. The value is a model, or a list, set, map or array of them. Only
     * models the compiler marked {@link SppModel.ReachesCycle} are walked, through their typed accessors; for every
     * other value this is a type test.
     */
    public static void requireAcyclic(Object value) {
        if (value instanceof SppModel model) {
            if (model instanceof SppModel.ReachesCycle)
                acyclic(model, java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
        } else if (value instanceof java.util.Collection<?> items) {
            for (Object item : items) requireAcyclic(item);
        } else if (value instanceof Map<?, ?> map) {
            for (Object item : map.values()) requireAcyclic(item);
        } else if (value instanceof Object[] items) {
            for (Object item : items) requireAcyclic(item);
        }
    }

    private static void acyclic(Object value, Set<Object> path) {
        if (value instanceof SppModel model) {
            if (!(model instanceof SppModel.ReachesCycle)) return;
            if (!path.add(model)) throw new IllegalStateException(REFERENCE_CYCLE);
            model.sppEach((property, fact) -> acyclic(fact, path));
            path.remove(model);
        } else if (value instanceof java.util.Collection<?> items) {
            for (Object item : items) acyclic(item, path);
        } else if (value instanceof Map<?, ?> map) {
            for (Object item : map.values()) acyclic(item, path);
        } else if (value instanceof Object[] items) {
            for (Object item : items) acyclic(item, path);
        }
    }

    /**
     * A copy of an array of the same component type: object arrays element by element through {@code element},
     * primitive arrays by value.
     */
    public static Object copyArray(Object array, java.util.function.UnaryOperator<Object> element) {
        if (array instanceof Object[] items) {
            Object[] result = items.clone();
            for (int i = 0; i < result.length; i++) result[i] = element.apply(result[i]);
            return result;
        }
        if (array instanceof long[] a) return a.clone();
        if (array instanceof int[] a) return a.clone();
        if (array instanceof double[] a) return a.clone();
        if (array instanceof byte[] a) return a.clone();
        if (array instanceof char[] a) return a.clone();
        if (array instanceof boolean[] a) return a.clone();
        if (array instanceof float[] a) return a.clone();
        if (array instanceof short[] a) return a.clone();
        throw new IllegalArgumentException("MODEL_ARRAY_UNKNOWN: " + array.getClass().getName());
    }

    /** The element at {@code index} of a list, collection or array; a single value stands for index 0 (role sidecars). */
    public static Object at(Object value, int index) {
        if (value == null) return null;
        if (value instanceof List<?> list) return index < list.size() ? list.get(index) : null;
        if (value instanceof Iterable<?> items) {
            int current = 0;
            for (Object item : items) { if (current == index) return item; current++; }
            return null;
        }
        if (value.getClass().isArray()) { var items = arrayItems(value); return index < items.size() ? items.get(index) : null; }
        return index == 0 ? value : null;
    }

    /** The elements of an array, primitives boxed, in order. */
    public static List<Object> arrayItems(Object array) {
        if (array instanceof Object[] items) return java.util.Arrays.asList(items);
        List<Object> result = new ArrayList<>();
        if (array instanceof long[] a) for (long v : a) result.add(v);
        else if (array instanceof int[] a) for (int v : a) result.add(v);
        else if (array instanceof double[] a) for (double v : a) result.add(v);
        else if (array instanceof byte[] a) for (byte v : a) result.add(v);
        else if (array instanceof char[] a) for (char v : a) result.add(v);
        else if (array instanceof boolean[] a) for (boolean v : a) result.add(v);
        else if (array instanceof float[] a) for (float v : a) result.add(v);
        else if (array instanceof short[] a) for (short v : a) result.add(v);
        else throw new IllegalArgumentException("MODEL_ARRAY_UNKNOWN: " + (array == null ? "null" : array.getClass().getName()));
        return result;
    }

    /** An exact number narrowed to a numeric property type; an inexact narrowing fails. */
    @SuppressWarnings("unchecked")
    public static <T> T numberAs(java.math.BigDecimal value, Class<T> type) {
        if (value == null) return null;
        if (type.isPrimitive()) type = (Class<T>) (type == int.class ? Integer.class : type == long.class ? Long.class : type == double.class ? Double.class : type == float.class ? Float.class : type == short.class ? Short.class : type == byte.class ? Byte.class : type);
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

    private static final ClassValue<java.util.concurrent.ConcurrentHashMap<String, String>> STRICT = new ClassValue<>() {
        @Override protected java.util.concurrent.ConcurrentHashMap<String, String> computeValue(Class<?> type) { return new java.util.concurrent.ConcurrentHashMap<>(); }
    };
    private static final ClassValue<java.util.concurrent.ConcurrentHashMap<String, String>> LOOSE = new ClassValue<>() {
        @Override protected java.util.concurrent.ConcurrentHashMap<String, String> computeValue(Class<?> type) { return new java.util.concurrent.ConcurrentHashMap<>(); }
    };
    private static final String ABSENT = "";

    /** The declared property a name denotes: the name itself, or the name with a different case of its first letter. */
    private static String resolve(SppModel model, String name) {
        var memo = STRICT.get(model.getClass());
        String known = memo.get(name);
        if (known == null) {
            known = ABSENT;
            for (String declared : model.sppProperties())
                if (declared.equals(name) || (declared.length() == name.length() && !name.isEmpty()
                        && Character.toUpperCase(declared.charAt(0)) == Character.toUpperCase(name.charAt(0))
                        && declared.regionMatches(1, name, 1, name.length() - 1))) { known = declared; break; }
            memo.put(name, known);
        }
        return known;
    }

    /** The declared property a name denotes ignoring case, underscores and dots; null when none. */
    private static String resolveLoose(SppModel model, String name) {
        var memo = LOOSE.get(model.getClass());
        String known = memo.get(name);
        if (known == null) {
            known = ABSENT;
            String wanted = name.replace("_", "").replace(".", "").toLowerCase(java.util.Locale.ROOT);
            for (String declared : model.sppProperties())
                if (declared.replace("_", "").replace(".", "").toLowerCase(java.util.Locale.ROOT).equals(wanted)) { known = declared; break; }
            memo.put(name, known);
        }
        return known;
    }

    /** A property value; null when the model (or map entry) has no such property. */
    public static Object readOrNull(Object bean, String property) {
        if (bean instanceof Map<?, ?> facts) return facts.get(property);
        if (!(bean instanceof SppModel model) || property == null || property.isEmpty()) return null;
        String declared = resolve(model, property);
        return declared == ABSENT ? null : model.sppGet(declared);
    }

    /** Like {@link #readOrNull} with the loose name matching of table columns (case, underscores and dots ignored). */
    public static Object readLoose(Object bean, String property) {
        if (!(bean instanceof SppModel model) || property == null || property.isEmpty()) return null;
        String declared = resolveLoose(model, property);
        return declared == ABSENT ? null : model.sppGet(declared);
    }

    /** Whether the exact-or-first-letter-case name denotes a property of the model. */
    public static boolean hasProperty(Object bean, String property) {
        return bean instanceof SppModel model && property != null && !property.isEmpty() && resolve(model, property) != ABSENT;
    }

    private static SppModel declared(Object bean, String property) {
        if (!(bean instanceof SppModel model) || resolve(model, property) == ABSENT)
            throw new IllegalArgumentException("MODEL_PROPERTY_UNKNOWN: " + (bean == null ? "null" : bean.getClass().getName()) + "." + property);
        return model;
    }

    /** Reads a property by its declared name or the same name with a different first-letter case; unknown fails. */
    public static Object readDeclared(Object bean, String property) {
        SppModel model = declared(bean, property);
        return model.sppGet(resolve(model, property));
    }

    public static void writeDeclared(Object bean, String property, Object value) {
        SppModel model = declared(bean, property);
        model.sppSet(resolve(model, property), value);
    }

    /** A fresh instance of the nested model a declared property holds. */
    public static Object newNested(Object bean, String property) {
        SppModel model = declared(bean, property);
        return model.sppNewFact(resolve(model, property));
    }
}
