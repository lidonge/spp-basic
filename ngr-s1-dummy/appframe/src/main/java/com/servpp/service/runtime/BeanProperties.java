package com.servpp.service.runtime;

import java.beans.IntrospectionException;
import java.beans.Introspector;
import java.beans.PropertyDescriptor;

/**
 * Cached bean property descriptors. {@code Introspector.getBeanInfo(type, Object.class)} is not cached by the JDK and
 * probes the class path for an explicit {@code <Type>BeanInfo} class on every call (a thrown and discarded
 * ClassNotFoundException each time), which dominated the cost of a generated scenario call. The result for a class
 * never changes, so it is computed once per class and shared; callers must treat the array as read-only.
 */
public final class BeanProperties {
    private static final PropertyDescriptor[] NONE = new PropertyDescriptor[0];
    private static final ClassValue<Entry> CACHE = new ClassValue<>() {
        @Override protected Entry computeValue(Class<?> type) {
            try { return new Entry(named(type, Introspector.getBeanInfo(type, Object.class).getPropertyDescriptors()), null); }
            catch (IntrospectionException failure) { return new Entry(NONE, failure); }
        }
    };
    private record Entry(PropertyDescriptor[] properties, IntrospectionException failure) { }

    private BeanProperties() { }

    /**
     * The JDK derives the property name of {@code getXAmount} as {@code XAmount} (two leading capitals stay), while the S++
     * field, the JSON name and the table column are {@code xAmount}. A field with a single lower-case letter prefix is named
     * after its declared field, so every reader sees the same fact name as the generated model and the JDBC mapping.
     */
    private static PropertyDescriptor[] named(Class<?> type, PropertyDescriptor[] properties) {
        for (PropertyDescriptor property : properties) {
            String name = property.getName();
            if (name.length() > 1 && Character.isUpperCase(name.charAt(0)) && Character.isUpperCase(name.charAt(1))) {
                String field = Character.toLowerCase(name.charAt(0)) + name.substring(1);
                if (declares(type, field) && !declares(type, name)) property.setName(field);
            }
        }
        return properties;
    }

    private static boolean declares(Class<?> type, String field) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            try { c.getDeclaredField(field); return true; } catch (NoSuchFieldException absent) { }
        }
        return false;
    }

    /** The property descriptors of {@code type} up to, excluding, {@link Object}; same content as the JDK call. */
    public static PropertyDescriptor[] of(Class<?> type) throws IntrospectionException {
        Entry entry = CACHE.get(type);
        if (entry.failure() != null) throw entry.failure();
        return entry.properties();
    }
}
