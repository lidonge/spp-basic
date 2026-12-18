package com.servpp.service.runtime;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/** Confirmation is execution metadata; it cannot be supplied as a participant JSON property. */
public final class ParticipantIdentity {
    private static final ThreadLocal<Map<Object, Boolean>> CURRENT = ThreadLocal.withInitial(ParticipantIdentity::newScope);
    private static Map<Object,Boolean> newScope() { return Collections.synchronizedMap(new IdentityHashMap<>()); }
    private ParticipantIdentity() { }
    static boolean hasConfirmations() { return !CURRENT.get().isEmpty(); }
    public static boolean isIdentified(Object participant) {
        return participant != null && Boolean.TRUE.equals(CURRENT.get().get(participant));
    }
    public static void confirm(Object participant, boolean identified) {
        if (participant == null) throw new IllegalStateException("PARTICIPANT_INSTANCE_REQUIRED");
        CURRENT.get().put(participant, identified);
    }
    public static void confirmFacts(Object participant) {
        walk(participant, null, (path,value) -> confirm(value,true), Collections.newSetFromMap(new IdentityHashMap<>(64)));
    }
    public static Map<String,Boolean> snapshot(Object root) {
        var scope = CURRENT.get();
        // nothing confirmed in this scope: the walk could record nothing
        if (scope.isEmpty()) return Map.of();
        var result = new LinkedHashMap<String,Boolean>();
        walk(root,null,(path,value) -> { Boolean state = scope.get(value); if(state!=null) result.put(Path.text(path),state); },
                Collections.newSetFromMap(new IdentityHashMap<>(64)));
        return Map.copyOf(result);
    }
    public static void restore(Object root, Map<String,Boolean> snapshot) {
        if(snapshot==null || snapshot.isEmpty()) return;
        walk(root,null,(path,value) -> { String key = Path.text(path); if(snapshot.containsKey(key)) confirm(value,snapshot.get(key)); },
                Collections.newSetFromMap(new IdentityHashMap<>(64)));
    }
    /** Parallel tasks share confirmation facts and query baselines, not a physical transaction context. */
    public static Runnable bind(Runnable action) {
        var shared = CURRENT.get();
        Runnable boundAction = GeneratedServiceEntry.bind(com.servpp.service.trace.ExecutionTrace.bind(action));
        return com.servpp.service.transaction.BusinessTraceContext.bind(com.servpp.service.transaction.ScenarioCommitEvidence.bind(LocalDomainServices.bindScope(com.servpp.service.repository.RepositoryParticipantSnapshots.bind(com.servpp.service.repository.ReadIdentityCache.bind(() -> { var previous=CURRENT.get(); CURRENT.set(shared); try { boundAction.run(); } finally { CURRENT.set(previous); } })))));
    }
    public static void execute(Runnable action) {
        var previous = CURRENT.get(); CURRENT.set(newScope());
        try { LocalDomainServices.executeScope(() -> com.servpp.service.repository.RepositoryParticipantSnapshots.execute(() -> com.servpp.service.repository.ReadIdentityCache.execute(action))); } finally { CURRENT.set(previous); }
    }
    /** A position in the walked graph; the text is built only when a visitor asks for it. */
    private static final class Path {
        private final Path parent; private final String name; private final int index; private String text;
        private Path(Path parent, String name, int index) { this.parent = parent; this.name = name; this.index = index; }
        static String text(Path path) { return path == null ? "" : path.text(); }
        private String text() {
            String known = text;
            if (known == null) {
                String base = parent == null ? "" : parent.text();
                known = name == null ? base + "[" + index + "]" : base.isEmpty() ? name : base + "." + name;
                text = known;
            }
            return known;
        }
    }
    /** Classes the walk never enters: JDK types, numbers and enums; decided once per class. */
    private static final ClassValue<Boolean> LEAF = new ClassValue<>() {
        @Override protected Boolean computeValue(Class<?> type) {
            // Containers carry confirmation of their own, including JDK lists.
            if (type.isArray() || Iterable.class.isAssignableFrom(type)) return false;
            return type.getName().startsWith("java.") || Number.class.isAssignableFrom(type) || Enum.class.isAssignableFrom(type)
                    || WireMappedEnum.class.isAssignableFrom(type);
        }
    };
    private static void walk(Object value,Path path,BiConsumer<Path,Object> visitor,Set<Object> visited) {
        if (value == null || LEAF.get(value.getClass()) || !visited.add(value)) return;
        if(value instanceof Iterable<?> values) {
            visitor.accept(path,value);
            int index=0; for(Object item:values) walk(item,new Path(path,null,index++),visitor,visited); return;
        }
        if(value.getClass().isArray()) {
            visitor.accept(path,value);
            int index=0; for(Object item:com.servpp.service.ngr.ModelFacts.arrayItems(value)) walk(item,new Path(path,null,index++),visitor,visited); return;
        }
        visitor.accept(path,value);
        if(value instanceof com.servpp.service.ngr.SppModel model)
            model.sppEach((name,fact) -> walk(fact,new Path(path,name,-1),visitor,visited));
    }
}
