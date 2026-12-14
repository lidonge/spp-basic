package com.servpp.generator.deploy;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;

/** Validates the APP deployment contract at generation time: a violated contract is a compile error, not a start-up failure. */
public final class DeploymentContracts {
    private DeploymentContracts() { }

    public static void validate(Properties applications, String prefix, Map<String, Properties> domains) {
        String environment = applications.getProperty(prefix + "environment");
        if (environment == null) return; // Historical catalogs have no environment contract.
        String selected = System.getProperty("spp.environment", environment);
        if (!selected.equals(environment)) throw new IllegalStateException("APP_DEPLOYMENT_ENVIRONMENT_MISMATCH");
        String mode = applications.getProperty(prefix + "transactionMode");
        String system = applications.getProperty(prefix + "quantumSystem");
        String quantumResource = applications.getProperty(prefix + "quantumResource");
        boolean crossDomainQuantum = usesCrossDomainQuantumTransfer(domains);
        boolean coordinatedStores = false;
        Set<String> localStores = new LinkedHashSet<>(), quantumStores = new LinkedHashSet<>(), coordinators = new LinkedHashSet<>();
        for (var domain : domains.entrySet()) {
            Properties physical = domain.getValue();
            for (String name : Set.of("environment", "transactionMode", "quantumSystem", "quantumResource")) {
                if (!Objects.equals(applications.getProperty(prefix + name), physical.getProperty("deployment." + name)))
                    throw new IllegalStateException("APP_DOMAIN_DEPLOYMENT_CONTRACT_MISMATCH: " + domain.getKey() + ":" + name);
            }
            if (Set.of("XA","SEATA_AT").contains(mode)) {
                String resource=applications.getProperty(prefix+"transactionResource");
                boolean found=false;
                for (String backend : list(physical,"backends")) {
                    String root="backend."+backend+".";
                    String binding=("XA".equals(mode)?"xa:":"at:");
                    Set<String> bindings=list(physical,root+"bindings");
                    String adapter = physical.getProperty(root+"adapter", "");
                    if ("XA".equals(mode) && Set.of("localJdbc", "local-jdbc").contains(adapter)) {
                        if (bindings.stream().anyMatch(name -> name.startsWith("xa:"))) {
                            localStores.add(identity(physical, root+"config."));
                            found |= bindings.contains(binding+resource) || bindings.contains(binding+"*");
                        }
                        continue;
                    }
                    if (!bindings.contains(binding+resource) && !bindings.contains(binding+"*")) continue;
                    if (!"seata".equals(physical.getProperty(root+"adapter")))
                        throw new IllegalStateException("DISTRIBUTED_TRANSACTION_SEATA_BACKEND_REQUIRED");
                    if ("XA".equals(mode) && !"XA".equals(value(physical,root+"config.datasourceProxyMode","")))
                        throw new IllegalStateException("XA_DATASOURCE_PROXY_REQUIRED");
                    String identity=value(physical,root+"config.transactionServiceGroup","");
                    if (identity.isBlank()) throw new IllegalStateException("TRANSACTION_COORDINATION_IDENTITY_REQUIRED");
                    coordinators.add(identity); found=true;
                }
                if (!found) throw new IllegalStateException("DISTRIBUTED_TRANSACTION_RESOURCE_REQUIRED: "+domain.getKey());
            }
            if (!"SAGA".equals(mode)) {
                for (String store : list(physical, "quantumStores")) {
                    String adapter = physical.getProperty("quantumStore." + store + ".adapter");
                    if (com.servpp.service.extension.QuantumStoreAdapterFactory.find(adapter)
                            .map(com.servpp.service.extension.QuantumStoreAdapterFactory::requiresSaga).orElse(false))
                        throw new IllegalStateException("APP_QUANTUM_STORE_REQUIRES_SAGA: " + adapter);
                }
            }
            if ("LOCAL".equals(mode)) {
                boolean backendFound = false;
                for (String backend : list(physical, "backends")) {
                    backendFound = true;
                    String root = "backend." + backend + ".";
                    if (!Set.of("localJdbc", "local-jdbc").contains(physical.getProperty(root + "adapter", "")))
                        throw new IllegalStateException("LOCAL_REQUIRES_LOCAL_JDBC_BACKEND: " + domain.getKey());
                    localStores.add(identity(physical, root + "config."));
                }
                if (!backendFound && !"false".equals(physical.getProperty("domain." + domain.getKey() + ".requiresLocalStorage")))
                    throw new IllegalStateException("LOCAL_PHYSICAL_BACKEND_REQUIRED: " + domain.getKey());
                for (String repository : list(physical, "repositories")) localStores.add(identity(physical, "repository." + repository + ".config."));
                for (String store : list(physical, "quantumStores")) {
                    String root = "quantumStore." + store + ".";
                    String jdbc = identity(physical, root + "config.");
                    localStores.add(jdbc);
                    if (crossDomainQuantum) {
                        if (!Set.of("jdbcQuantum", "jdbc-quantum").contains(physical.getProperty(root + "adapter", "")))
                            throw new IllegalStateException("LOCAL_REQUIRES_JDBC_QUANTUM_STORE: " + domain.getKey());
                        quantumStores.add(jdbc + "|" + value(physical, root + "config.valueTable", "") + "|"
                                + value(physical, root + "config.journalTable", "") + "|"
                                + value(physical, root + "config.decimalStorage", "decimal"));
                    }
                }
            }
            if ("UNIFIED_STORE".equals(system) && !list(physical, "quantumStores").isEmpty()) {
                String root = "quantumStore." + quantumResource + ".";
                if (!"jdbcQuantum".equals(physical.getProperty(root + "adapter")))
                    throw new IllegalStateException("UNIFIED_QUANTUM_STORE_ADAPTER_REQUIRED: " + domain.getKey());
                quantumStores.add(identity(physical, root + "config.") + "|"
                        + value(physical, root + "config.valueTable", "spp_quantum_value") + "|"
                        + value(physical, root + "config.journalTable", "spp_quantum_journal"));
            }
            if ("UNIFIED_SERVICE".equals(system) && !list(physical, "quantumStores").isEmpty()) {
                String root = "quantumStore." + quantumResource + ".";
                String adapter = physical.getProperty(root + "adapter");
                if ("quantumService".equals(adapter)) {
                    quantumStores.add(adapter + "|" + value(physical, root + "config.endpoint", "") + "|"
                            + value(physical, root + "config.namespace", "") + "|"
                            + value(physical, root + "config.serviceProtocol", ""));
                } else {
                    String identity = extensionCoordinatorIdentity(system, physical, root);
                    if (identity == null || identity.isBlank())
                        throw new IllegalStateException("UNIFIED_QUANTUM_SERVICE_ADAPTER_REQUIRED: " + domain.getKey());
                    quantumStores.add(adapter + "|" + identity);
                }
                continue;
            }
            String extensionIdentity = list(physical, "quantumStores").isEmpty() ? null
                    : extensionCoordinatorIdentity(system, physical, "quantumStore." + quantumResource + ".");
            if (extensionIdentity != null) {
                // A closed-module store (for example TCC on DTM): per-domain stores, the shared identity is the coordinator.
                coordinatedStores = true;
                quantumStores.add(extensionIdentity);
            } else if ("TCC".equals(system) && !list(physical, "quantumStores").isEmpty()) {
                String root = "quantumStore." + quantumResource + ".";
                if (!"tccObjectStore".equals(physical.getProperty(root + "adapter")))
                    throw new IllegalStateException("QUANTUM_TCC_STORE_REQUIRED: " + domain.getKey());
                for (String backend : list(physical, "backends"))
                    if ("seata".equals(physical.getProperty("backend." + backend + ".adapter")))
                        quantumStores.add(value(physical, "backend." + backend + ".config.transactionServiceGroup", ""));
            }
        }
        if ("LOCAL".equals(mode) && localStores.size() != 1)
            throw new IllegalStateException("LOCAL_REQUIRES_SHARED_DATABASE_SCHEMA_AND_RESOURCE");
        if ("XA".equals(mode) && !localStores.isEmpty()) {
            if (localStores.size()!=1 || !coordinators.isEmpty())
                throw new IllegalStateException("SPP_XA_MULTI_DATASOURCE: local XA requires one shared JDBC resource");
        } else if (Set.of("XA","SEATA_AT").contains(mode) && coordinators.size()!=1)
            throw new IllegalStateException("APP_TRANSACTION_COORDINATION_IDENTITY_MISMATCH");
        // Cross-domain transfers whose endpoints all resolve to the one QService (same endpoint, namespace and
        // protocol in every domain) are one ONE_PHASE command on a central store, not a distributed transfer.
        boolean oneQService = "UNIFIED_SERVICE".equals(system) && !"LOCAL".equals(mode) && quantumStores.size() == 1;
        // Per-domain closed-module stores with one coordinator: a distributed transfer, one branch per domain.
        boolean oneCoordinator = coordinatedStores && !"LOCAL".equals(mode) && quantumStores.size() == 1;
        if (crossDomainQuantum && !oneQService && !oneCoordinator && (!"LOCAL".equals(mode) || quantumStores.size() != 1))
            throw new IllegalStateException("distributed cross-domain quantum transfer not yet supported (APP TCC pending)");
        if (quantumStores.size() > 1) throw new IllegalStateException("APP_QUANTUM_SYSTEM_IDENTITY_MISMATCH");
    }

