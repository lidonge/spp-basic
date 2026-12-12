package com.servpp.service.extension;

import com.servpp.service.quantum.settlement.QuantumDefinition;
import com.servpp.service.runtime.PhysicalRuntimeCatalog;
import com.servpp.service.transaction.QuantumAccessAdapter;
import com.servpp.service.transaction.QuantumFactLedger;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * Supplies the quantum store behind a PHY {@code quantumStore} adapter that open Basic does not implement: the remote
 * QService client ({@code quantumService}), TCC settlement and other closed stores. Basic itself implements the
 * same-process stores ({@code jdbcQuantum}, {@code tccObjectStore}). Factories are found through
 * {@link java.util.ServiceLoader}.
 */
public interface QuantumStoreAdapterFactory {
    /** Whether this factory implements the PHY quantum store adapter {@code adapterName}. */
    boolean supports(String adapterName);

    /**
     * The APP {@code quantum { system: ... }} under which several domains' stores of this adapter settle one
     * cross-domain transfer together (for example {@code TCC}); null when the adapter has no cross-domain mode.
     */
    default String quantumSystem() { return null; }

    /** Whether this store commits independently and needs SAGA compensation for managed transactions. */
    default boolean requiresSaga() { return false; }

    /** The coordinator identity the stores of one cross-domain transfer must share; null when not configured. */
    default String coordinatorIdentity(Map<String, String> configuration) { return null; }

    /** Extra validation errors for one store (Basic has already validated the generic store shape). */
    default List<String> validate(PhysicalRuntimeCatalog.QuantumStore store) { return List.of(); }

    /**
     * Builds the access adapter for {@link Context#store()}; empty leaves the runtime without a quantum adapter (for
     * example when the configuration is incomplete and readiness reports it).
     */
    Optional<QuantumAccessAdapter> install(Context context);

    /** Where repository reads find committed quantum facts when this factory's adapter is installed. */
    default Optional<QuantumFactLedger> factLedger(QuantumAccessAdapter installed) { return Optional.empty(); }

    /** The factory implementing {@code adapterName}, if a closed module supplies one. */
    static Optional<QuantumStoreAdapterFactory> find(String adapterName) {
        return DistributedExtensions.load(QuantumStoreAdapterFactory.class).stream()
                .filter(factory -> factory.supports(adapterName)).findFirst();
    }

    /** A single remote store with all definitions resolved by the generator. No host catalog or JDBC access. */
    record RemoteContext(PhysicalRuntimeCatalog.QuantumStore store, Map<String, QuantumDefinition> definitions,
                         long timeoutMillis, String reversalMode) implements Context {
        public RemoteContext {
            if (timeoutMillis <= 0) throw new IllegalArgumentException("QService timeoutMillis must be positive");
        }

        @Override public PhysicalRuntimeCatalog catalog() { throw new UnsupportedOperationException("No runtime catalog"); }
        @Override public DataSource dataSource(PhysicalRuntimeCatalog.QuantumStore target) {
            throw new UnsupportedOperationException("Remote store has no local JDBC source");
        }
        @Override public QuantumDefinition settlementDefinition(PhysicalRuntimeCatalog.QuantumDefinition definition) {
            return definitions.get(definition.attributeId());
        }
    }

    /** Pre-bound domain stores for one coordinated JDBC settlement provider. */
    record JdbcContext(List<PhysicalRuntimeCatalog.QuantumStore> stores, Map<String, DataSource> sources,
                       Map<String, QuantumDefinition> definitions, long timeoutMillis, String reversalMode) implements Context {
        public JdbcContext {
            stores = List.copyOf(stores);
            sources = Map.copyOf(sources);
            definitions = Map.copyOf(definitions);
            if (timeoutMillis <= 0) throw new IllegalArgumentException("Store timeoutMillis must be positive");
        }

        @Override public PhysicalRuntimeCatalog.QuantumStore store() { return stores.getFirst(); }
        @Override public PhysicalRuntimeCatalog catalog() {
            return new PhysicalRuntimeCatalog(List.of(), List.of(), List.of(), stores, "", false, List.of(), Map.of());
        }
        @Override public DataSource dataSource(PhysicalRuntimeCatalog.QuantumStore target) {
            return java.util.Objects.requireNonNull(sources.get(target.name()), target.name());
        }
        @Override public QuantumDefinition settlementDefinition(PhysicalRuntimeCatalog.QuantumDefinition definition) {
            return definitions.get(definition.attributeId());
        }
    }

    /** What the runtime offers a factory while it installs a store. */
    interface Context {
        PhysicalRuntimeCatalog catalog();

        /** The store selected for this application. */
        PhysicalRuntimeCatalog.QuantumStore store();

        /** The PHY store configuration with placeholders resolved. */
        default Map<String, String> configuration() { return store().configuration(); }

        /**
         * The settlement definitions of the store and of every sibling store the runtime nets into the same
         * command (for QService: same endpoint and namespace), keyed by attribute id.
         */
        Map<String, QuantumDefinition> definitions();

        /** The configured call timeout of the store. */
        long timeoutMillis();

        /** The PHY reversal mode of the store (for example {@code REVERSE}). */
        String reversalMode();

        /** The data source of a store that keeps its own database (TCC settlement), shared with its backend. */
        DataSource dataSource(PhysicalRuntimeCatalog.QuantumStore store);

        QuantumDefinition settlementDefinition(PhysicalRuntimeCatalog.QuantumDefinition definition);
    }
}
