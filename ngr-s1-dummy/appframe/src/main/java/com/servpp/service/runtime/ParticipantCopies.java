package com.servpp.service.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Deep value copies used by generated source-language participant operations. */
public final class ParticipantCopies {
    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();
    private ParticipantCopies() { }

    public static <T> T copy(T value) {
        return copy(value, true);
    }

    /** Value projections detach nested facts while leaving storage identity with their owning participant. */
    public static <T> T copyFacts(T value) {
        return copy(value, false);
    }

    @SuppressWarnings("unchecked")
    private static <T> T copy(T value, boolean metadata) {
        if (value == null) { return null; }
        // A plain Object is a stateless identity token used by custom executors, not a bean.
        if (value.getClass() == Object.class) { return value; }
        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>(list.size());
            for (Object item : list) { result.add(copy(item, metadata)); }
            return (T) result;
        }
        if (value instanceof Set<?> set) {
            Set<Object> result = new LinkedHashSet<>();
            for (Object item : set) { result.add(copy(item, metadata)); }
            return (T) result;
        }
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> result = new LinkedHashMap<>();
            map.forEach((key, item) -> result.put(copy(key, metadata), copy(item, metadata)));
            return (T) result;
        }
        if (value.getClass().isArray()) {
            int size = Array.getLength(value);
            Object result = Array.newInstance(value.getClass().getComponentType(), size);
            for (int i = 0; i < size; i++) { Array.set(result, i, copy(Array.get(value, i), metadata)); }
            return (T) result;
        }
        try {
            T result = null;
            if (FastBeanCopy.ENABLED) {
                result = (T) FastBeanCopy.copy(value);
                if (result != null && FastBeanCopy.VERIFY) {
                    T reference = (T) MAPPER.convertValue(value, value.getClass());
                    if (result.getClass() != reference.getClass()
                            || !MAPPER.valueToTree(result).equals(MAPPER.valueToTree(reference)))
                        throw new IllegalStateException("PARTICIPANT_FAST_COPY_DIFFERS " + value.getClass().getName());
                }
            }
            if (result == null) result = (T) MAPPER.convertValue(value, value.getClass());
            if (metadata) {
                ParticipantIdentity.restore(result, ParticipantIdentity.snapshot(value));
                copyMetadata(value,result,new java.util.IdentityHashMap<>(64));
            }
            return result;
        }
        catch (IllegalArgumentException failure) {
            throw new IllegalStateException("PARTICIPANT_COPY_FAILED", failure);
        }
    }
    private static final ClassValue<Boolean> JDK_OR_ENUM = new ClassValue<>() {
        @Override protected Boolean computeValue(Class<?> type) {
            return type.getName().startsWith("java.") || Enum.class.isAssignableFrom(type);
        }
    };
    private static void copyMetadata(Object source,Object target,Map<Object,Object> visited) {
        if (source == null || target == null || visited.containsKey(source)) return;
        visited.put(source,target);
        com.servpp.service.repository.RepositoryParticipantSnapshots.copyMetadata(source,target);
        PropertyChanges.copy(source,target);
        if (source instanceof List<?> inputs && target instanceof List<?> outputs) {
            for (int i=0;i<Math.min(inputs.size(),outputs.size());i++) copyMetadata(inputs.get(i),outputs.get(i),visited);
            return;
        }
        if (JDK_OR_ENUM.get(source.getClass())) return;
        try {
            for (var read : BeanReads.of(source.getClass()))
                copyMetadata(read.access().get(source),read.access().get(target),visited);
            String role = source.getClass().getSimpleName();
            var actors = RoleIdentityContext.performers(source,role);
            if (actors.isPresent()) {
                List<Object> copied = new ArrayList<>();
                for (Object actor : actors.get()) {
                    Object clone = visited.get(actor);
                    if (clone == null) { clone = MAPPER.convertValue(actor,actor.getClass()); copyMetadata(actor,clone,visited); }
                    copied.add(clone);
                }
                RoleIdentityContext.attachPerformers(target,role,copied.toArray());
            }
        } catch (ReflectiveOperationException | java.beans.IntrospectionException failure) {
            throw new IllegalStateException("PARTICIPANT_IDENTITY_COPY_FAILED",failure);
        }
    }

}