    /**
     * The coordinator identity of the quantum store at {@code root} when a closed module's
     * {@link com.servpp.service.extension.QuantumStoreAdapterFactory} implements it under the APP quantum
     * {@code system}; null otherwise.
     */
    public static String extensionCoordinatorIdentity(String system, Properties physical, String root) {
        if (system == null) return null;
        var capability = com.servpp.service.extension.QuantumStoreAdapterFactory.find(physical.getProperty(root + "adapter"))
                .filter(found -> system.equals(found.quantumSystem()));
        if (capability.isEmpty()) return null;
        Map<String, String> config = new java.util.LinkedHashMap<>();
        String prefix = root + "config.";
        for (String key : physical.stringPropertyNames())
            if (key.startsWith(prefix)) config.put(key.substring(prefix.length()),
                    physical.getProperty(key));
        String identity = capability.get().coordinatorIdentity(config);
        return identity == null ? "" : identity;
    }

    public static boolean usesCrossDomainQuantumTransfer(Map<String, Properties> domains) {
        return domains.entrySet().stream().anyMatch(domain -> Boolean.parseBoolean(
                domain.getValue().getProperty("domain." + domain.getKey() + ".crossDomainQuantumTransfer")));
    }

    private static String identity(Properties values, String prefix) {
        String url = value(values, prefix + "datasourceUrl", "");
        if (url.isBlank()) throw new IllegalStateException("APP_DATASOURCE_IDENTITY_REQUIRED");
        String user=value(values,prefix+"username",value(values,prefix+"user",""));
        String password=value(values,prefix+"password","");
        String credentials;
        try {
            credentials=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(
                    (user.length()+":"+user+password.length()+":"+password).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        return url + "|" + value(values, prefix + "schema", "<default>") + "|"
                + value(values, prefix + "driverClassName", "")+"|"+credentials;
    }
    private static String value(Properties values, String key, String defaultValue) {
        // Placeholders such as ${jdbc.url} are run-time PHY values: two domains agree when they name the same value text.
        return values.getProperty(key, defaultValue);
    }
    private static Set<String> list(Properties values, String key) {
        Set<String> result = new LinkedHashSet<>();
        for (String item : values.getProperty(key, "").split(",")) if (!item.isBlank()) result.add(item.trim());
        return result;
    }
}
