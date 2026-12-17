package com.servpp.generator.deploy;

import com.servpp.lang.emit.native_.AppWiringEmit;
import com.servpp.lang.emit.native_.QuantumEmit;
import com.servpp.lang.emit.native_.RepoEmit;
import com.servpp.lang.models.SppService;
import com.servpp.service.extension.QuantumStoreAdapterFactory;
import com.servpp.service.quantum.settlement.QuantumDefinition;
import com.servpp.service.runtime.AppDdlCatalog;
import com.servpp.service.runtime.PhysicalRuntimeCatalog;
import com.servpp.service.runtime.PhysicalRuntimeCatalog.PhysicalBackend;
import com.servpp.service.runtime.PhysicalRuntimeCatalog.QuantumStore;
import com.servpp.service.idempotency.JdbcBusinessIdempotencyStore;
import com.servpp.service.transaction.JdbcSagaLogStore;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;
import static com.servpp.generator.deploy.JavaConstant.emit;

/** Compiles the in-process deployment alongside the generated application's production constructor. */
final class LocalWiringCompiler {
    private static final Set<String> LOCAL = Set.of("localJdbc", "local-jdbc");
    private static final Set<String> JOURNAL = Set.of("jdbcQuantum", "jdbc-quantum");
    private static final Set<String> TRANSACTIONS = Set.of("at", "xa", "tcc", "quantum", "saga");
    private final PhysicalRuntimeCatalog phy;
    private final AppDdlCatalog ddl;
    private final IdentityEmitter identities;
    private final boolean perDomainStores;
    private final boolean hasGenerationExtension;

    LocalWiringCompiler(Properties physical, Properties ddl, Properties roles) {
        this(physical, ddl, roles, false);
    }

    LocalWiringCompiler(Properties physical, Properties ddl, Properties roles, boolean perDomainStores) {
        this(physical, ddl, roles, perDomainStores, false);
    }

    LocalWiringCompiler(Properties physical, Properties ddl, Properties roles, boolean perDomainStores, boolean hasGenerationExtension) {
        this.perDomainStores = perDomainStores;
        this.hasGenerationExtension = hasGenerationExtension;
        phy = PhysicalRuntimeCatalog.fromProperties(physical);
        this.ddl = AppDdlCatalog.fromProperties(ddl);
        identities = new IdentityEmitter(this.ddl, roles);
    }

