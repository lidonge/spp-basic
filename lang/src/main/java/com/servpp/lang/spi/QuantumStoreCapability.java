package com.servpp.lang.spi;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.app.AppQuantumStoreAdapter;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;

/**
 * What the compiler needs to know about a PHY quantum store adapter supplied by a closed module (for example the TCC
 * settlement of spp-distributed). Open Basic knows {@code jdbcQuantum}, {@code tccObjectStore} and
 * {@code quantumService} itself; other adapter names are accepted only when a capability found through
 * {@link ServiceLoader} supports them. The APP/PHY language is unchanged: this only describes an implementation.
 */
public interface QuantumStoreCapability {
    /** Whether this capability describes the PHY quantum store adapter {@code adapterName}. */
    boolean supports(String adapterName);

    /**
     * The APP {@code quantum { system: ... }} under which several domains' stores of this adapter settle one
     * cross-domain transfer together (for example {@code TCC}); null when the adapter has no cross-domain mode.
     */
    default String quantumSystem() { return null; }

    /** Whether this store commits independently and needs SAGA compensation for managed transactions. */
    default boolean requiresSaga() { return false; }

    /**
     * The coordinator identity the stores of one cross-domain transfer must share (for example
     * {@code dtm|http://dtm:36789/api/dtmsvr}); null when the configuration does not name one.
     */
    default String coordinatorIdentity(Map<String, String> configuration) { return null; }

    /** Optional APP-selected group write strategy implemented by this adapter. */
    default boolean supportsWriteStrategy(String strategy) { return false; }

    /** Static checks of one domain's store when the environment selects {@link #quantumSystem()}. */
    default List<String> validateQuantumSystem(SppDomain domain, AppQuantumStoreAdapter store) { return List.of(); }

    /** Static checks of one quantum position {@code attributeId} of {@code owner} settled through this adapter. */
    default List<String> validatePosition(SppDomain owner, String attributeId) { return List.of(); }

    /** Whether the boundary settles through the store as one settlement-service command (like QService). */
    default boolean settlementService() { return true; }

    /** Readiness labels of the PHY quantum contract. */
    default String implementationStrategy() { return "CUSTOM_QUANTUM_STORE"; }

    default String accessMode() { return "CUSTOM_QUANTUM_ADAPTER"; }

    default String idempotencyMode() { return "FRAMEWORK_IDEMPOTENCY"; }

    default String reversalMode() { return "SERVICE_REVERSAL"; }

    /** The capability for {@code adapterName}, if a closed module on the classpath supplies one. */
    static Optional<QuantumStoreCapability> find(String adapterName) {
        if (adapterName == null) return Optional.empty();
        return all().stream().filter(capability -> capability.supports(adapterName)).findFirst();
    }

    /** Whether some capability implements the APP quantum system {@code system}. */
    static boolean implementsSystem(String system) {
        return system != null && all().stream().anyMatch(capability -> system.equals(capability.quantumSystem()));
    }

    private static List<QuantumStoreCapability> all() {
        List<QuantumStoreCapability> found = new ArrayList<>();
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) loader = QuantumStoreCapability.class.getClassLoader();
        for (var capability : ServiceLoader.load(QuantumStoreCapability.class, loader)) found.add(capability);
        if (found.isEmpty() && loader != QuantumStoreCapability.class.getClassLoader())
            for (var capability : ServiceLoader.load(QuantumStoreCapability.class, QuantumStoreCapability.class.getClassLoader()))
                found.add(capability);
        return found;
    }
}
