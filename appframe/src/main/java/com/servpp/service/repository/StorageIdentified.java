package com.servpp.service.repository;

/**
 * A generated model carries the storage identity of the row it was read from or written to (the APP-only identity of
 * its own business type), so generated code reads it with a typed call. The repository keeps it in step with the
 * participant's baseline ({@link RepositoryParticipantSnapshots}).
 */
public interface StorageIdentified {
    /** Marks a model whose baseline holds more than one identity of its own type. */
    String AMBIGUOUS = new String("$sppAmbiguousIdentity");

    /** The storage identity of the model's own type, or null when it has none. */
    String sppStorageIdentity();

    void sppStorageIdentity(String identity);

    /** The value the generated accessor returns: the identity, null, or a rejection when the identity is ambiguous. */
    @SuppressWarnings("StringEquality")
    static String checked(String identity) {
        if (identity == AMBIGUOUS) throw new IllegalStateException("PERSISTENCE_QUERY_IDENTITY_AMBIGUOUS");
        return identity;
    }
}