    String members(AppWiringEmit.JdbcSources sources, List<AppWiringEmit.DomainServices> domains, String basePackage) {
        var services = domains.stream().flatMap(domain -> domain.services().stream()).toList();
        var out = new StringBuilder();
        var body = new StringBuilder();
        var bypass = new LinkedHashSet<String>();
        for (var service : services) {
            if (service.hasLocalTxBody() && Boolean.parseBoolean(service.getPhysicalBindingRequiredLiteral())) {
                String mode = service.getTransactionModeName();
                String name = service.getDeploymentServiceName();
                String target = "SAGA".equals(mode) && !"ATOMIC_UPDATE".equals(service.getGeneratedServiceKindLiteral())
                        ? name : service.getTransactionResourceIdLiteral();
                checkLocal(phy, name, "LOCAL".equals(mode) ? "at" : mode.toLowerCase(Locale.ROOT), target);
            }
        }
        if (!phy.backends().isEmpty())
            out.append("    public record BackendBinding(String name, String adapter, String quantumStore, "
                    + "java.util.List<String> supportedTransactions, String idempotencyTable, String sagaLogTable) { }\n");
        int backendNumber = 0;
        for (var backend : phy.backends()) {
            var config = backend.configuration();
            if (!hasGenerationExtension && ("seata".equals(backend.adapterName())
                    || !"native".equalsIgnoreCase(config.getOrDefault("coordinator", "native"))
                    || "SEATA_SAGA".equalsIgnoreCase(config.get("sagaImplementation"))))
                throw new IllegalStateException("Physical backend " + backend.name() + " requires Enterprise (spp-distributed) at generation time");
            out.append("    public static final BackendBinding BACKEND_").append(backendNumber++).append(" = new BackendBinding(")
                    .append(emit(backend.name())).append(", ").append(emit(backend.adapterName())).append(", ")
                    .append(emit(backend.quantumStoreName())).append(", ").append(emit(transactions(backend))).append(", ")
                    .append(emit(config.getOrDefault("idempotencyTable", JdbcBusinessIdempotencyStore.DEFAULT_TABLE_NAME))).append(", ")
                    .append(emit(config.getOrDefault("sagaLogTable", JdbcSagaLogStore.DEFAULT_TABLE_NAME))).append(");\n");
        }
        var framework = phy.backends().stream().filter(b -> LOCAL.contains(b.adapterName())).findFirst()
                .or(() -> phy.backends().stream().filter(b -> "true".equalsIgnoreCase(b.configuration().get("frameworkStores"))).findFirst());
        framework.ifPresent(backend -> {
            var config = backend.configuration();
            if (!config.containsKey("datasourceUrl")) return;
            var source = "sources." + sources.add(backend.name(), config, true);
            var binding = "BACKEND_" + phy.backends().indexOf(backend);
            body.append("        physical.setIdempotencyStore(new com.servpp.service.idempotency.JdbcBusinessIdempotencyStore(")
                    .append(source).append(", ").append(binding).append(".idempotencyTable()));\n")
                    .append("        physical.setSagaLogStore(new com.servpp.service.transaction.JdbcSagaLogStore(")
                    .append(source).append(", ").append(binding).append(".sagaLogTable()));\n");
        });
        var attributes = new LinkedHashSet<String>();
        int number = 0;
        for (var store : phy.quantumStores()) {
            var config = store.configuration();
            String strategy = fixed(config, "implementationStrategy", JOURNAL.contains(store.adapterName()) ? "GLOBAL_QUANTUM_STORE"
                    : "quantumService".equals(store.adapterName()) ? "QUANTUM_SERVICE" : "CUSTOM_QUANTUM_STORE");
            String access = fixed(config, "accessMode", switch (strategy) {
                case "GLOBAL_QUANTUM_STORE" -> "GLOBAL_STORE_ADAPTER";
                case "QUANTUM_SERVICE" -> "QUANTUM_SERVICE_ADAPTER";
                default -> "CUSTOM_QUANTUM_ADAPTER";
            });
            String mode = fixed(config, "idempotencyMode",
                    "QUANTUM_SERVICE".equals(strategy) ? "SERVICE_IDEMPOTENCY" : "FRAMEWORK_IDEMPOTENCY");
            String reversal = fixed(config, "reversalMode", "NEGATIVE_DELTA");
            if (number == 0) out.append("    public record QuantumBinding(String store, String strategy, String access, String idempotency, String reversal) { }\n");
            out.append("    public static final QuantumBinding QUANTUM_").append(number++).append(" = new QuantumBinding(")
                    .append(List.of(store.name(), strategy, access, mode, reversal).stream().map(JavaConstant::emit)
                            .collect(Collectors.joining(", "))).append(");\n");
            if ("SERVICE_IDEMPOTENCY".equals(mode))
                for (var service : services) if (ownsRequest(service, store)) bypass.add(service.getDeploymentServiceName());
            attributes.addAll(store.attributeIds());
        }
        String ledger = "physical.getQuantumJournalStore()";
        if (perDomainStores) {
            coordinatedStores(sources, body);
            ledger = "factory.factLedger(access).orElseThrow()";
        } else if (!phy.quantumStores().isEmpty()) {
            var store = selectStore(phy);
            if ("quantumService".equals(store.adapterName())) {
                var factory = QuantumStoreAdapterFactory.find(store.adapterName());
                // Basic can generate the QService deploy payload without the client. It cannot run that PHY locally.
                if (factory.isEmpty()) {
                    String message = "Local QService client for " + store.name() + " was unavailable at generation time. "
                            + "Add qservice-client to the spp-maven-plugin dependencies and regenerate to enable local startup.";
                    new org.apache.maven.plugin.logging.SystemStreamLog().warn(message);
                    return out.append("    private static void configure(com.servpp.service.runtime.LocalResources host, DataSources sources) {\n")
                            .append("        throw new UnsupportedOperationException(")
                            .append(emit(message)).append(");\n    }\n").toString();
                }
                remoteStore(store, factory.get(), body);
                ledger = "factory.factLedger(access).orElseThrow()";
            } else journal(store, sources, body);
        }
        requestPolicy(body);
        repository(sources, body, out, domains, basePackage, List.copyOf(attributes), ledger);
        out.append("    private static final java.util.List<String> BYPASS = ").append(emit(List.copyOf(bypass))).append(";\n")
                .append(identities.methods())
                .append("    private static void configure(com.servpp.service.runtime.LocalResources host, DataSources sources) {\n")
                .append("        var physical = host.getPhysicalRuntime();\n")
                .append("        host.bypassServices(BYPASS);\n")
                .append("        host.getGeneratedServiceRuntime().resolveRepositoryRoleIdentities((type, args) -> identity(type, args));\n")
                .append(body).append("    }\n\n");
        return out.toString();
    }

