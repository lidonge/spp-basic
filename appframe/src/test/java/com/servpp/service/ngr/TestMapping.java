package com.servpp.service.ngr;

import com.servpp.service.runtime.ParticipantIdentity;
import com.servpp.service.runtime.RoleIdentityContext;
import java.util.*;

/**
 * Test-only role mapping base: constructs roles and performers by constructor; mapping methods default to no-ops.
 * Take selection and materialization follow the reference algorithm the generator expands into each generated mapper.
 */
public abstract class TestMapping<R> implements RoleMapping<R> {
    private final Class<R> role;
    private final List<Class<?>> entities;
    private final List<List<Class<?>>> alternatives;
    protected TestMapping(Class<R> role) { this(role, List.of(), List.of()); }
    protected TestMapping(Class<R> role, List<Class<?>> entities, List<List<Class<?>>> alternatives) {
        this.role = role; this.entities = List.copyOf(entities); this.alternatives = alternatives.stream().map(List::copyOf).toList();
    }
    public List<Class<?>> entities() { return entities; }
    @Override public Class<R> roleType() { return role; }
    @Override public R newRole() { return create(role); }
    @Override public Object newPerformer(Class<?> type) { return create(type); }
    @Override public void roleToEntity(R role, Map<String, Object> entities) { }
    @Override public void entityToRole(Map<String, Object> entities, R role) { }
    private static <T> T create(Class<T> type) {
        try { return type.getConstructor().newInstance(); } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }
    private List<Object> actors(Object value) {
        List<Object> result = new ArrayList<>(RoleIdentityContext.performers(value, role.getSimpleName()).orElse(List.of()));
        ModelFacts.each(value, (name, fact) -> { if (fact != null) result.add(fact); });
        return result;
    }
    @Override public boolean active(R value, boolean requireSelection) {
        if (alternatives.size() < 2) return true;
        Set<Class<?>> common = new HashSet<>(alternatives.get(0));
        Set<Class<?>> possible = new HashSet<>();
        for (var branch : alternatives) { common.retainAll(branch); possible.addAll(branch); }
        Set<Class<?>> observed = new HashSet<>();
        var actors = actors(value);
        for (Class<?> type : possible) if (!common.contains(type) && actors.stream().anyMatch(type::isInstance)) observed.add(type);
        var matching = alternatives.stream().filter(branch -> {
            Set<Class<?>> distinct = new HashSet<>(branch); distinct.removeAll(common); return distinct.equals(observed);
        }).toList();
        if (matching.size() > 1) throw new IllegalStateException("ROLE_PERFORMER_VARIANT_AMBIGUOUS: " + role.getSimpleName());
        if (matching.isEmpty() && !observed.isEmpty()) {
            Set<Class<?>> covered = new HashSet<>();
            for (var branch : alternatives) {
                Set<Class<?>> distinct = new HashSet<>(branch); distinct.removeAll(common);
                if (observed.containsAll(distinct)) covered.addAll(distinct);
            }
            if (covered.equals(observed)) {
                Set<Class<?>> own = new HashSet<>(entities); own.removeAll(common);
                return observed.containsAll(own);
            }
        }
        if (matching.isEmpty()) {
            if (observed.isEmpty() && !requireSelection) return false;
            throw new IllegalStateException("ROLE_PERFORMER_VARIANT_INVALID: " + role.getSimpleName());
        }
        return new HashSet<>(matching.get(0)).equals(new HashSet<>(entities));
    }
    @Override public Map<String, Object> materialize(R value) {
        if (!active(value, false)) throw new IllegalStateException("ROLE_PERFORMER_VARIANT_REQUIRED: " + role.getSimpleName());
        var previous = actors(value);
        Map<String, Object> result = new LinkedHashMap<>();
        for (Class<?> type : entities) {
            Object entity = previous.stream().filter(type::isInstance).findFirst().orElse(null);
            result.put(type.getSimpleName(), entity == null ? newPerformer(type) : entity);
        }
        roleToEntity(value, result);
        RoleIdentityContext.attachPerformers(value, role.getSimpleName(), result.values().toArray());
        return result;
    }
    @Override public void bind(R value) {
        if (!active(value, false)) return;
        if (!ParticipantIdentity.isIdentified(value)) {
            boolean[] blank = {true};
            ModelFacts.each(value, (name, fact) -> { if (fact != null && !(fact instanceof Iterable<?> items && !items.iterator().hasNext())) blank[0] = false; });
            if (blank[0]) return;
        }
        materialize(value);
    }
}
