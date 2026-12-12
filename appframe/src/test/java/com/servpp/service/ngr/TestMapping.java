package com.servpp.service.ngr;

import java.util.Map;

/** Test-only role mapping base: constructs roles and performers by constructor; mapping methods default to no-ops. */
public abstract class TestMapping<R> implements RoleMapping<R> {
    private final Class<R> role;
    protected TestMapping(Class<R> role) { this.role = role; }
    @Override public Class<R> roleType() { return role; }
    @Override public R newRole() { return create(role); }
    @Override public Object newPerformer(Class<?> type) { return create(type); }
    @Override public void roleToEntity(R role, Map<String, Object> entities) { }
    @Override public void entityToRole(Map<String, Object> entities, R role) { }
    private static <T> T create(Class<T> type) {
        try { return type.getConstructor().newInstance(); } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }
}
