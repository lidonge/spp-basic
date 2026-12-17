package com.servpp.lang.models.app;

import com.servpp.lang.models.*;
import java.util.*;

/** Physical owners of an APP predicate, resolved after reference and storage ownership binding. */
public record RepositoryQueryPath(List<Step> steps, String field) {
    /** A declared foreign key, mapped performer key facts, or an APP performer slot. */
    public record Step(String domain, AppTable table, String association, List<String> mappedKeys, String slot) { }

    public static RepositoryQueryPath resolve(SppDomain domain, AppTable table, String path) {
        var steps = new ArrayList<Step>();
        var parts = path.split("\\.");
        for (int i = 0; i < parts.length - 1; i++) {
            String member = parts[i];
            var field = table.getEntity().getField(member);
            if (field == null || field.isSnapshotStorageFact() || field.getArrayDimension() != 0
                    || !(field.getType() instanceof SppClass type)
                    || table.getForeignKeys().stream().noneMatch(foreign -> foreign.getKeys().size() == 1
                        && member.equals(foreign.getKeys().getFirst().getObjectPath())
                        && type.getName().equals(foreign.getDeclaredForeignReferenceName())))
                throw new IllegalArgumentException("Expected an APP foreign key for " + table.getName() + "." + member);
            table = target(domain, type);
            domain = owner(domain, type);
            steps.add(new Step(domain.getName(), table, member, List.of(), null));
        }

        String name = parts[parts.length - 1];
        var seen = new HashSet<AppTable>();
        while (true) {
            var role = table.getEntity();
            var field = role.getField(name);
            if (field == null || field.getArrayDimension() != 0 || !seen.add(table))
                throw new IllegalArgumentException("Unresolved or cyclic query path " + path);
            if (field.isStoredHere()) return new RepositoryQueryPath(List.copyOf(steps), name);
            var matches = new ArrayList<Source>();
            for (var unit : domain.getMapsOfClass().values()) {
                if (!(unit instanceof SppRoleMapper mapper) || mapper.getRole() != role
                        || mapper.isFollower() || mapper.getEntities() == null || mapper.hasExpression(name)) continue;
                for (var actor : mapper.getEntities()) {
                    var source = mapped(mapper, actor, name);
                    if (source != null && source.getType().getName().equals(field.getType().getName()))
                        matches.add(new Source(mapper, actor, source));
                }
            }
            if (matches.size() != 1)
                throw new IllegalArgumentException("Expected one performer for " + role.getName() + "." + name);
            var source = matches.getFirst();
            var actor = source.actor();
            var next = target(domain, actor);
            var keys = new ArrayList<String>();
            String slot = null;
            if (next.isIndependentIdentity()) {
                var links = domain.roleStoragePerformers(role).stream()
                        .filter(link -> link.type().getName().equals(actor.getName())).toList();
                if (links.size() != 1 || !table.isIndependentIdentity() && table.getPerformerTable() == null)
                    throw new IllegalArgumentException("Missing unambiguous APP performer link for " + path);
                slot = links.getFirst().slot();
            } else {
                for (var key : next.getPrimaryKeys()) {
                    var fields = role.getSppFieldList().stream().filter(SppField::isStoredHere)
                            .filter(candidate -> {
                                var from = mapped(source.mapper(), actor, candidate.getName());
                                return from != null && from.getName().equals(key.getObjectPath());
                            }).toList();
                    if (fields.size() != 1)
                        throw new IllegalArgumentException("Missing mapped performer key " + key.getQualifiedName());
                    keys.add(fields.getFirst().getName());
                }
                if (keys.isEmpty()) throw new IllegalArgumentException("No performer primary key for " + path);
            }
            domain = owner(domain, actor);
            table = next;
            steps.add(new Step(domain.getName(), table, null, List.copyOf(keys), slot));
            name = source.field().getName();
        }
    }

    private record Source(SppRoleMapper mapper, SppClass actor, SppField field) { }

    private static SppField mapped(SppRoleMapper mapper, SppClass actor, String name) {
        if (mapper.hasExpression(name)) return null;
        if (mapper.getField(name) instanceof SppRoleField renamed) return actor.getField(renamed.getEntityName());
        return mapper.isMapSame() || mapper.isTakeAll() ? actor.getField(name) : null;
    }

    private static AppTable target(SppDomain domain, SppClass type) {
        var table = domain.resolveAppTable(type.getName());
        if (table == null || table.getPrimaryKeys().isEmpty() && !table.isIndependentIdentity())
            throw new IllegalArgumentException("No keyed APP table for " + type.getName());
        return table;
    }

    private static SppDomain owner(SppDomain domain, SppClass type) {
        return type.getReferenceSource() == null ? domain
                : domain.getProject().getDomain(type.getReferenceSource().split("\\.")[0]);
    }
}
