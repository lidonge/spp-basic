package com.servpp.service.ngr;

import java.util.Map;

/**
 * A generated take mapping between a role and its performer entities (NGR S4). The generator emits one class per
 * mapping implementing this interface; the runtime calls it directly and never looks its methods up by name.
 */
public interface RoleMapping<R> {
    Class<R> roleType();

    /** A new empty role instance. */
    R newRole();

    /** A new empty instance of one of the performer entity classes of this mapping. */
    Object newPerformer(Class<?> type);

    void roleToEntity(R role, Map<String, Object> entities);

    void entityToRole(Map<String, Object> entities, R role);

    /** Whether this take is the branch the role's observed performers select (alternatives expanded at generation). */
    boolean active(R role, boolean requireSelection);

    /** The performer entities of this take: the bound ones or new ones, written from the role facts and attached. */
    Map<String, Object> materialize(R role);

    /** The service bind step: materializes an active take unless the role was never found and never filled. */
    void bind(R role);
}
