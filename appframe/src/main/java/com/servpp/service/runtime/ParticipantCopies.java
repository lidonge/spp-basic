package com.servpp.service.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Deep value copies used by generated source-language participant operations. */
public final class ParticipantCopies {
    private ParticipantCopies() { }

    public static <T> T copy(T value) {
        return copy(value, true);
    }

    /**
     * The {@code .copy} of a value that can hold one participant twice (a collection, or a participant with participant
     * facts): one identity map for the whole copy, so an object referred to twice is copied once and a cycle stays the
     * same cycle, as on the other targets. Confirmation and tracked metadata travel as in {@link #copy}.
     */
    @SuppressWarnings("unchecked")
    public static <T> T copyShared(T value) {
        if (value == null || value.getClass() == Object.class) { return value; }
        T result = com.servpp.service.ngr.ModelFacts.copyShared(value);
        if (hasExecutionMetadata()) {
            if (value instanceof List<?> sources && result instanceof List<?> copies) {
                for (int i = 0; i < Math.min(sources.size(), copies.size()); i++) restoreIdentity(sources.get(i), copies.get(i));
            } else {
                restoreIdentity(value, result);
            }
            copyMetadata(value, result, new java.util.IdentityHashMap<>(64));
        }
        return result;
    }

    private static void restoreIdentity(Object source, Object copy) {
        if (source != null && copy != null) ParticipantIdentity.restore(copy, ParticipantIdentity.snapshot(source));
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
        if (value.getClass().isArray()) return (T) com.servpp.service.ngr.ModelFacts.copyArray(value, item -> copy(item, metadata));
        T result = com.servpp.service.ngr.ModelFacts.copy(value);
        if (metadata && hasExecutionMetadata()) {
            ParticipantIdentity.restore(result, ParticipantIdentity.snapshot(value));
            copyMetadata(value,result,new java.util.IdentityHashMap<>(64));
        }
        return result;
    }

    private static boolean hasExecutionMetadata() {
        // At the start of a scenario step there may be no private metadata to walk at all.
        return PropertyChanges.isAvailable() || ParticipantIdentity.hasConfirmations()
                || com.servpp.service.repository.RepositoryParticipantSnapshots.hasMetadata()
                || RoleIdentityContext.hasBindings();
    }
    private static final ClassValue<Boolean> JDK_OR_ENUM = new ClassValue<>() {
        @Override protected Boolean computeValue(Class<?> type) {
            return type.getName().startsWith("java.") || Enum.class.isAssignableFrom(type);
        }
    };
    private static void copyMetadata(Object source,Object target,Map<Object,Object> visited) {
        if (source == null || target == null) return;
        if (visited.putIfAbsent(source, target) != null) return;
        com.servpp.service.repository.RepositoryParticipantSnapshots.copyMetadata(source,target);
        PropertyChanges.copy(source,target);
        if (source instanceof List<?> inputs && target instanceof List<?> outputs) {
            for (int i=0;i<Math.min(inputs.size(),outputs.size());i++) copyMetadata(inputs.get(i),outputs.get(i),visited);
            return;
        }
        if (JDK_OR_ENUM.get(source.getClass())) return;
        if (source instanceof com.servpp.service.ngr.SppModel model)
            model.sppEach((name, fact) -> {
                if (fact != null) copyMetadata(fact, com.servpp.service.ngr.ModelFacts.get(target, name), visited);
            });
        String role = source.getClass().getSimpleName();
        var actors = RoleIdentityContext.performers(source,role);
        if (actors.isPresent()) {
            List<Object> copied = new ArrayList<>();
            for (Object actor : actors.get()) {
                Object clone = visited.get(actor);
                if (clone == null) { clone = com.servpp.service.ngr.ModelFacts.copy(actor); copyMetadata(actor,clone,visited); }
                copied.add(clone);
            }
            RoleIdentityContext.attachPerformers(target,role,copied.toArray());
        }
    }

}