    static void checkLocal(PhysicalRuntimeCatalog phy, String service, String kind, String target) {
        if (phy.backends().isEmpty()) return;
        var backend = phy.backendFor(kind, target).orElseThrow(() -> new IllegalStateException(
                "Physical backend is not resolved for " + kind + " " + target + " used by service " + service));
        if (!LOCAL.contains(backend.adapterName()))
            throw new IllegalStateException("Service " + service + " runs on the local JDBC transaction (LocalTx) but "
                    + kind + " " + target + " is bound to physical backend " + backend.name() + " adapter " + backend.adapterName()
                    + "; only the localJdbc backend is supported for it.");
        if (!transactions(backend).contains(kind))
            throw new IllegalStateException("Physical backend " + backend.name() + " does not support " + kind + " " + target);
    }

    private static List<String> transactions(PhysicalBackend backend) {
        String configured = fixed(backend.configuration(), "supportedTransactions", "");
        if (!backend.configuration().containsKey("supportedTransactions")) return LOCAL.contains(backend.adapterName())
                ? List.of("at", "tcc", "quantum", "saga") : List.of();
        var items = java.util.Arrays.stream(configured.split(",", -1)).map(String::trim).distinct().toList();
        var invalid = items.stream().filter(item -> !TRANSACTIONS.contains(item))
                .map(item -> item.isEmpty() ? "<blank>" : item).toList();
        if (!invalid.isEmpty()) throw new IllegalStateException("Physical backend " + backend.name()
                + " config supportedTransactions has unsupported values: " + String.join(", ", invalid));
        return items;
    }

    private static boolean ownsRequest(SppService service, QuantumStore store) {
        if (!"QUANTUM".equals(service.getTransactionModeName()) || !Boolean.parseBoolean(service.getScopeLocalLiteral())) return false;
        if (!Boolean.parseBoolean(service.getIdempotencyKeyRequiredLiteral())
                && ("null".equals(service.getScopeInputHeaderNameLiteral())
                || !Set.of("ATOMIC_UPDATE", "SCENARIO").contains(service.getGeneratedServiceKindLiteral()))) return false;
        if (service.quantumParticipantGraph)
            return QuantumEmit.graphTypes(service).stream().anyMatch(type -> type.getSppFieldList().stream()
                    .anyMatch(field -> field.isQuantum() && store.attributeIds().contains(type.getName() + "." + field.getName())));
        return service.getQuantumServiceAttributes().stream().anyMatch(attribute -> {
            var endpoints = service.quantumEndpoints.get(attribute.getAttributeId());
            return endpoints == null ? store.attributeIds().contains(attribute.getAttributeId())
                    : endpoints.stream().anyMatch(endpoint -> store.attributeIds().contains(endpoint.attributeId()));
        });
    }

    static void remoteStore(QuantumStore store, QuantumStoreAdapterFactory factory, StringBuilder body) {
        var config = store.configuration();
        var definitions = new java.util.LinkedHashMap<String, QuantumDefinition>();
        if ("LOGICAL_QSERVICE".equals(fixed(config, "serviceProtocol", "HTTP_JSON"))) {
            for (var definition : store.definitions()) {
                var value = new QuantumDefinition(QuantumDefinition.NumberType.valueOf(definition.numberType()),
                        definition.minValue(), definition.maxValue(), definition.scale());
                if (definitions.putIfAbsent(definition.attributeId(), value) != null)
                    throw new IllegalStateException("Duplicate quantum service definition " + definition.attributeId());
            }
        }
        body.append("        var factory = new ").append(factory.getClass().getCanonicalName()).append("();\n")
                .append("        var access = factory.install(new com.servpp.service.extension.QuantumStoreAdapterFactory.RemoteContext(")
                .append(emit(store)).append(", ").append(emit(definitions)).append(", Long.parseLong(")
                .append(emit(config.getOrDefault("timeoutMillis", "5000"))).append("), ")
                .append(emit(fixed(config, "reversalMode", "NEGATIVE_DELTA"))).append(")).orElseThrow();\n")
                .append("        physical.setQuantumAccessAdapter(access);\n");
    }

