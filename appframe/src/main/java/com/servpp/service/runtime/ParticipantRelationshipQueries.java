package com.servpp.service.runtime;

import java.util.*;

/** Stored participant associations are identities, completed through declared query services. */
public final class ParticipantRelationshipQueries {
    private record QueryScope(Set<List<Object>> active, Map<List<Object>,Object> completed) { }
    private static final ThreadLocal<QueryScope> ACTIVE = new ThreadLocal<>();
    private ParticipantRelationshipQueries() { }
    /** {@code tables}: the generated table of a business type (its typed key facts), or null. */
    public static void complete(Object root, AppDdlCatalog catalog,
                                java.util.function.Function<String, com.servpp.service.repository.TableOps> tables) {
        if (catalog == null || root == null) return;
        boolean owner = ACTIVE.get() == null;
        if (owner) ACTIVE.set(new QueryScope(new HashSet<>(),new HashMap<>()));
        try { visit(root,catalog,tables,true); }
        finally { if (owner) ACTIVE.remove(); }
    }
    private static void visit(Object value, AppDdlCatalog catalog,
                              java.util.function.Function<String, com.servpp.service.repository.TableOps> tables, boolean root) {
        if (value == null || value instanceof Number || value instanceof String || value instanceof Boolean
                || value instanceof Enum<?> || value instanceof WireMappedEnum || value.getClass().getName().startsWith("java.time.")) return;
        if (value instanceof Iterable<?> members) { for (Object item : members) visit(item,catalog,tables,false); return; }
        List<Object> completedKey = null;
        var table = catalog.tableForBusinessType(value.getClass().getSimpleName());
        if (table.isPresent() && !table.get().queryService().isBlank()) {
            var mapping = table.get(); List<Object> key = new ArrayList<>(); key.add(mapping.queryService());
            if (!mapping.platformPrimaryKeys().isEmpty()) key.add(com.servpp.service.repository.RepositoryParticipantSnapshots.objectIdentity(value,mapping.businessType()).orElse(null));
            if (!mapping.objectBackedPrimaryKeys().isEmpty()) {
                var stored = tables.apply(mapping.businessType());
                if (stored == null) throw new IllegalStateException("PERSISTENCE_TABLE_NOT_GENERATED: " + mapping.businessType());
                key.addAll(stored.keyFacts(value));
            }
            List<Object> viewKey = new ArrayList<>(key); viewKey.add(value.getClass());
            Object cached = ACTIVE.get().completed().get(viewKey);
            if (cached != null) { if (cached != value) ParticipantFacts.hydrate(value,cached); return; }
            if (!ACTIVE.get().active().add(key)) return;
            completedKey = viewKey;
            if (!root) {
                String[] facts = facts(value);
                LocalDomainServices.invoke(mapping.queryService(),new Object[]{value},new Class<?>[]{value.getClass()},
                        new String[][]{facts},new String[][]{new String[0]},new boolean[]{false},true);
                if (!ParticipantIdentity.isIdentified(value)) throw new IllegalStateException("PARTICIPANT_ASSOCIATION_NOT_FOUND: " + mapping.queryService());
            }
        }
        com.servpp.service.ngr.ModelFacts.each(value, (property, fact) -> {
            if (table.isEmpty() || !table.get().snapshotFacts().contains(property)) visit(fact,catalog,tables,false);
        });
        if (completedKey != null) {
            ACTIVE.get().completed().put(completedKey,value);
            ACTIVE.get().active().remove(completedKey.subList(0,completedKey.size()-1));
        }
    }
    private static String[] facts(Object value) {
        return com.servpp.service.ngr.ModelFacts.properties(value).clone();
    }
}
