package com.servpp.service.runtime;

import java.util.*;

/**
 * The single-performer materialization of a reverse take call (the bound performer of one view type). Take selection,
 * full materialization and the bind walk are generated: {@code RoleMapping.active/materialize/bind} and the typed walk
 * of each service.
 */
public final class MaterializedRolePerformers {
    private MaterializedRolePerformers() { }

    public static Map<String, Object> materialize(com.servpp.service.ngr.RoleMapping<?> mapper, Class<?> performerType, Object role) {
        String roleType = mapper.roleType().getSimpleName();
        Object entity = null;
        for (Object actor : RoleIdentityContext.performers(role, roleType).orElse(List.of()))
            if (performerType.isInstance(actor)) { entity = actor; break; }
        if (entity == null) {
            Object[] found = {null};
            com.servpp.service.ngr.ModelFacts.each(role, (name, value) -> { if (found[0] == null && performerType.isInstance(value)) found[0] = value; });
            entity = found[0];
        }
        if (entity == null) entity = mapper.newPerformer(performerType);
        Map<String, Object> entities = new LinkedHashMap<>();
        entities.put(performerType.getSimpleName(), entity);
        @SuppressWarnings("unchecked") var typed = (com.servpp.service.ngr.RoleMapping<Object>) mapper;
        typed.roleToEntity(role, entities);
        RoleIdentityContext.attachPerformers(role, roleType, entities.values().toArray());
        return entities;
    }
}