    /** DeploymentContracts already verified the common coordinator. Bind each store to its own JDBC source. */
    private void coordinatedStores(AppWiringEmit.JdbcSources sources, StringBuilder body) {
        var first = phy.quantumStores().getFirst();
        var factory = QuantumStoreAdapterFactory.find(first.adapterName()).orElseThrow(() ->
                new IllegalStateException("Missing coordinated store provider for " + first.adapterName()));
        var coordinator = factory.coordinatorIdentity(first.configuration());
        var bindings = new ArrayList<String>();
        var definitions = new java.util.LinkedHashMap<String, QuantumDefinition>();
        for (var store : phy.quantumStores()) {
            if (!factory.supports(store.adapterName()) || coordinator == null || coordinator.isBlank()
                    || !coordinator.equals(factory.coordinatorIdentity(store.configuration())))
                throw new IllegalStateException("Incompatible coordinated store " + store.name());
            var errors = factory.validate(store);
            if (!errors.isEmpty()) throw new IllegalStateException(String.join("\n", errors));
            boolean local = phy.backends().stream().anyMatch(backend -> store.name().equals(backend.quantumStoreName())
                    && LOCAL.contains(backend.adapterName()));
            String source = sources.add("store_" + store.name(), store.configuration(), local);
            bindings.add("java.util.Map.entry(" + emit(store.name()) + ", sources." + source + ")");
            for (var def : store.definitions()) {
                var value = new QuantumDefinition(QuantumDefinition.NumberType.valueOf(def.numberType()),
                        def.minValue(), def.maxValue(), def.scale());
                var previous = definitions.putIfAbsent(def.attributeId(), value);
                if (previous != null && !previous.equals(value))
                    throw new IllegalStateException("Conflicting quantum definition " + def.attributeId());
            }
        }
        body.append("        var factory = new ").append(factory.getClass().getCanonicalName()).append("();\n")
                .append("        var access = factory.install(new com.servpp.service.extension.QuantumStoreAdapterFactory.JdbcContext(")
                .append(emit(phy.quantumStores())).append(", java.util.Map.ofEntries(").append(String.join(", ", bindings))
                .append("), ").append(emit(definitions)).append(", Long.parseLong(")
                .append(emit(first.configuration().getOrDefault("timeoutMillis", "5000"))).append("), ")
                .append(emit(fixed(first.configuration(), "reversalMode", "NEGATIVE_DELTA"))).append(")).orElseThrow();\n")
                .append("        physical.setQuantumAccessAdapter(access);\n");
    }

    private void journal(QuantumStore store, AppWiringEmit.JdbcSources sources, StringBuilder body) {
        var config = store.configuration();
        var backend = phy.backends().stream().filter(b -> store.name().equals(b.quantumStoreName())).findFirst();
        String source = sources.add("journal_" + store.name(), config, backend.filter(b -> LOCAL.contains(b.adapterName())).isPresent());
        body.append("        physical.setQuantumJournalStore(new com.servpp.service.transaction.JdbcQuantumJournalStore(sources.")
                .append(source).append(", ").append(emit(config.get("journalTable"))).append(", ")
                .append(emit(config.get("valueTable"))).append(", ").append(emit(config.getOrDefault("decimalStorage", "decimal")));
        if (config.containsKey("journalTableStorage") || config.containsKey("valueTableStorage"))
            body.append(", ").append(emit(config.getOrDefault("journalTableStorage", ""))).append(", ")
                    .append(emit(config.getOrDefault("valueTableStorage", "")));
        body.append("));\n");
    }

    static QuantumStore selectStore(PhysicalRuntimeCatalog phy) {
        if (phy.quantumStores().size() == 1 && "quantumService".equals(phy.quantumStores().getFirst().adapterName()))
            return phy.quantumStores().getFirst();
        for (var store : phy.quantumStores())
            if (!JOURNAL.contains(store.adapterName()))
                throw new IllegalStateException("Quantum store " + store.name() + " adapter " + store.adapterName()
                        + " requires Enterprise (spp-distributed)");
        for (var backend : phy.backends())
            for (var store : phy.quantumStores()) if (store.name().equals(backend.quantumStoreName())) return store;
        if (phy.quantumStores().size() == 1) return phy.quantumStores().getFirst();
        throw new IllegalStateException("APP_QUANTUM_STORE_BINDING_REQUIRED");
    }

    private static String fixed(Map<String, String> config, String name, String defaultValue) {
        String value = config.getOrDefault(name, defaultValue).trim();
        if (value.contains("${")) throw new IllegalStateException("PHY " + name + " must be fixed at generation time");
        return value;
    }

