package com.servpp.service.runtime;

import com.servpp.service.repository.ObjectPropertyAccess;
import com.servpp.service.repository.RepositoryParticipantSnapshots;
import com.servpp.service.repository.TransactionQueryReads;
import com.servpp.service.transaction.QuantumInvocationBounds;
import java.util.*;

/** Generated take adapters bridge domain parameter roles while retaining entry instances. */
public final class RoleBoundArguments {
    public record Adapter(Class<?> viewType, com.servpp.service.ngr.RoleMapping<?> mapper, String performer, String[] facts, String[] identities, boolean existing, boolean performerView) {
        public Adapter(Class<?> viewType, com.servpp.service.ngr.RoleMapping<?> mapper, String performer, String[] facts, String[] identities, boolean existing) {
            this(viewType, mapper, performer, facts, identities, existing, false);
        }
    }
    private RoleBoundArguments() { }
    public static void invoke(String service, Object[] participants, Class<?>[] participantTypes, Adapter[] adapters, boolean query) {
        invoke(null, service, participants, participantTypes, adapters, query);
    }
    /** As above; a delegate on a LocalTx ({@code tx} not null) runs the provider's {@code $body} on the same tx. */
    public static void invoke(com.servpp.service.ngr.LocalTx tx, String service, Object[] participants, Class<?>[] participantTypes, Adapter[] adapters, boolean query) {
        Object[] views = new Object[participants.length];
        for (int i = 0; i < views.length; i++) views[i] = views(participants[i], adapters[i]);
        String[][] facts = Arrays.stream(adapters).map(Adapter::facts).toArray(String[][]::new);
        String[][] identities = Arrays.stream(adapters).map(Adapter::identities).toArray(String[][]::new);
        boolean[] existing = new boolean[adapters.length];
        Class<?>[] types = Arrays.stream(adapters).map(Adapter::viewType).toArray(Class<?>[]::new);
        for (int i = 0; i < existing.length; i++) existing[i] = adapters[i].existing();
        var bounds = QuantumInvocationBounds.project(participants, views);
        TransactionQueryReads.project(participants, views, () -> QuantumInvocationBounds.execute(bounds,
                () -> LocalDomainServices.invoke(tx, service, views, types, facts, identities, existing, query)));
        for (int i = 0; i < views.length; i++) if (adapters[i].mapper() != null)
            merge(participants[i], views[i], participantTypes[i], adapters[i], query);
    }
    private static Object views(Object participant, Adapter adapter) {
        if (adapter.mapper() == null) return participant;
        if (participant instanceof List<?> collection) {
            List<Object> result = new ArrayList<>();
            for (Object item : collection) result.add(view(item, adapter));
            return result;
        }
        return view(participant, adapter);
    }
    private static Object identityView(Object participant, Adapter adapter) {
        Object value = adapter.mapper().newRole();
        mapping(adapter, true, value, participant);
        return value;
    }
    private static Object view(Object participant, Adapter adapter) {
        if (participant == null) throw new IllegalStateException("ROLE_PARTICIPANT_REQUIRED");
        if (adapter.performerView()) return RolePerformerArguments.performer(participant, adapter);
        Object view = LocalDomainServices.roleView(participant, adapter.viewType(), adapter.mapper()::newRole);
        mapping(adapter, true, view, participant);
        RepositoryParticipantSnapshots.transfer(participant, view);
        return view;
    }
    @SuppressWarnings("unchecked")
    private static void merge(Object target, Object source, Class<?> participantType, Adapter adapter, boolean query) {
        if (adapter.performerView()) {
            if (target instanceof List<?> originals && source instanceof List<?> values) {
                if (originals.size() != values.size()) throw new IllegalStateException("PERFORMER_COLLECTION_CARDINALITY_CHANGED");
                for (int i = 0; i < originals.size(); i++) RolePerformerArguments.merge(originals.get(i), values.get(i), adapter, query);
            } else RolePerformerArguments.merge(target, source, adapter, query);
            return;
        }
        if (target instanceof List<?> originals && source instanceof List<?> values) {
            var byKey = new LinkedHashMap<List<Object>,Object>();
            for (Object original : originals) {
                if (byKey.putIfAbsent(key(identityView(original,adapter),adapter.identities()), original) != null)
                    throw new IllegalStateException("ROLE_COLLECTION_IDENTITY_DUPLICATE");
            }
            List<Object> hydrated = new ArrayList<>();
            for (Object value : values) {
                Object original = byKey.get(key(value, adapter.identities()));
                if (original == null) {
                    if (adapter.existing()) continue;
                    original = adapter.mapper().newPerformer(participantType);
                }
                merge(original,value,participantType,adapter,query);
                hydrated.add(original);
            }
            if (!adapter.existing()) { var mutable = (List<Object>) originals; mutable.clear(); mutable.addAll(hydrated); }
            if (query) ParticipantIdentity.confirm(target, ParticipantIdentity.isIdentified(source));
            return;
        }
        mapping(adapter, false, source, target);
        if (query) RepositoryParticipantSnapshots.adoptRoleRead(source, target, ignored -> participantType.isInstance(ignored)
                ? ignored : com.servpp.service.runtime.ParticipantCopies.copy(target));
        if (query) ParticipantIdentity.confirm(target, ParticipantIdentity.isIdentified(source));
    }
    private static List<Object> key(Object view, String[] paths) { return Arrays.stream(paths).map(path -> ObjectPropertyAccess.read(view,path)).toList(); }
    @SuppressWarnings("unchecked")
    private static void mapping(Adapter adapter, boolean toRole, Object role, Object participant) {
        Map<String,Object> performers = new LinkedHashMap<>(); performers.put(adapter.performer(),participant);
        var mapper = (com.servpp.service.ngr.RoleMapping<Object>) adapter.mapper();
        if (toRole) mapper.entityToRole(performers,role);
        else mapper.roleToEntity(role,performers);
    }
}
