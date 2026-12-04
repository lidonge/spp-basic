package com.servpp.calc;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Accessors and constructors for the JSON-shaped calculate tree. */
public final class CalcTree {
    private CalcTree() { }

    public static Map<String, Object> object(Object... entries) {
        var fields = new LinkedHashMap<String, Object>();
        for (int index = 0; index < entries.length; index += 2)
            fields.put((String) entries[index], entries[index + 1]);
        return fields;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> map(Object value) {
        if (!(value instanceof Map<?, ?>)) throw new IllegalArgumentException("Expected an object");
        return (Map<String, Object>) value;
    }

    public static Map<String, Object> map(Map<String, Object> value, String key) {
        return map(value.get(key));
    }

    @SuppressWarnings("unchecked")
    public static <T> List<T> list(Map<String, Object> value, String key) {
        if (!(value.get(key) instanceof List<?> list)) throw new IllegalArgumentException("Expected an array: " + key);
        return (List<T>) list;
    }

    public static String text(Map<String, Object> value, String key) {
        if (!(value.get(key) instanceof String text)) throw new IllegalArgumentException("Expected a string: " + key);
        return text;
    }

    public static int integer(Map<String, Object> value, String key) {
        if (!(value.get(key) instanceof Integer number)) throw new IllegalArgumentException("Expected an integer: " + key);
        return number;
    }
}
