import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import org.springframework.beans.BeanUtils;
import org.springframework.beans.BeanWrapperImpl;

public final class SppParticipants {
    private SppParticipants() { }
    public interface OpenEnum { String code(); }

    /** A missing REST record component needs an empty collection. An explicit JSON null stays null. */
    public static final class RequestCollection extends com.fasterxml.jackson.databind.JsonDeserializer<Object>
            implements com.fasterxml.jackson.databind.deser.ContextualDeserializer {
        private com.fasterxml.jackson.databind.JsonDeserializer<Object> reader;

        @Override public RequestCollection createContextual(com.fasterxml.jackson.databind.DeserializationContext context,
                com.fasterxml.jackson.databind.BeanProperty property) throws com.fasterxml.jackson.databind.JsonMappingException {
            var contextual = new RequestCollection();
            contextual.reader = context.findContextualValueDeserializer(property.getType(), property);
            return contextual;
        }

        @Override public Object deserialize(com.fasterxml.jackson.core.JsonParser input,
                com.fasterxml.jackson.databind.DeserializationContext context) throws java.io.IOException {
            return reader.deserialize(input, context);
        }

        @Override public Object getAbsentValue(com.fasterxml.jackson.databind.DeserializationContext context)
                throws com.fasterxml.jackson.databind.JsonMappingException {
            return reader.getEmptyValue(context);
        }
    }

    /** A generated model: its deep copy is generated with it (no bean reflection, D-NGR-NOGENERIC). */
    public interface Copyable {
        Object sppCopyInto(Object target, IdentityHashMap<Object, Object> copies);
    }

    /** The deep copy of one property value; called by the generated {@code sppCopyInto}. */
    public static Object copyValue(Object target, Object source, IdentityHashMap<Object, Object> copies) {
        return copy(target, source, copies);
    }

    public static <T> T view(IdentityHashMap<Object, Map<Class<?>, Object>> views, Object participant,
                      Class<T> type, Supplier<T> factory) {
        if (participant == null) throw BusinessException.executionFailure("ROLE_PARTICIPANT_REQUIRED");
        @SuppressWarnings("unchecked")
        T view = (T) views.computeIfAbsent(participant, unused -> new HashMap<>())
                .computeIfAbsent(type, unused -> factory.get());
        return view;
    }

    public static Runnable checkpoint(Set<Object> confirmed, IdentityHashMap<Object, Object> baselines,
                               IdentityHashMap<Object, Map<Class<?>, Object>> views, Object... participants) {
        var seen = java.util.Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        var restore = new ArrayList<Runnable>();
        for (Object participant : participants) checkpointFacts(participant, seen, restore);
        var priorViews = new IdentityHashMap<Object, Map<Class<?>, Object>>();
        views.forEach((participant, byType) -> {
            priorViews.put(participant, new java.util.HashMap<>(byType));
            byType.values().forEach(view -> checkpointFacts(view, seen, restore));
        });
        var priorBaselines = new IdentityHashMap<>(baselines);
        var priorConfirmation = new ArrayList<>(confirmed);
        return () -> {
            restore.forEach(Runnable::run);
            views.clear();
            views.putAll(priorViews);
            baselines.clear();
            baselines.putAll(priorBaselines);
            confirmed.clear();
            confirmed.addAll(priorConfirmation);
        };
    }

    private static void checkpointFacts(Object value, Set<Object> seen, List<Runnable> restore) {
        if (value == null || value instanceof Enum<?> || value instanceof OpenEnum || !seen.add(value)) return;
        if (value instanceof List<?> list) {
            checkpointList(list, seen, restore);
        } else if (value.getClass().isArray()) {
            int length = Array.getLength(value);
            Object copy = Array.newInstance(value.getClass().getComponentType(), length);
            System.arraycopy(value, 0, copy, 0, length);
            restore.add(() -> System.arraycopy(copy, 0, value, 0, length));
            for (int index = 0; index < length; index++) checkpointFacts(Array.get(value, index), seen, restore);
        } else if (!value.getClass().getName().startsWith("java.")) {
            var bean = new BeanWrapperImpl(value);
            for (var property : bean.getPropertyDescriptors()) {
                if (property.getReadMethod() == null || property.getWriteMethod() == null) continue;
                String name = property.getName();
                Object previous = bean.getPropertyValue(name);
                restore.add(() -> bean.setPropertyValue(name, previous));
                checkpointFacts(previous, seen, restore);
            }
        }
    }

    private static <T> void checkpointList(List<T> list, Set<Object> seen, List<Runnable> restore) {
        var previous = new ArrayList<>(list);
        // A stored member list (SppMembers, emitted only with stored members) is a view of the rows: the database
        // rollback restores it, and it has no clear()/addAll().
        if (!"SppMembers".equals(list.getClass().getSimpleName())) restore.add(() -> {
            boolean changed = list.size() != previous.size();
            for (int index = 0; !changed && index < list.size(); index++)
                changed = list.get(index) != previous.get(index);
            if (changed) {
                list.clear();
                list.addAll(previous);
            }
        });
        previous.forEach(member -> checkpointFacts(member, seen, restore));
    }

