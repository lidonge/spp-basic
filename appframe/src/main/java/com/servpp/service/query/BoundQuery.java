package com.servpp.service.query;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import com.servpp.service.ngr.SppModel;
import com.servpp.service.repository.ObjectPropertyAccess;
import com.servpp.service.repository.ObjectRepository;
import com.servpp.service.runtime.ParticipantFacts;
import com.servpp.service.runtime.ParticipantIdentity;

/**
 * One APP query binding of a generated query service (NGR): the provider executor is bound when the service is built,
 * and the generated body calls {@link #fill} with the declared result shape and row class before its own statements.
 * No proxy and no reflection: the result participant is read and written through the generated {@link SppModel}.
 */
public final class BoundQuery {
    private final QueryBinding binding;
    private final QueryExecutor executor;

    public BoundQuery(QueryBinding binding) {
        this.binding = binding;
        this.executor = QueryProviders.require(binding.provider()).bind(binding);
    }

    /** The service parameters by name, as the provider sees them. */
    public static Map<String, Object> parameters(List<String> names, Object[] args) {
        Map<String, Object> parameters = new LinkedHashMap<>();
        for (int i = 0; i < names.size() && i < args.length; i++) parameters.put(names.get(i), args[i]);
        return parameters;
    }

    /**
     * Fills the result: the participant {@code root} itself or its {@code member} path.
     *
     * @param collection the declared result is a participant collection
     * @param rowType    the declared participant class (the element class of a collection)
     */
    public void fill(Supplier<ObjectRepository> repository, Map<String, Object> parameters, Object root,
                     boolean collection, Class<?> rowType) {
        if (root == null) throw new IllegalStateException("PARTICIPANT_INSTANCE_REQUIRED");
        String member = binding.member();
        Object owner = root, target = root;
        String property = null;
        if (!member.isEmpty()) {
            int dot = member.lastIndexOf('.');
            if (dot >= 0) owner = ObjectPropertyAccess.read(root, member.substring(0, dot));
            if (owner == null) throw new IllegalStateException("QUERY_PARTICIPANT_OWNER_REQUIRED");
            property = member.substring(dot + 1);
            if (!(owner instanceof SppModel)) throw new IllegalStateException("QUERY_PARTICIPANT_TARGET_UNWRITABLE: " + property);
            target = ObjectPropertyAccess.read(owner, property);
        }
        if (property == null) collection = target instanceof List<?>;
        Class<?> type = collection ? rowType : target != null ? target.getClass() : rowType;
        List<?> rows = executor.execute(new QueryCall(parameters, type, !collection, repository == null ? null : repository.get()));
        if (collection) {
            @SuppressWarnings("unchecked") List<Object> list = target instanceof List<?> l ? (List<Object>) l : null;
            if (list == null) {
                list = new ArrayList<>();
                ((SppModel) owner).sppSet(property, list);
            }
            ParticipantFacts.hydrateCollection(list, rows);
            ParticipantIdentity.confirmFacts(list);
            ParticipantIdentity.confirm(owner, true);
            return;
        }
        if (rows.size() > 1) throw new IllegalStateException("QUERY_SCALAR_AMBIGUOUS: " + binding.methodName());
        Object row = rows.isEmpty() ? null : rows.getFirst();
        if (row != null && target == null) { ((SppModel) owner).sppSet(property, row); target = row; }
        else if (row != null) { ParticipantFacts.hydrate(target, row); ParticipantIdentity.confirmFacts(target); }
        if (target != null) ParticipantIdentity.confirm(target, row != null);
    }
}
