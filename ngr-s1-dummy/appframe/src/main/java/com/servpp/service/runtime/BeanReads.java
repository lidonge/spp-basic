package com.servpp.service.runtime;

import java.beans.IntrospectionException;
import java.lang.reflect.Method;

/**
 * Cached readable bean properties of a class: name and an accessible getter, in the order of {@link BeanProperties}.
 * Properties without a read method are left out. The array is shared; callers must treat it as read-only.
 */
final class BeanReads {
    record Read(String name, Method getter, FastAccess.Getter access) { }

    private static final Read[] NONE = new Read[0];
    private record Entry(Read[] reads, IntrospectionException failure) { }
    private static final ClassValue<Entry> CACHE = new ClassValue<>() {
        @Override protected Entry computeValue(Class<?> type) {
            try {
                var properties = BeanProperties.of(type);
                var reads = new java.util.ArrayList<Read>(properties.length);
                for (var property : properties) {
                    Method getter = property.getReadMethod();
                    if (getter == null) continue;
                    try { getter.setAccessible(true); } catch (RuntimeException notAccessible) { /* used as before: public access */ }
                    reads.add(new Read(property.getName(), getter, FastAccess.getter(getter)));
                }
                return new Entry(reads.isEmpty() ? NONE : reads.toArray(Read[]::new), null);
            } catch (IntrospectionException failure) {
                return new Entry(NONE, failure);
            }
        }
    };

    private BeanReads() { }

    static Read[] of(Class<?> type) throws IntrospectionException {
        Entry entry = CACHE.get(type);
        if (entry.failure() != null) throw entry.failure();
        return entry.reads();
    }
}
