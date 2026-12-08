import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import org.springframework.beans.BeanUtils;
import org.springframework.beans.BeanWrapperImpl;

final class SppParticipants {
    private SppParticipants() { }

    static <T> T assign(T target, T source, Set<Object> confirmation) {
        if (source == null && target != null) {
            if (confirmation.contains(target)) confirmation.remove(target);
            return target;
        }
        return hydrateCopy(target, source);
    }

    static void copyBoundFact(com.fasterxml.jackson.databind.ObjectMapper json, Object source, Object target, String fact) {
        var from = new BeanWrapperImpl(source);
        var to = new BeanWrapperImpl(target);
        Object value = json.convertValue(from.getPropertyValue(fact), to.getPropertyType(fact));
        to.setPropertyValue(fact, hydrateCopy(to.getPropertyValue(fact), value));
    }

    @SuppressWarnings("unchecked")
    static <T> T hydrateCopy(T target, T source) {
        return (T) copy(target, source, new IdentityHashMap<>());
    }

    private static Object copy(Object target, Object source, IdentityHashMap<Object, Object> copies) {
        if (source == null || source == target || source instanceof Enum<?>) return source;
        Object seen = copies.get(source);
        if (seen != null) return seen;
        if (source instanceof List<?> list) return copyList(target, list, copies);
        Class<?> type = source.getClass();
        if (type.isArray()) {
            int size = Array.getLength(source);
            Object values = Array.newInstance(type.getComponentType(), size);
            copies.put(source, values);
            for (int index = 0; index < size; index++)
                Array.set(values, index, copy(null, Array.get(source, index), copies));
            return values;
        }
        if (type.getName().startsWith("java.")) return source;
        if (target == null || target.getClass() != type) target = BeanUtils.instantiateClass(type);
        copies.put(source, target);
        var in = new BeanWrapperImpl(source);
        var out = new BeanWrapperImpl(target);
        for (var property : out.getPropertyDescriptors()) {
            String name = property.getName();
            if (!"sppRevision".equals(name) && property.getReadMethod() != null && property.getWriteMethod() != null)
                out.setPropertyValue(name, copy(out.getPropertyValue(name), in.getPropertyValue(name), copies));
        }
        return target;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> copyList(Object target, List<?> source, IdentityHashMap<Object, Object> copies) {
        List<Object> values = target instanceof List<?> list ? (List<Object>) list : new ArrayList<>();
        copies.put(source, values);
        var next = new ArrayList<>(source.size());
        for (int index = 0; index < source.size(); index++)
            next.add(copy(index < values.size() ? values.get(index) : null, source.get(index), copies));
        values.clear();
        values.addAll(next);
        return values;
    }
}
