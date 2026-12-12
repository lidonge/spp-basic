package com.servpp.service.runtime;

import java.lang.reflect.Array;
import java.util.*;

/** Generated take mappings construct/backfill entity facts inside atomic service execution. */
public final class MaterializedRolePerformers {
    public record Definition(Class<?> role, List<Class<?>> entities, com.servpp.service.ngr.RoleMapping<?> mapper, List<String> snapshotFacts,
                             List<List<Class<?>>> alternatives) {
        public Definition(Class<?> role, List<Class<?>> entities, com.servpp.service.ngr.RoleMapping<?> mapper) { this(role, entities, mapper, List.of()); }
        public Definition(Class<?> role, List<Class<?>> entities, com.servpp.service.ngr.RoleMapping<?> mapper, List<String> snapshotFacts) {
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
        boolean[] blank = {true};
        com.servpp.service.ngr.ModelFacts.each(role, (name, value) -> {
            if (value != null && !(value instanceof Iterable<?> items && !items.iterator().hasNext())) blank[0] = false;
        });
        return blank[0];
    }
    private static List<Object> actors(Definition definition,Object role) {
        List<Object> result = new ArrayList<>(RoleIdentityContext.performers(role,definition.role().getSimpleName()).orElse(List.of()));
        com.servpp.service.ngr.ModelFacts.each(role, (name, value) -> { if (value != null) result.add(value); });
        return result;
    }
    private MaterializedRolePerformers() { }
    public static Map<String,Object> materialize(Definition definition, Object role) {
        if (!isActive(definition,role)) throw new IllegalStateException("ROLE_PERFORMER_VARIANT_REQUIRED: " + definition.role().getSimpleName());
        var previous = actors(definition,role);
        Map<String,Object> entities = new LinkedHashMap<>();
        for (Class<?> type : definition.entities()) {
            Object entity = previous.stream().filter(type::isInstance).findFirst().orElse(null);
            if (entity == null) entity = definition.mapper().newPerformer(type);
            entities.put(type.getSimpleName(),entity);
        }
        @SuppressWarnings("unchecked") var mapper = (com.servpp.service.ngr.RoleMapping<Object>) definition.mapper();
        mapper.roleToEntity(role,entities);
        RoleIdentityContext.attachPerformers(role,definition.role().getSimpleName(),entities.values().toArray());
        return entities;
    }
    public static void bind(List<Definition> definitions,Object[] roots) {
        Set<Object> visited=Collections.newSetFromMap(new IdentityHashMap<>());
        List<Class<?>> roles=definitions.stream().map(Definition::role).distinct().collect(java.util.stream.Collectors.toUnmodifiableList());
        for(Object root:roots) walk(definitions,roles,root,visited);
    }
    private static void walk(List<Definition> definitions,List<Class<?>> roles,Object value,Set<Object> visited) {
        if(value==null) return;
        if(value instanceof Iterable<?> items) {
            if(!visited.add(value)) return;
            for(Object item:items) if(item!=null) walk(definitions,roles,item,visited);
            return;
        }
        if(value.getClass().isArray()) {
            if(!visited.add(value)) return;
            for(int i=0;i<Array.getLength(value);i++) walk(definitions,roles,Array.get(value,i),visited);
            return;
        }
        if(!(value instanceof com.servpp.service.ngr.SppModel) || com.servpp.service.ngr.ModelFacts.leaf(value.getClass())) return;
        if(!visited.add(value)) return;
        for(Definition definition:definitions) {
            if(!definition.role().isInstance(value)) continue;
            if (isActive(definition,value) && !isBlankUnidentified(value)) materialize(definition,value);
        }
        com.servpp.service.ngr.ModelFacts.each(value,(name,fact) -> walk(definitions,roles,fact,visited));
    }
}
