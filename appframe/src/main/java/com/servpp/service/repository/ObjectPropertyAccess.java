package com.servpp.service.repository;


/** Property access for validated declarations, including deserialized snapshot facts. */
public final class ObjectPropertyAccess {
    private ObjectPropertyAccess() { }

    public static Object read(Object object, String path) {
        if ("@storageIdentity".equals(path)) return object == null ? null
                : RepositoryParticipantSnapshots.objectIdentity(object,object.getClass().getSimpleName())
                    .orElseThrow(() -> new IllegalStateException("PERSISTENCE_READ_IDENTITY_REQUIRED"));
        Object current = object;
        for (String name : path.split("\\.")) {
            if (current == null) { return null; }
            current = property(current, name);
        }
        return current;
    }

    private static Object property(Object object, String name) {
        if ("@storageIdentity".equals(name)) return RepositoryParticipantSnapshots.objectIdentity(object,object.getClass().getSimpleName())
                .orElseThrow(() -> new IllegalStateException("PERSISTENCE_READ_IDENTITY_REQUIRED"));
        // JSON snapshots use maps; an omitted nullable field has the same meaning as null.
        if (object instanceof java.util.Map<?, ?> facts) return facts.get(name);
        if (object instanceof com.servpp.service.ngr.SppModel model) {
            try { return model.sppGet(name); }
            catch (IllegalArgumentException undefined) {
                throw new IllegalStateException("Undefined repository property " + name + " on " + object.getClass().getName(), undefined);
            }
        }
        throw new IllegalStateException("Undefined repository property " + name + " on " + object.getClass().getName());
    }
}