    private void requestPolicy(StringBuilder body) {
        var config = phy.configuration();
        body.append("        com.servpp.service.idempotency.RequestPolicy.configure(").append(emit(config)).append(");\n");
        String adapter = fixed(config, "requestIdempotencyAdapter", "jdbc");
        if ("jdbc".equals(adapter)) body.append("        physical.setRequestStore(null);\n");
        else {
            String type = "memory".equals(adapter) ? "com.servpp.service.idempotency.InMemoryBusinessIdempotencyStore" : className(adapter);
            body.append("        com.servpp.service.idempotency.RequestIdempotencyStore requests = new ").append(type)
                    .append("();\n        requests.configure(").append(emit(config)).append(");\n        physical.setRequestStore(requests);\n");
        }
    }

    private static String className(String implementation) {
        if (!javax.lang.model.SourceVersion.isName(implementation))
            throw new IllegalStateException("PHY implementation must be a Java class name");
        return implementation.replace('$', '.');
    }

    private void repository(AppWiringEmit.JdbcSources sources, StringBuilder body, StringBuilder out,
                            List<AppWiringEmit.DomainServices> domains, String basePackage, List<String> attributes, String ledger) {
        if (phy.repositoryAdapters().isEmpty()) return;
        var adapter = phy.defaultRepositoryAdapter().orElseGet(() -> {
            // Composed domains may name the very same default JDBC repository independently (each domain's PHY declares
            // its own): one adapter with one configuration is one store, whatever the names.
            var first = phy.repositoryAdapters().getFirst();
            if (phy.hasAmbiguousDefaultRepositoryAdapters()
                    && Set.of("jdbcObjectRepository", "jdbc-object-repository").contains(first.adapterName())
                    && phy.repositoryAdapters().stream().allMatch(other -> first.adapterName().equals(other.adapterName())
                    && first.configuration().equals(other.configuration()))) return first;
            String names = phy.repositoryAdapters().stream().map(PhysicalRuntimeCatalog.RepositoryAdapter::repositoryName)
                    .collect(Collectors.joining(", "));
            throw new IllegalStateException("APP_REPOSITORY_BINDING_REQUIRED: " + (phy.hasAmbiguousDefaultRepositoryAdapters()
                    ? "the default repositories " + names + " differ in adapter or configuration"
                    : "none of the repositories " + names + " is the default")
                    + "; the application wires one JDBC object repository: give the domains' repositories the same adapter and"
                    + " configuration (datasource, table), or mark exactly one default");
        });
        var config = adapter.configuration();
        var backend = phy.backendFor("repository", adapter.repositoryName());
        String source = "sources." + sources.add("repository_" + adapter.repositoryName(), config,
                backend.filter(b -> LOCAL.contains(b.adapterName())).isPresent());
        if ("objectSnapshot".equals(adapter.adapterName())) {
            body.append("        host.snapshots(").append(source).append(", ").append(emit(config.get("table"))).append(");\n");
            return;
        }
        if (!Set.of("jdbcObjectRepository", "jdbc-object-repository").contains(adapter.adapterName()))
            throw new IllegalStateException("Unsupported local repository " + adapter.adapterName());
        body.append("        var repository = host.jdbcRepository(").append(source).append(", ").append(emit(config.get("table"))).append(");\n");
        if (ddl.tables().isEmpty() || !"true".equals(fixed(config, "appDdlTables", "false"))) return;
        var tables = new ArrayList<String>();
        for (var table : ddl.tables()) {
            String method = "table" + tables.size();
            out.append("    private static com.servpp.service.runtime.AppDdlCatalog.Table ").append(method)
                    .append("() { return ").append(emit(table)).append("; }\n");
            tables.add(method + "()");
        }
        out.append("    private static final com.servpp.service.runtime.AppDdlCatalog DDL = new com.servpp.service.runtime.AppDdlCatalog(")
                .append("java.util.List.of(").append(String.join(", ", tables)).append("), ").append(emit(ddl.roleStorage()))
                .append(", ").append(ddl.propertyTracking()).append(", ").append(ddl.optimisticConcurrency()).append(");\n");
        body.append("        repository.useAppDdlCatalog(DDL);\n")
                .append(RepoEmit.applicationRepositoryStatements(domains.stream().map(AppWiringEmit.DomainServices::domain).toList(),
                        basePackage, source, "repository").indent(8));
        String executor = fixed(config, "nativeUpdateExecutor", "");
        if (!executor.isEmpty()) body.append("        repository.useNativeUpdateExecutor(new ").append(className(executor)).append("());\n");
        if (!attributes.isEmpty()) body.append("        repository.useQuantumFacts(").append(ledger).append(", ")
                .append(emit(attributes)).append(");\n");
    }
}
