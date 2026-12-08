import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.BeanUtils;
import org.springframework.beans.BeanWrapperImpl;

final class SppParticipants {
    private SppParticipants() { }

    static boolean sameIdentity(Object left, Object right, String... paths) {
        if (left == null || right == null || left.getClass() != right.getClass()) return false;
        var from = new BeanWrapperImpl(left);
        var to = new BeanWrapperImpl(right);
        for (String path : paths) {
            if (!from.isReadableProperty(path) || !to.isReadableProperty(path)) return false;
            Object key = from.getPropertyValue(path);
            if (key == null || !key.equals(to.getPropertyValue(path))) return false;
        }
        return true;
    }

    static boolean sameFacts(Object left, Object right, Map<Class<?>, List<String>> schema) {
        return sameFacts(left, right, schema, new IdentityHashMap<>());
    }

    private static boolean sameFacts(Object left, Object right, Map<Class<?>, List<String>> schema,
                                     IdentityHashMap<Object, IdentityHashMap<Object, Boolean>> seen) {
        if (left == right) return true;
        if (left == null || right == null) return false;
        if (left instanceof Number a && right instanceof Number b)
            return new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString())) == 0;
        if (seen.computeIfAbsent(left, unused -> new IdentityHashMap<>()).put(right, true) != null) return true;
        if (left instanceof List<?> a && right instanceof List<?> b) {
            if (a.size() != b.size()) return false;
            for (int index = 0; index < a.size(); index++)
                if (!sameFacts(a.get(index), b.get(index), schema, seen)) return false;
            return true;
        }
        var type = left.getClass();
        if (type != right.getClass()) return false;
        if (type.isArray()) {
            if (Array.getLength(left) != Array.getLength(right)) return false;
            for (int index = 0; index < Array.getLength(left); index++)
                if (!sameFacts(Array.get(left, index), Array.get(right, index), schema, seen)) return false;
            return true;
        }
        var facts = schema.get(type);
        if (facts == null) return left.equals(right);
        var a = new BeanWrapperImpl(left);
        var b = new BeanWrapperImpl(right);
        for (String fact : facts) {
            if (!sameFacts(a.getPropertyValue(fact), b.getPropertyValue(fact), schema, seen)) return false;
        }
        return true;
    }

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
        var type = to.getPropertyTypeDescriptor(fact);
        var javaType = json.getTypeFactory().constructType(type.getResolvableType().getType());
        Object value = json.convertValue(from.getPropertyValue(fact), javaType);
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
