package com.servpp.service.repository;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.sql.DataSource;
import com.servpp.service.ngr.LocalTx;

/**
 * Per-request data functions the generated repository writes call (NGR S3). The write of every APP persistence rule
 * (operation, key paths, version check, projection, blank keys) is emitted as typed code in the generated service;
 * these helpers only turn values into identities and check arguments. Nothing here reads a rule or the catalog.
 */
public final class RepositoryWrites {
    private RepositoryWrites() { }

    /** A seed write of one insert rule (spptest fixtures): the stored type, its model class and the generated write. */
    public record Seed(String type, Class<?> model, List<String> keys, java.util.function.BiConsumer<ObjectRepository, Object> write) { }

    /** Generated insert services hand their seed writes to the spptest runner. */
    public interface SeedProvider {
        List<Seed> repositorySeeds();
    }

    /** The bound repository of a generated update, inside a write transaction. */
    public static ObjectRepository open(Supplier<ObjectRepository> supplier) {
        if (supplier == null) throw new IllegalStateException("PERSISTENCE_REPOSITORY_NOT_BOUND");
        ObjectRepository repository = supplier.get();
        if (repository == null) throw new IllegalStateException("PERSISTENCE_REPOSITORY_NOT_BOUND");
        repository.verifyWriteTransaction();
        return repository;
    }

    /** The bound repository of a generated update on the caller's transaction (no connection: a non-JDBC repository). */
    public static ObjectRepository open(Supplier<ObjectRepository> supplier, LocalTx tx) {
        if (tx == null || tx.connection() == null) return open(supplier);
        if (supplier == null || supplier.get() == null) throw new IllegalStateException("PERSISTENCE_REPOSITORY_NOT_BOUND");
        ObjectRepository repository = supplier.get().on(tx.connection());
        repository.verifyWriteTransaction();
        return repository;
    }

    /**
     * Runs a generated update body on the transaction already open on its repository's data source (the body checks
     * the declared write transaction as before). Until scenarios pass their own LocalTx, the atomic entry joins it here.
     */
    public static void joined(Supplier<ObjectRepository> supplier, Consumer<LocalTx> body) {
        ObjectRepository repository = open(supplier);
        try (LocalTx tx = repository.transactionResourceIdentity() instanceof DataSource dataSource
                ? LocalTx.begin(dataSource) : LocalTx.detached()) {
            body.accept(tx);
            tx.commit();
        } catch (SQLException failure) {
            throw new IllegalStateException("PERSISTENCE_TRANSACTION_FAILED", failure);
        }
    }

    public static <T> T target(T value) {
        if (value == null) throw new IllegalStateException("PERSISTENCE_MISSING_TARGET");
        return value;
    }

    /** The members of a participant argument: a collection or array element by element, else the value itself. */
    public static List<Object> members(Object value) {
        List<Object> members = new ArrayList<>();
        if (value instanceof Collection<?> collection) members.addAll(collection);
        else if (value != null && value.getClass().isArray())
            for (int i = 0; i < java.lang.reflect.Array.getLength(value); i++) members.add(java.lang.reflect.Array.get(value, i));
        else if (value != null) members.add(value);
        return members;
    }

    /** One key part of an object id: the canonical blank form, a plain number, or the text. */
    public static String key(Object value, BlankKey blank) {
        if (blank != null && blank.matches(value)) return blank.canonical();
        if (value == null) throw new IllegalStateException("PERSISTENCE_MISSING_KEY");
        String key = value instanceof Number ? new BigDecimal(value.toString()).stripTrailingZeros().toPlainString() : value.toString();
        if (key.isBlank()) throw new IllegalStateException("PERSISTENCE_MISSING_KEY");
        return key;
    }

    /** The object id of key parts in key order: the part itself, or the composite encoding. */
    public static String id(String... keys) {
        return keys.length == 1 ? keys[0] : CompositeObjectId.encode(List.of(keys));
    }

    /** The private storage identity of a participant that was read (or written) before. */
    public static String storageIdentity(Object participant, String type) {
        if (participant == null) return null;
        return RepositoryParticipantSnapshots.objectIdentity(participant, type)
                .orElseThrow(() -> new IllegalStateException("PERSISTENCE_READ_IDENTITY_REQUIRED"));
    }

    /** The one performer of {@code role} (stored as {@code type}) whose class is {@code performer}. */
    public static Object performer(Object role, String type, String performer) {
        var performers = com.servpp.service.runtime.RoleIdentityContext.performers(role, type)
                .orElseThrow(() -> new IllegalStateException("PERSISTENCE_PERFORMER_IDENTITY_REQUIRED"));
        var matches = performers.stream().filter(actor -> actor.getClass().getSimpleName().equals(performer)).toList();
        if (matches.size() != 1) throw new IllegalStateException("PERSISTENCE_PERFORMER_IDENTITY_AMBIGUOUS");
        return matches.get(0);
    }

    public static void sameIdentity(String expected, String id) {
        if (expected != null && !expected.equals(id)) throw new IllegalStateException("PERSISTENCE_IDENTITY_CHANGED");
    }

    /** The advanced value of an explicit APP version: the expected version plus one. */
    public static BigDecimal nextVersion(Object expected) {
        if (!(expected instanceof Number)) throw new IllegalStateException("PERSISTENCE_VERSION_REQUIRED");
        return new BigDecimal(expected.toString()).add(BigDecimal.ONE);
    }

    public static <T> T versionTarget(T owner) {
        if (owner == null) throw new IllegalStateException("PERSISTENCE_VERSION_TARGET_REQUIRED");
        return owner;
    }

    /** Duplicate member identities of a versioned collection write. */
    public static void distinct(java.util.Set<String> seen, String identity) {
        if (!seen.add(identity)) throw new IllegalStateException("PERSISTENCE_COLLECTION_IDENTITY_DUPLICATED");
    }

    /** The baseline entry of a member of a versioned collection write. */
    public static Object[] baseline(java.util.Map<Object, Object[]> baselines, Object member) {
        Object[] baseline = baselines.get(member);
        if (baseline == null) throw new IllegalStateException("PERSISTENCE_COLLECTION_MEMBER_CHANGED");
        return baseline;
    }
}