    public static boolean sameIdentity(Object left, Object right, String... paths) {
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

    public static boolean sameFacts(Object left, Object right, Map<Class<?>, List<String>> schema) {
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

    public static void projectInto(Object source, Object target, Map<String, String> fields) {
        if (source == null || target == null) return;
        var from = new BeanWrapperImpl(source);
        var to = new BeanWrapperImpl(target);
        fields.forEach((property, origin) -> to.setPropertyValue(property, from.getPropertyValue(origin)));
    }

    /** Apply a generated take to a new or existing participant, evaluating both arguments once. */
    public static <S, T> T projectValue(S source, T target, java.util.function.BiConsumer<S, T> copy) {
        if (source != null && target != null) copy.accept(source, target);
        return target;
    }

    public static <T> T projected(Object source, T target, Map<String, String> fields) {
        projectInto(source, target, fields);
        return target;
    }

    public static <S, T> T projected(S source, T target, Map<String, String> fields,
                                     java.util.function.BiConsumer<S, T> calculate) {
        projectInto(source, target, fields);
        if (source != null && target != null) calculate.accept(source, target);
        return target;
    }

    public static <T> T assign(T target, T source, Set<Object> confirmation) {
        if (source == null && target != null) {
            if (confirmation.contains(target)) confirmation.remove(target);
            return target;
        }
        return hydrateCopy(target, source);
    }

    public static <T, R> void mergeProviderCollection(List<T> participants, List<R> reply, List<String> paths,
                                                boolean existingOnly, java.util.function.Supplier<T> create,
                                                java.util.function.BiConsumer<R, T> copy) {
        var index = new java.util.LinkedHashMap<List<Object>, T>();
        for (T participant : participants) {
            if (index.putIfAbsent(providerKey(participant, paths), participant) != null)
                throw new IllegalStateException("LOCAL_COLLECTION_IDENTITY_DUPLICATE");
        }
        var returned = new java.util.HashSet<List<Object>>();
        var output = new ArrayList<T>();
        for (R row : reply) {
            var key = providerKey(row, paths);
            if (!returned.add(key)) throw new IllegalStateException("LOCAL_PROVIDER_COLLECTION_IDENTITY_DUPLICATE");
            T target = index.get(key);
            if (target == null) {
                if (existingOnly) continue;
                target = create.get();
            }
            copy.accept(row, target);
            output.add(target);
        }
        if (!existingOnly) {
            boolean changed = participants.size() != output.size();
            for (int position = 0; !changed && position < participants.size(); position++)
                changed = participants.get(position) != output.get(position);
            if (changed) {
                participants.clear();
                participants.addAll(output);
            }
        }
    }

    private static List<Object> providerKey(Object participant, List<String> paths) {
        var bean = new BeanWrapperImpl(participant);
        return paths.stream().map(path -> bean.isReadableProperty(path) ? bean.getPropertyValue(path) : null).toList();
    }

    public static void copyBoundFact(com.fasterxml.jackson.databind.ObjectMapper json, Object source, Object target, String fact) {
        copyBoundFact(json, source, target, fact, fact);
    }

    /** As above, reading the source's {@code origin} fact: a played role may name a fact differently from its player. */
    public static void copyBoundFact(com.fasterxml.jackson.databind.ObjectMapper json, Object source, Object target,
                                     String fact, String origin) {
        var from = new BeanWrapperImpl(source);
        var to = new BeanWrapperImpl(target);
        var type = to.getPropertyTypeDescriptor(fact);
        var javaType = json.getTypeFactory().constructType(type.getResolvableType().getType());
        Object value = json.convertValue(from.getPropertyValue(origin), javaType);
        to.setPropertyValue(fact, hydrateCopy(to.getPropertyValue(fact), value));
    }

    @SuppressWarnings("unchecked")
    public static <T> T hydrateCopy(T target, T source) {
        return (T) copy(target, source, new IdentityHashMap<>());
    }

    private static Object copy(Object target, Object source, IdentityHashMap<Object, Object> copies) {
        if (source == null || source == target || source instanceof Enum<?> || source instanceof OpenEnum) return source;
        Object seen = copies.get(source);
        if (seen != null) return seen;
        if (source instanceof List<?> list) return copyList(target, list, copies);
        if (source instanceof Copyable model) return model.sppCopyInto(target, copies);
        if (source instanceof Object[] array) {
            Object[] values = array.clone();
            copies.put(source, values);
            for (int index = 0; index < values.length; index++) values[index] = copy(null, values[index], copies);
            return values;
        }
        Class<?> type = source.getClass();
        if (type.isArray()) {
            Object values = primitiveCopy(source);
            copies.put(source, values);
            return values;
        }
        if (type.getName().startsWith("java.")) return source;
        throw new IllegalStateException("no generated copy for " + type.getName());
    }

    private static Object primitiveCopy(Object array) {
        return switch (array) {
            case int[] values -> values.clone();
            case long[] values -> values.clone();
            case double[] values -> values.clone();
            case boolean[] values -> values.clone();
            case byte[] values -> values.clone();
            case char[] values -> values.clone();
            case short[] values -> values.clone();
            case float[] values -> values.clone();
            default -> throw new IllegalStateException("not an array: " + array.getClass().getName());
        };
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
