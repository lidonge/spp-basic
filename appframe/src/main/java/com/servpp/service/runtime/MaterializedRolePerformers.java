package com.servpp.service.runtime;

import java.lang.reflect.Array;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.util.*;

/** Generated take mappings construct/backfill entity facts inside atomic service execution. */
public final class MaterializedRolePerformers {
    public record Definition(Class<?> role, List<Class<?>> entities, Object mapper, List<String> snapshotFacts,
                             List<List<Class<?>>> alternatives) {
        public Definition(Class<?> role, List<Class<?>> entities, Object mapper) { this(role, entities, mapper, List.of()); }
        public Definition(Class<?> role, List<Class<?>> entities, Object mapper, List<String> snapshotFacts) {
            this(role, entities, mapper, snapshotFacts, List.of());
        }
        public Definition {
            entities = List.copyOf(entities); snapshotFacts = List.copyOf(snapshotFacts);
            alternatives = alternatives.isEmpty() ? List.of() : alternatives.stream().map(List::copyOf).toList();
        }
    }
    /** Only the selected take branch is materialized; common role members do not select a branch. */
    public static boolean isActive(Definition definition, Object role) {
        return isActive(definition,role,false);
    }
    public static boolean isQueryActive(Definition definition, Object role) { return isActive(definition,role,true); }
    private static boolean isActive(Definition definition, Object role, boolean requireSelection) {
        if (definition.alternatives().size() < 2) return true;
        Set<Class<?>> common = new HashSet<>(definition.alternatives().get(0));
        Set<Class<?>> possible = new HashSet<>();
        for (var branch : definition.alternatives()) { common.retainAll(branch); possible.addAll(branch); }
        Set<Class<?>> observed = new HashSet<>();
        var actors = actors(definition,role);
        for (Class<?> type : possible) if (!common.contains(type) && actors.stream().anyMatch(type::isInstance)) observed.add(type);
        var matching = definition.alternatives().stream().filter(branch -> {
            Set<Class<?>> distinct = new HashSet<>(branch); distinct.removeAll(common); return distinct.equals(observed);
        }).toList();
        if (matching.size() > 1) throw new IllegalStateException("ROLE_PERFORMER_VARIANT_AMBIGUOUS: " + definition.role().getSimpleName());
        if (matching.isEmpty() && !observed.isEmpty()) {
            // Several takes supplied together are joint: the observed performers must be a union of whole takes.
            Set<Class<?>> covered = new HashSet<>();
            for (var branch : definition.alternatives()) {
                Set<Class<?>> distinct = new HashSet<>(branch); distinct.removeAll(common);
                if (observed.containsAll(distinct)) covered.addAll(distinct);
            }
            if (covered.equals(observed)) {
                Set<Class<?>> own = new HashSet<>(definition.entities()); own.removeAll(common);
                return observed.containsAll(own);
            }
        }
        if (matching.isEmpty()) {
            if (observed.isEmpty() && !requireSelection) return false; // A primary-key query can load stored links before choosing a branch.
            throw new IllegalStateException("ROLE_PERFORMER_VARIANT_INVALID: " + definition.role().getSimpleName());
        }
        return new HashSet<>(matching.get(0)).equals(new HashSet<>(definition.entities()));
    }
    /** A role never found and never filled carries no facts: writing it back would blank the performers it shares with other roles. */
    private static boolean isBlankUnidentified(Object role) {
        if (ParticipantIdentity.isIdentified(role)) return false;
        try {
            for (var property : BeanProperties.of(role.getClass())) {
                var getter = property.getReadMethod(); if (getter == null) continue;
                Object value = getter.invoke(role);
                if (value != null && !(value instanceof Iterable<?> items && !items.iterator().hasNext())) return false;
            }
            return true;
        } catch (ReflectiveOperationException | java.beans.IntrospectionException failure) {
            throw new IllegalStateException("ROLE_ENTITY_MAPPING_FAILED",failure);
        }
    }
    private static List<Object> actors(Definition definition,Object role) {
        List<Object> result = new ArrayList<>(RoleIdentityContext.performers(role,definition.role().getSimpleName()).orElse(List.of()));
        try {
            for (var property : BeanProperties.of(role.getClass())) {
                var getter = property.getReadMethod(); if (getter == null) continue;
                Object value = getter.invoke(role); if (value != null) result.add(value);
            }
        } catch (ReflectiveOperationException | java.beans.IntrospectionException failure) {
            throw new IllegalStateException("ROLE_ENTITY_MAPPING_FAILED",failure);
        }
        return result;
    }
    private MaterializedRolePerformers() { }
    public static Map<String,Object> materialize(Definition definition, Object role) {
        if (!isActive(definition,role)) throw new IllegalStateException("ROLE_PERFORMER_VARIANT_REQUIRED: " + definition.role().getSimpleName());
        var previous = actors(definition,role);
        Map<String,Object> entities = new LinkedHashMap<>();
        try {
            for (Class<?> type : definition.entities()) {
                Object entity = previous.stream().filter(type::isInstance).findFirst().orElse(null);
                if (entity == null) {
                    var constructor = CONSTRUCTORS.get(type);
                    if (constructor == null) throw new NoSuchMethodException(type.getName() + ".<init>()");
                    entity = constructor.newInstance();
                }
                entities.put(type.getSimpleName(),entity);
            }
            roleToEntity(definition).invoke(definition.mapper(),role,entities);
            RoleIdentityContext.attachPerformers(role,definition.role().getSimpleName(),entities.values().toArray());
            return entities;
        } catch (ReflectiveOperationException failure) { throw new IllegalStateException("ROLE_ENTITY_MAPPING_FAILED",failure); }
    }
    /** Reflective lookups repeated on every materialization, resolved once per class. */
    private static final ClassValue<java.lang.reflect.Constructor<?>> CONSTRUCTORS = new ClassValue<>() {
        @Override protected java.lang.reflect.Constructor<?> computeValue(Class<?> type) {
            try { return type.getConstructor(); }
            catch (NoSuchMethodException absent) { return null; }
        }
    };
    private static final Map<List<Class<?>>, java.lang.reflect.Method> ROLE_TO_ENTITY = new java.util.concurrent.ConcurrentHashMap<>();
    private static java.lang.reflect.Method roleToEntity(Definition definition) throws NoSuchMethodException {
        var key = List.<Class<?>>of(definition.mapper().getClass(), definition.role());
        var method = ROLE_TO_ENTITY.get(key);
        if (method == null) {
            method = definition.mapper().getClass().getMethod("roleToEntity", definition.role(), Map.class);
            ROLE_TO_ENTITY.put(key, method);
        }
        return method;
    }
    /** The definitions of one service, with the role set and the per-type reachability verdicts resolved once instead of on every call. */
    public static final class Plan {
        private final List<Definition> definitions;
        private final List<Class<?>> roles;
        private final Map<Type,Boolean> reach=new java.util.concurrent.ConcurrentHashMap<>();
        private Plan(List<Definition> definitions) {
            this.definitions=List.copyOf(definitions);
            this.roles=this.definitions.stream().map(Definition::role).distinct().collect(java.util.stream.Collectors.toUnmodifiableList());
        }
        boolean reaches(Type type) {
            var known=reach.get(type);
            if(known==null) { known=MaterializedRolePerformers.reaches(type,roles,new HashSet<>()); reach.put(type,known); }
            return known;
        }
    }
    /** Built once per generated service (a static constant), then passed to {@link #bind(Plan, Object[])}. */
    public static Plan plan(List<Definition> definitions) { return new Plan(definitions); }
    public static void bind(List<Definition> definitions,Object[] roots) { bind(plan(definitions),roots); }
    public static void bind(Plan plan,Object[] roots) {
        Set<Object> visited=Collections.newSetFromMap(new IdentityHashMap<>());
        for(Object root:roots) walk(plan,root,visited);
    }
    private static final ClassValue<Boolean> LEAF = new ClassValue<>() {
        @Override protected Boolean computeValue(Class<?> type) {
            return type.getName().startsWith("java.") || Number.class.isAssignableFrom(type) || Enum.class.isAssignableFrom(type)
                    || WireMappedEnum.class.isAssignableFrom(type);
        }
    };
    private static void walk(Plan plan,Object value,Set<Object> visited) {
        if(value==null) return;
        if(value instanceof Iterable<?> items) {
            if(!visited.add(value)) return;
            Class<?> lastClass=null; boolean lastReaches=false;
            for(Object item:items) {
                if(item==null) continue;
                // consecutive elements of one class share the verdict: a collection of facts that hold no role costs no graph walk per element
                if(item.getClass()!=lastClass) { lastClass=item.getClass(); lastReaches=plan.reaches(lastClass); }
                if(lastReaches) walk(plan,item,visited);
            }
            return;
        }
        if(value.getClass().isArray()) {
            if(!visited.add(value) || !plan.reaches(value.getClass().getComponentType())) return;
            for(int i=0;i<Array.getLength(value);i++) walk(plan,Array.get(value,i),visited);
            return;
        }
        if(LEAF.get(value.getClass())) return;
        if(!visited.add(value)) return;
        try {
            for(Definition definition:plan.definitions) {
                if(!definition.role().isInstance(value)) continue;
                if (isActive(definition,value) && !isBlankUnidentified(value)) materialize(definition,value);
            }
            for(var read:BeanReads.of(value.getClass())) {
                // a property whose declared type cannot lead to a role (a table of plain facts) is not read, let alone walked
                if(plan.reaches(read.getter().getGenericReturnType())) walk(plan,read.access().get(value),visited);
            }
        } catch(ReflectiveOperationException | java.beans.IntrospectionException failure) {
            throw new IllegalStateException("ROLE_ENTITY_MAPPING_FAILED",failure);
        }
    }

    /** Conservative by declared types: Object, interfaces, raw and unbound types may hold anything and count as reaching. */
    private static boolean reaches(Type type,List<Class<?>> roles,Set<Class<?>> seen) {
        if(type instanceof Class<?> c) {
            if(c.isArray()) return reaches(c.getComponentType(),roles,seen);
            if(c.isPrimitive() || c.isEnum() || Number.class.isAssignableFrom(c) || WireMappedEnum.class.isAssignableFrom(c)) return false;
            if(c==Object.class || c.isInterface()) return true;
            if(c.getName().startsWith("java.")) return Iterable.class.isAssignableFrom(c);
            for(Class<?> role:roles) if(role.isAssignableFrom(c) || c.isAssignableFrom(role)) return true;
            if(!seen.add(c)) return false;
            try {
                for(var property:BeanProperties.of(c)) {
                    var getter=property.getReadMethod();
                    if(getter!=null && reaches(getter.getGenericReturnType(),roles,seen)) return true;
                }
            } catch(java.beans.IntrospectionException failure) { return true; }
            return false;
        }
        if(type instanceof ParameterizedType p) {
            Class<?> raw=(Class<?>) p.getRawType();
            if(Iterable.class.isAssignableFrom(raw) && raw.getName().startsWith("java.")) {
                for(Type argument:p.getActualTypeArguments()) if(reaches(argument,roles,seen)) return true;
                return false;
            }
            return reaches(raw,roles,seen);
        }
        if(type instanceof GenericArrayType g) return reaches(g.getGenericComponentType(),roles,seen);
        if(type instanceof WildcardType w) {
            for(Type bound:w.getUpperBounds()) if(reaches(bound,roles,seen)) return true;
            return false;
        }
        return true;
    }
}
