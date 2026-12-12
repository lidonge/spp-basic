package com.servpp.service.runtime;

import com.servpp.service.extension.DistributedExtensions;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.sql.DataSource;

import com.fasterxml.jackson.databind.ObjectMapper;

import static com.servpp.service.runtime.GeneratedServiceEntry.originalService;
import com.servpp.service.Service;
import com.servpp.service.idempotency.BusinessIdempotencyManager;
import com.servpp.service.idempotency.JdbcBusinessIdempotencyStore;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.repository.CompositeObjectId;
import com.servpp.service.repository.CurrentObjectContext;
import com.servpp.service.repository.GeneratedServiceRuntime;
import com.servpp.service.repository.JdbcObjectRepository;
import com.servpp.service.repository.JdbcObjectSnapshotStore;
import com.servpp.service.repository.JsonObjectSnapshotRepository;
import com.servpp.service.repository.ObjectSnapshot;
import com.servpp.service.repository.ObjectSnapshotParticipant;
import com.servpp.service.repository.ObjectSnapshotRule;
import com.servpp.service.repository.ObjectSnapshotRuleProvider;
import com.servpp.service.repository.ObjectRepository;
import com.servpp.service.repository.RepositoryHydrationRuleProvider;
import com.servpp.service.repository.RepositoryHydratingServiceProxy.HydrationRule;
import com.servpp.service.repository.RepositoryHydratingServiceProxy.RoleIdentity;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.transaction.DefaultTransactionManager;
import com.servpp.service.transaction.BusinessTraceContext;
import com.servpp.service.transaction.JdbcQuantumJournalStore;
import com.servpp.service.transaction.JdbcSagaLogStore;
import com.servpp.service.transaction.QuantumAttributeValue;
import com.servpp.service.transaction.QuantumJournalEntry;
import com.servpp.service.transaction.SettlementQuantumAccessAdapter;
import com.servpp.service.quantum.settlement.ProvisionResponse;
import com.servpp.service.quantum.settlement.QuantumDefinition;
import com.servpp.service.transaction.SagaLogEntry;
import com.servpp.service.transaction.SagaLogRecorder;
import com.servpp.service.transaction.SagaTransactionGroupManager;
import com.servpp.service.transaction.TransactionContext;
import com.servpp.service.transaction.TransactionMode;
import com.servpp.service.transaction.ChainedTransactionParticipant;
import com.servpp.service.transaction.TransactionParticipantProxy;
import com.servpp.service.transaction.TransactionalService;

public class LocalGeneratedServiceRuntime {
    private static final String DEFAULT_APP_DDL_RESOURCE = "/META-INF/spp/app-ddl.properties";
    private static final String DEFAULT_ROLE_PARTICIPANTS_RESOURCE = "/META-INF/spp/role-participants.properties";

    private final LocalPhysicalRuntime physicalRuntime;
    private final GeneratedServiceRuntime generatedServiceRuntime;
    private final ObjectMapper objectMapper;
    // Snapshot facts state a Date as ISO text, the model's wire form, also when they are held as maps (quantum
    // projection) rather than as annotated models; [y,m,d] arrays never match the APP table image.
    private final ObjectMapper snapshotMapper;
    private final List<Service> registeredGeneratedServices = new ArrayList<>();
    private final List<PhysicalBackendAdapter> physicalBackendAdapters = new ArrayList<>();
    private final Map<String, DataSource> physicalDataSources = new LinkedHashMap<>();
    private DataSource localTestDataSource;
    private AppDdlCatalog appDdlCatalog = AppDdlCatalog.empty();
    private List<RoleParticipantPlan> generatedRoleParticipantPlans = List.of();
    private boolean roleParticipantCatalogLoaded;
    private PhysicalRuntimeCatalog physicalRuntimeCatalog = PhysicalRuntimeCatalog.empty();
    private List<String> generatedAppSemanticMigrationWarnings = List.of();
    private List<AppSemanticMigrationPlan> generatedAppSemanticMigrationPlans = List.of();
    private GeneratedAppSemanticMigrationSummary generatedAppSemanticMigrationSummary =
            new GeneratedAppSemanticMigrationSummary(0, 0, 0, List.of(), List.of(), List.of());
    private PhysicalBackendRegistry physicalBackendRegistry;


    public LocalGeneratedServiceRuntime(LocalPhysicalRuntime physicalRuntime,
                                        GeneratedServiceRuntime generatedServiceRuntime) {
        this(physicalRuntime, generatedServiceRuntime, new ObjectMapper());
    }

    private LocalGeneratedServiceRuntime(LocalPhysicalRuntime physicalRuntime,
                                         GeneratedServiceRuntime generatedServiceRuntime,
                                         ObjectMapper objectMapper) {
        this.physicalRuntime = physicalRuntime;
        this.generatedServiceRuntime = generatedServiceRuntime;
        this.objectMapper = objectMapper;
        this.snapshotMapper = objectMapper.copy()
                .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        this.generatedServiceRuntime.resolveRepositoryRoleIdentities(this::resolveRepositoryRoleIdentity);
        this.generatedServiceRuntime.decorateServices(this::decorateRuntimeService);
        this.physicalBackendRegistry = createPhysicalBackendRegistry(physicalRuntimeCatalog);
    }

    public static LocalGeneratedServiceRuntime jsonSnapshots(DataSource dataSource, ObjectMapper objectMapper,
                                                            Function<String, Object> currentObjectResolver) {
        return new LocalGeneratedServiceRuntime(
                LocalPhysicalRuntime.jdbc(dataSource),
                GeneratedServiceRuntime.jsonSnapshots(dataSource, objectMapper, currentObjectResolver),
                objectMapper);
    }

    /** Redirect all configured JDBC resources to the same private test connection provider. */
    public static LocalGeneratedServiceRuntime forLocalTests(DataSource dataSource, ObjectMapper mapper) {
        var runtime = jsonSnapshots(dataSource, mapper, ignored -> null);
        runtime.localTestDataSource = java.util.Objects.requireNonNull(dataSource);
        return runtime;
    }


    /** The object repository of this runtime, for S++ test fixtures and assertions. */
    public com.servpp.service.repository.ObjectRepository objectRepository() { return generatedServiceRuntime.getRepository(); }


    public void install() {
        physicalRuntime.install();
        applyFrameworkIdempotencyBypassServices();
    }

    /** What the framework idempotency bypass list was derived from; any change recomputes it. */
    private record BypassSnapshot(PhysicalBackendRegistry registry, long registryVersion, PhysicalRuntimeCatalog catalog,
                                  long servicesVersion, List<String> services) { }
    private BypassSnapshot bypassSnapshot;
    private long registeredServicesVersion;

    /**
     * The bypass list is a pure function of the registered services, the physical catalog and the backend adapters, so
     * every call re-installs the cached list instead of describing all services again; the shared static list is still
     * reset on each call because another runtime may have replaced it.
     */
    private void applyFrameworkIdempotencyBypassServices() {
        var snapshot = bypassSnapshot;
        if (snapshot == null || snapshot.registry() != physicalBackendRegistry
                || snapshot.registryVersion() != physicalBackendRegistry.version()
                || snapshot.catalog() != physicalRuntimeCatalog || snapshot.servicesVersion() != registeredServicesVersion) {
            refreshFrameworkIdempotencyBypassServices();
            return;
        }
        BusinessIdempotencyManager.setFrameworkBypassServices(snapshot.services());
    }

    public void clear() {
        physicalRuntime.clear();
        getSnapshotStore().clear();
        refreshFrameworkIdempotencyBypassServices();
    }

    public List<Service> registerGeneratedServices(DefaultServiceContainer services, String resourceName) {
        install();
        loadDefaultAppDdlCatalogIfPresent();
        loadDefaultRoleParticipantPlansIfPresent();
        return rememberGeneratedServices(generatedServiceRuntime.registerFromProperties(services, resourceName));
    }

    public List<Service> registerGeneratedServices(String resourceName) {
        return registerGeneratedServices(DefaultServiceContainer.getInstance(), resourceName);
    }

    public List<Service> registerGeneratedServices(DefaultServiceContainer services, InputStream stream) {
        install();
        loadDefaultAppDdlCatalogIfPresent();
        loadDefaultRoleParticipantPlansIfPresent();
        return rememberGeneratedServices(generatedServiceRuntime.registerFromProperties(services, stream));
    }

    public Service registerGeneratedService(DefaultServiceContainer services, String resourceName, String serviceName) {
        install();
        loadDefaultAppDdlCatalogIfPresent();
        loadDefaultRoleParticipantPlansIfPresent();
        return rememberGeneratedService(generatedServiceRuntime.registerFromProperties(services, resourceName, serviceName));
    }

    /**
     * Transitional (NGR S7): decorates and registers a service the generated {@code <App>Application} constructed
     * (its {@code deploy} operator); deleted with this runtime.
     */
    public Service deploy(Service service) {
        install();
        loadDefaultAppDdlCatalogIfPresent();
        loadDefaultRoleParticipantPlansIfPresent();
        return rememberGeneratedService(generatedServiceRuntime.register(DefaultServiceContainer.getInstance(), service));
    }

    public Service registerGeneratedService(String resourceName, String serviceName) {
        return registerGeneratedService(DefaultServiceContainer.getInstance(), resourceName, serviceName);
    }

    public Service registerGeneratedService(DefaultServiceContainer services, InputStream stream, String serviceName) {
        install();
        loadDefaultAppDdlCatalogIfPresent();
        loadDefaultRoleParticipantPlansIfPresent();
        return rememberGeneratedService(generatedServiceRuntime.registerFromProperties(services, stream, serviceName));
    }

    public List<GeneratedServiceMetadata> describeGeneratedServices(List<Service> services) {
        install();
        return services.stream().map(this::describeGeneratedService).toList();
    }

    public List<GeneratedServiceMetadata> describeGeneratedServices() {
        return describeGeneratedServices(registeredGeneratedServices);
    }








































































































































    private Map<String, String> effectivePhysicalBackendConfiguration(
            PhysicalRuntimeCatalog.PhysicalBackend backend,
            Optional<PhysicalBackendAdapter> adapter) {
        Map<String, String> values = new LinkedHashMap<>();
        adapter.map(PhysicalBackendAdapter::configuration).ifPresent(values::putAll);
        values.putAll(backend.configuration());
        return Map.copyOf(values);
    }

    private List<String> supportedTransactions(Map<String, String> configuration,
                                               Optional<PhysicalBackendAdapter> adapter) {
        String configured = configuration.get("supportedTransactions");
        if (configured != null && !configured.isBlank()) {
            return configuredPathList(configured);
        }
        if (adapter.isEmpty()) {
            return List.of();
        }
        return List.of("at", "tcc", "quantum", "saga").stream()
                .filter(kind -> adapter.orElseThrow().supportsTransaction(kind, "*"))
                .toList();
    }







    private List<PhysicalQuantumPlan> physicalQuantumPlans() {
        List<PhysicalQuantumPlan> plans = new ArrayList<>();
        for (PhysicalRuntimeCatalog.QuantumStore store : physicalRuntimeCatalog.quantumStores()) {
            Map<String, String> configuration = store.configuration();
            List<PhysicalRuntimeCatalog.PhysicalBackend> referencingBackends =
                    quantumStoreReferencingBackends(store.name());
            List<String> backendSupportedTransactions = referencingBackends.stream()
                    .flatMap(backend -> {
                        Optional<PhysicalBackendAdapter> adapter =
                                physicalBackendRegistry.adapterFor(backend.adapterName());
                        return supportedTransactions(effectivePhysicalBackendConfiguration(backend, adapter),
                                adapter).stream();
                    })
                    .distinct()
                    .toList();
            String implementationStrategy = physicalQuantumImplementationStrategy(store.adapterName(), configuration);
            plans.add((
                    new PhysicalQuantumPlan(store.name(), store.adapterName(),
                            physicalQuantumAdapterRole(store.adapterName()),
                            implementationStrategy,
                            physicalQuantumAccessMode(implementationStrategy, configuration),
                            physicalQuantumIdempotencyMode(implementationStrategy, configuration),
                            physicalQuantumReversalMode(configuration),
                            physicalQuantumServiceProtocol(store.adapterName(), configuration),
                            configuration.getOrDefault("endpoint", ""),
                            configuration.getOrDefault("timeoutMillis", ""),
                            store.attributeIds(),
                            configuration.getOrDefault("datasourceUrl", ""),
                            configuration.getOrDefault("driverClassName", ""),
                            configuration.getOrDefault("journalStore", ""),
                            configuration.getOrDefault("journalTable", ""),
                            configuration.getOrDefault("valueTable", ""),
                            isLocalJdbcQuantumStore(store.adapterName()),
                            referencingBackends.stream().map(PhysicalRuntimeCatalog.PhysicalBackend::name).toList(),
                            referencingBackends.stream().map(PhysicalRuntimeCatalog.PhysicalBackend::adapterName)
                                    .distinct().toList(),
                            backendSupportedTransactions)));
        }
        return List.copyOf(plans);
    }


    private static boolean backendQuantumDatasourceCoordinated(String adapterName,
                                                               String transactionBridge,
                                                               String quantumSupported) {
        return "seata".equals(adapterName)
                && !isBlankStatic(transactionBridge)
                && "true".equalsIgnoreCase((quantumSupported == null ? "" : quantumSupported).trim());
    }





    private List<PhysicalRuntimeCatalog.PhysicalBackend> quantumStoreReferencingBackends(String storeName) {
        if (storeName == null || storeName.isBlank()) {
            return List.of();
        }
        return physicalRuntimeCatalog.backends().stream()
                .filter(backend -> storeName.equals(backend.quantumStoreName()))
                .toList();
    }

    private String physicalQuantumAdapterRole(String adapterName) {
        if (isLocalJdbcQuantumStore(adapterName)) {
            return "JDBC_QUANTUM_STORE";
        }
        if ("tccObjectStore".equals(adapterName)) {
            return "TCC_OBJECT_STORE_QUANTUM";
        }
        if ("quantumService".equals(adapterName)) {
            return "QUANTUM_SERVICE";
        }
        return "CUSTOM_QUANTUM_STORE";
    }

    private String physicalQuantumImplementationStrategy(String adapterName, Map<String, String> configuration) {
        String configured = configuration == null ? null : configuration.get("implementationStrategy");
        if (configured != null && !configured.isBlank()) {
            return configured.trim();
        }
        if (isLocalJdbcQuantumStore(adapterName)) {
            return "GLOBAL_QUANTUM_STORE";
        }
        if ("tccObjectStore".equals(adapterName)) {
            return "TCC_OBJECT_STORE";
        }
        if ("quantumService".equals(adapterName)) {
            return "QUANTUM_SERVICE";
        }
        return "CUSTOM_QUANTUM_STORE";
    }

    private String physicalQuantumAccessMode(String implementationStrategy, Map<String, String> configuration) {
        String configured = configuration == null ? null : configuration.get("accessMode");
        if (configured != null && !configured.isBlank()) {
            return configured.trim();
        }
        if ("GLOBAL_QUANTUM_STORE".equals(implementationStrategy)) {
            return "GLOBAL_STORE_ADAPTER";
        }
        if ("TCC_OBJECT_STORE".equals(implementationStrategy)) {
            return "TCC_OBJECT_STORE_ADAPTER";
        }
        if ("QUANTUM_SERVICE".equals(implementationStrategy)) {
            return "QUANTUM_SERVICE_ADAPTER";
        }
        return "CUSTOM_QUANTUM_ADAPTER";
    }

    private String physicalQuantumIdempotencyMode(String implementationStrategy, Map<String, String> configuration) {
        String configured = configuration == null ? null : configuration.get("idempotencyMode");
        if (configured != null && !configured.isBlank()) {
            return configured.trim();
        }
        if ("QUANTUM_SERVICE".equals(implementationStrategy)) {
            return "SERVICE_IDEMPOTENCY";
        }
        if ("TCC_OBJECT_STORE".equals(implementationStrategy)) {
            return "OBJECT_STORE_IDEMPOTENCY";
        }
        return "FRAMEWORK_IDEMPOTENCY";
    }

    private String physicalQuantumReversalMode(Map<String, String> configuration) {
        String configured = configuration == null ? null : configuration.get("reversalMode");
        if (configured != null && !configured.isBlank()) {
            return configured.trim();
        }
        return "NEGATIVE_DELTA";
    }

    private String physicalQuantumServiceProtocol(String adapterName, Map<String, String> configuration) {
        if (!"quantumService".equals(adapterName)) {
            return "";
        }
        String configured = configuration == null ? null : configuration.get("serviceProtocol");
        return configured == null || configured.isBlank() ? "HTTP_JSON" : configured.trim();
    }

    private boolean isLocalJdbcQuantumStore(String adapterName) {
        return Set.of("jdbcQuantum", "jdbc-quantum").contains(adapterName);
    }



























    private List<String> parseAppSemanticMigrationWarnings(Properties properties) {
        int warningCount = parseInt(properties.getProperty("warning.count", "0"), "warning.count");
        List<String> warnings = new ArrayList<>();
        for (int index = 0; index < warningCount; index++) {
            String warning = properties.getProperty("warning." + index);
            if (warning != null && !warning.isBlank()) {
                warnings.add(warning);
            }
        }
        return List.copyOf(warnings);
    }

    private List<AppSemanticMigrationPlan> parseGeneratedAppSemanticMigrationPlans(Properties properties) {
        int planCount = parseInt(properties.getProperty("plan.count", "0"), "plan.count");
        List<AppSemanticMigrationPlan> plans = new ArrayList<>();
        for (int index = 0; index < planCount; index++) {
            String prefix = "plan." + index + ".";
            String migrationType = catalogProperty(properties, prefix + "migrationType");
            if (migrationType == null || migrationType.isBlank()) {
                continue;
            }
            AppSemanticMigrationPlan plan = new AppSemanticMigrationPlan(
                    migrationType,
                    catalogProperty(properties, prefix + "targetKind"),
                    catalogProperty(properties, prefix + "targetName"),
                    catalogProperty(properties, prefix + "tableName"),
                    catalogProperty(properties, prefix + "serviceName"),
                    catalogProperty(properties, prefix + "objectType"),
                    catalogProperty(properties, prefix + "adapterName"),
                    catalogProperty(properties, prefix + "adapterRole"),
                    parseBooleanProperty(properties, prefix + "referenceImplementation"),
                    parseBooleanProperty(properties, prefix + "externalImplementation"),
                    catalogProperty(properties, prefix + "snapshotBoundary"),
                    catalogProperty(properties, prefix + "recoveryRole"),
                    false,
                    false,
                    false,
                    false,
                    catalogProperty(properties, prefix + "objectKeySource"),
                    catalogProperty(properties, prefix + "objectKeyAppDdlIndexName"),
                    parseBooleanProperty(properties, prefix + "objectKeyAppDdlDerived"),
                    parseBooleanProperty(properties, prefix + "objectKeyEscapeHatch"),
                    configuredPathList(properties.getProperty(prefix + "appDdlObjectKeyPaths")),
                    configuredPathList(properties.getProperty(prefix + "objectKeyColumns")),
                    parseBooleanProperty(properties, prefix + "appDdlObjectKeyPushdown"),
                    configuredPathList(properties.getProperty(prefix + "externalObjectKeyRoots")),
                    configuredPathList(properties.getProperty(prefix + "paths")),
                    configuredPathList(properties.getProperty(prefix + "participantCategories")),
                    catalogProperty(properties, prefix + "identityKind"),
                    catalogProperty(properties, prefix + "recommendation"));
            validateGeneratedAppSemanticMigrationAction(properties, prefix, plan);
            plans.add(plan);
        }
        return List.copyOf(plans);
    }

    private void validateGeneratedAppSemanticMigrationAction(Properties properties, String prefix,
                                                            AppSemanticMigrationPlan plan) {
        String generatedAction = catalogProperty(properties, prefix + "migrationAction");
        if (generatedAction == null || generatedAction.isBlank()) {
            return;
        }
        String runtimeAction = plan.migrationAction();
        if (!Objects.equals(generatedAction, runtimeAction)) {
            throw new IllegalStateException("Generated APP semantic migration catalog " + prefix
                    + "migrationAction must match runtime action " + runtimeAction
                    + ", but was " + generatedAction + ".");
        }
    }

    private GeneratedAppSemanticMigrationSummary parseGeneratedAppSemanticMigrationSummary(Properties properties) {
        int repositoryQueryPlanCount = parseInt(
                properties.getProperty("summary.repositoryQueryPlanCount", "0"),
                "summary.repositoryQueryPlanCount");
        int repositoryReplacementReadyCount = parseInt(
                properties.getProperty("summary.repositoryReplacementReadyCount", "0"),
                "summary.repositoryReplacementReadyCount");
        int missingRepositoryReplacementReadyCount = parseInt(
                properties.getProperty("summary.missingRepositoryReplacementReadyCount",
                        String.valueOf(repositoryQueryPlanCount - repositoryReplacementReadyCount)),
                "summary.missingRepositoryReplacementReadyCount");
        validateGeneratedRepositoryReplacementSummary(repositoryQueryPlanCount, repositoryReplacementReadyCount,
                missingRepositoryReplacementReadyCount);
        return new GeneratedAppSemanticMigrationSummary(
                repositoryQueryPlanCount,
                repositoryReplacementReadyCount,
                missingRepositoryReplacementReadyCount,
                configuredPathList(properties.getProperty("summary.repositoryReplacementSources")),
                configuredPathList(properties.getProperty("summary.repositoryReplacementReadyServiceNames")),
                configuredPathList(properties.getProperty("summary.missingRepositoryReplacementReadyServiceNames")));
    }

    private void validateGeneratedRepositoryReplacementSummary(int repositoryQueryPlanCount,
                                                              int repositoryReplacementReadyCount,
                                                              int missingRepositoryReplacementReadyCount) {
        int summaryTotal = repositoryReplacementReadyCount + missingRepositoryReplacementReadyCount;
        if (summaryTotal != repositoryQueryPlanCount) {
            throw new IllegalStateException("Generated APP semantic migration catalog repository replacement"
                    + " summary counts must satisfy ready + missing = total, but ready="
                    + repositoryReplacementReadyCount + ", missing=" + missingRepositoryReplacementReadyCount
                    + ", total=" + repositoryQueryPlanCount + ".");
        }
    }

    private List<RoleParticipantPlan> parseGeneratedRoleParticipantPlans(Properties properties) {
        int planCount = parseInt(properties.getProperty("roleParticipant.count", "0"),
                "roleParticipant.count");
        List<RoleParticipantPlan> plans = new ArrayList<>();
        for (int index = 0; index < planCount; index++) {
            String prefix = "roleParticipant." + index + ".";
            String roleType = catalogProperty(properties, prefix + "roleType");
            if (roleType == null || roleType.isBlank()) {
                continue;
            }
            List<String> performerTypes = configuredPathList(properties.getProperty(prefix + "performerTypes"));
            int performerCount = parseInt(properties.getProperty(prefix + "performerCount",
                    String.valueOf(performerTypes.size())), prefix + "performerCount");
            boolean jointPerformer = parseBooleanProperty(properties, prefix + "jointPerformer",
                    performerCount > 1);
            validateGeneratedRoleParticipantShape(prefix, performerTypes, performerCount, jointPerformer);
            plans.add((new RoleParticipantPlan(
                    roleType,
                    catalogProperty(properties, prefix + "roleTableName"),
                    catalogProperty(properties, prefix + "mapperName"),
                    performerTypes,
                    configuredPathList(properties.getProperty(prefix + "performerKeyPaths")),
                    configuredPathList(properties.getProperty(prefix + "roleKeyPaths")),
                    roleSourceKeyPaths(properties, prefix),
                    compatRoleKeyPaths(properties, prefix),
                    configuredPathList(properties.getProperty(prefix + "platformColumns")),
                    parseBooleanProperty(properties, prefix + "performerKeyComplete",
                            parseBooleanProperty(properties, prefix + "complete")),
                    parseBooleanProperty(properties, prefix + "roleKeyComplete",
                            parseBooleanProperty(properties, prefix + "complete")),
                    parseBooleanProperty(properties, prefix + "complete"),
                    performerCount,
                    jointPerformer,
                    catalogProperty(properties, prefix + "participationKind"),
                    catalogProperty(properties, prefix + "binding"))));
        }
        return List.copyOf(plans);
    }

    private void validateGeneratedRoleParticipantShape(String prefix, List<String> performerTypes,
                                                       int performerCount, boolean jointPerformer) {
        int actualPerformerCount = performerTypes == null ? 0 : performerTypes.size();
        if (performerCount != actualPerformerCount) {
            throw new IllegalStateException("Generated APP semantic migration catalog " + prefix
                    + "performerCount must match performerTypes size " + actualPerformerCount
                    + ", but was " + performerCount + ".");
        }
        boolean expectedJointPerformer = performerCount > 1;
        if (jointPerformer != expectedJointPerformer) {
            throw new IllegalStateException("Generated APP semantic migration catalog " + prefix
                    + "jointPerformer must be " + expectedJointPerformer
                    + " when performerCount is " + performerCount + ", but was " + jointPerformer + ".");
        }
    }

    private List<String> roleSourceKeyPaths(Properties properties, String prefix) {
        String configured = properties.getProperty(prefix + "roleSourceKeyPaths");
        if (configured != null) {
            return configuredPathList(configured);
        }
        boolean roleKeyComplete = parseBooleanProperty(properties, prefix + "roleKeyComplete",
                parseBooleanProperty(properties, prefix + "complete"));
        return roleKeyComplete
                ? configuredPathList(properties.getProperty(prefix + "roleKeyPaths"))
                : List.of();
    }

    private List<String> compatRoleKeyPaths(Properties properties, String prefix) {
        String configured = properties.getProperty(prefix + "compatRoleKeyPaths");
        return configured == null
                ? configuredPathList(properties.getProperty(prefix + "roleKeyPaths"))
                : configuredPathList(configured);
    }

    private String catalogProperty(Properties properties, String key) {
        String value = properties.getProperty(key);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private boolean parseBooleanProperty(Properties properties, String key) {
        String value = properties.getProperty(key);
        return value != null && parseBooleanPropertyValue(value, key);
    }

    private boolean parseBooleanProperty(Properties properties, String key, boolean defaultValue) {
        String value = properties.getProperty(key);
        return value == null ? defaultValue : parseBooleanPropertyValue(value, key);
    }

    private boolean parseBooleanPropertyValue(String value, String key) {
        String normalized = value.trim();
        if ("true".equalsIgnoreCase(normalized)) {
            return true;
        }
        if ("false".equalsIgnoreCase(normalized)) {
            return false;
        }
        throw new IllegalStateException("Generated APP semantic migration catalog " + key
                + " must be true or false, but was " + value);
    }

    private int parseInt(String value, String label) {
        try {
            int parsed = Integer.parseInt(value.trim());
            if (parsed < 0) {
                throw new IllegalStateException("Generated APP semantic migration catalog " + label
                        + " must be non-negative, but was " + value);
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new IllegalStateException("Generated APP semantic migration catalog " + label
                    + " must be a number", e);
        }
    }













    private String repositoryPathRoot(String repositoryPath) {
        if (repositoryPath == null || repositoryPath.isBlank()) {
            return null;
        }
        int dot = repositoryPath.indexOf('.');
        return dot < 0 ? repositoryPath : repositoryPath.substring(0, dot);
    }

    private String repositoryPathRoot(String repositoryPath, String argumentPath, String source,
                                      String argumentTypeName, String targetObjectType, String ruleObjectType) {
        if ("APP_DDL_ROLE_TAKE_PRIMARY_KEY".equals(source)) {
            String argumentRoot = repositoryPathRoot(argumentPath);
            if (argumentPath != null && argumentPath.contains(".") && argumentRoot != null && !argumentRoot.isBlank()) {
                return argumentRoot;
            }
        }
        if (("APP_DDL_ROLE_TAKE".equals(source) || "APP_DDL_ROLE_TAKE_PRIMARY_KEY".equals(source))
                && targetObjectType != null && !targetObjectType.isBlank()
                && !targetObjectType.equals(ruleObjectType)) {
            return Character.toLowerCase(targetObjectType.charAt(0)) + targetObjectType.substring(1);
        }
        if (("APP_DDL_ROLE_TAKE".equals(source) || "APP_DDL_ROLE_TAKE_PRIMARY_KEY".equals(source))
                && argumentTypeName != null && !argumentTypeName.isBlank()) {
            String simpleName = simpleTypeName(argumentTypeName);
            return simpleName.isBlank() ? repositoryPathRoot(repositoryPath)
                    : Character.toLowerCase(simpleName.charAt(0)) + simpleName.substring(1);
        }
        return repositoryPathRoot(repositoryPath);
    }


    private boolean repositoryCrossAggregatePath(String repositoryPath) {
        return repositoryPath != null && repositoryPath.contains(".");
    }

    private List<String> repositoryColumns(AppDdlCatalog.Table table, List<String> repositoryPaths) {
        if (table == null || repositoryPaths == null || repositoryPaths.isEmpty()) {
            return List.of();
        }
        List<String> columns = new ArrayList<>();
        for (String path : repositoryPaths) {
            Optional<String> column = columnForPath(table, path);
            if (column.isEmpty()) {
                return List.of();
            }
            columns.add(column.orElseThrow());
        }
        return List.copyOf(columns);
    }

    private Optional<String> columnForPath(AppDdlCatalog.Table table, String path) {
        String relativePath = normalizeRepositoryPath(path, table.businessType());
        String normalizedPath = normalizeColumnPath(relativePath);
        String normalizedUnderscorePath = normalizeColumnPath(relativePath == null ? "" : relativePath.replace(".", "_"));
        for (AppDdlCatalog.Column column : table.columns()) {
            String normalizedColumn = normalizeColumnPath(column.name());
            if (normalizedColumn.equals(normalizedPath) || normalizedColumn.equals(normalizedUnderscorePath)) {
                return Optional.of(column.name());
            }
        }
        return Optional.empty();
    }

    private String normalizeColumnPath(String value) {
        return value == null ? "" : value.replace("_", "").replace(".", "").toLowerCase(Locale.ROOT);
    }



    private String quantumStoreNameForAttribute(String attributeId) {
        return quantumStoreForAttribute(attributeId)
                .map(PhysicalRuntimeCatalog.QuantumStore::name)
                .orElse("");
    }

    private Optional<PhysicalRuntimeCatalog.QuantumStore> quantumStoreForAttribute(String attributeId) {
        for (PhysicalRuntimeCatalog.QuantumStore store : physicalRuntimeCatalog.quantumStores()) {
            if (store.attributeIds().contains(attributeId)) {
                return Optional.of(store);
            }
        }
        return Optional.empty();
    }











    private String simpleTypeName(String typeName) {
        if (typeName == null || typeName.isBlank()) {
            return "";
        }
        int lastDot = Math.max(typeName.lastIndexOf('.'), typeName.lastIndexOf('$'));
        return lastDot < 0 ? typeName : typeName.substring(lastDot + 1);
    }

















    private List<String> businessObjectSnapshotClosureReadyReasons(boolean objectKeyAppDdlDerived,
                                                                   boolean appDdlObjectKeyPushdown,
                                                                   boolean objectKeyEscapeHatch) {
        List<String> reasons = new ArrayList<>();
        if (objectKeyAppDdlDerived) {
            reasons.add("objectKeyAppDdlDerived");
        }
        if (appDdlObjectKeyPushdown) {
            reasons.add("keyPushdown");
        }
        if (!objectKeyEscapeHatch) {
            reasons.add("objectKeyEscapeHatchClear");
        }
        return List.copyOf(reasons);
    }

    private List<String> businessObjectSnapshotClosureMissingReasons(boolean objectKeyAppDdlDerived,
                                                                     boolean appDdlObjectKeyPushdown,
                                                                     boolean objectKeyEscapeHatch) {
        List<String> reasons = new ArrayList<>();
        if (!objectKeyAppDdlDerived) {
            reasons.add("objectKeyAppDdlDerived");
        }
        if (!appDdlObjectKeyPushdown) {
            reasons.add("keyPushdown");
        }
        if (objectKeyEscapeHatch) {
            reasons.add("objectKeyEscapeHatchClear");
        }
        return List.copyOf(reasons);
    }






    private List<String> externalObjectKeyRoots(List<String> objectKeyPaths) {
        if (objectKeyPaths == null || objectKeyPaths.isEmpty()) {
            return List.of();
        }
        return objectKeyPaths.stream()
                .filter(this::repositoryCrossAggregatePath)
                .map(this::repositoryPathRoot)
                .filter(root -> root != null && !root.isBlank())
                .distinct()
                .toList();
    }


    private String snapshotBoundary(ObjectSnapshotRule rule) {
        if (rule.source() == ObjectSnapshotRule.Source.TRANSACTION) {
            return "TRANSACTION_HISTORY";
        }
        return "BUSINESS_OBJECT";
    }





    private List<String> appDdlObjectKeyPaths(AppDdlCatalog.Table table, ObjectSnapshotRule rule) {
        if (table == null || rule.source() == ObjectSnapshotRule.Source.TRANSACTION) {
            return List.of();
        }
        Optional<RoleParticipantPlan> roleTakePrimaryKey = roleTakePrimaryKeyPlan(table);
        if (roleTakePrimaryKey.isPresent()) {
            List<String> roleTakeRuntimePaths = roleParticipantRuntimeIdentityPaths(roleTakePrimaryKey.orElseThrow());
            if (samePaths(leafPaths(rule.objectIdPaths()), roleTakeRuntimePaths)) {
                return roleTakeRuntimePaths;
            }
        }
        if (matchesAppDdlKeyPaths(rule.objectIdPaths(), table.primaryKeys(), table.businessType())) {
            List<String> normalizedRuntimePaths = normalizeRepositoryPaths(rule.objectIdPaths(), table.businessType());
            List<String> normalizedPrimaryKeys = normalizeRepositoryPaths(table.primaryKeys(), table.businessType());
            return samePaths(normalizedRuntimePaths, normalizedPrimaryKeys)
                    ? List.copyOf(rule.objectIdPaths())
                    : normalizedPrimaryKeys;
        }
        for (List<String> indexPaths : table.indexPathsByName().values()) {
            if (matchesAppDdlKeyPaths(rule.objectIdPaths(), indexPaths, table.businessType())) {
                return normalizeRepositoryPaths(indexPaths, table.businessType());
            }
        }
        for (String indexPath : table.indexes()) {
            List<String> indexPaths = List.of(indexPath);
            if (matchesAppDdlKeyPaths(rule.objectIdPaths(), indexPaths, table.businessType())) {
                return normalizeRepositoryPaths(indexPaths, table.businessType());
            }
        }
        return List.copyOf(rule.objectIdPaths());
    }

    private Optional<RoleParticipantPlan> roleTakePrimaryKeyPlan(AppDdlCatalog.Table table) {
        if (table == null || table.businessType() == null || table.businessType().isBlank()) {
            return Optional.empty();
        }
        return roleParticipantPlans(table.businessType()).stream()
                .filter(RoleParticipantPlan::complete)
                .filter(plan -> samePaths(plan.platformColumns(), table.primaryKeys()))
                .findFirst();
    }

    private List<String> roleParticipantRuntimeIdentityPaths(RoleParticipantPlan plan) {
        if (plan == null) {
            return List.of();
        }
        return leafPaths(plan.performerKeyPaths());
    }



    private List<String> leafPaths(List<String> paths) {
        if (paths == null || paths.isEmpty()) {
            return List.of();
        }
        return paths.stream()
                .map(this::leafPath)
                .toList();
    }

    private String leafPath(String path) {
        if (path == null || path.isBlank()) {
            return "";
        }
        int dot = path.lastIndexOf('.');
        return dot < 0 ? path : path.substring(dot + 1);
    }

    private boolean matchesAppDdlKeyPaths(List<String> runtimePaths, List<String> appDdlPaths,
                                          String objectType) {
        if (runtimePaths == null || appDdlPaths == null || runtimePaths.size() != appDdlPaths.size()) {
            return false;
        }
        List<String> normalizedAppDdlPaths = normalizeRepositoryPaths(appDdlPaths, objectType);
        if (samePaths(normalizeRepositoryPaths(runtimePaths, objectType), normalizedAppDdlPaths)) {
            return true;
        }
        for (int i = 0; i < runtimePaths.size(); i++) {
            if (!pathEndsWith(runtimePaths.get(i), normalizedAppDdlPaths.get(i))) {
                return false;
            }
        }
        return true;
    }

    private boolean pathEndsWith(String path, String suffix) {
        List<String> pathSegments = pathSegments(path);
        List<String> suffixSegments = pathSegments(suffix);
        if (suffixSegments.size() > pathSegments.size()) {
            return false;
        }
        int offset = pathSegments.size() - suffixSegments.size();
        for (int i = 0; i < suffixSegments.size(); i++) {
            if (!pathSegments.get(offset + i).equals(suffixSegments.get(i))) {
                return false;
            }
        }
        return true;
    }

    private List<String> pathSegments(String path) {
        if (path == null || path.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(path.split("\\."))
                .map(this::canonicalRepositoryPath)
                .toList();
    }




    private List<String> normalizeRepositoryPaths(List<String> paths, String objectType) {
        return paths.stream()
                .map(path -> normalizeRepositoryPath(path, objectType))
                .toList();
    }

    private String normalizeRepositoryPath(String path, String objectType) {
        String prefix = objectType + ".";
        if (path != null && path.startsWith(prefix)) {
            return path.substring(prefix.length());
        }
        return path;
    }

    private boolean samePaths(List<String> left, List<String> right) {
        return left.size() == right.size()
                && left.stream().map(this::canonicalRepositoryPath)
                .collect(Collectors.toCollection(LinkedHashSet::new))
                .equals(right.stream().map(this::canonicalRepositoryPath)
                        .collect(Collectors.toCollection(LinkedHashSet::new)));
    }

    private String canonicalRepositoryPath(String path) {
        return path == null ? "" : path.replace(".", "").replace("_", "").toLowerCase(Locale.ROOT);
    }





    public List<Service> getRegisteredGeneratedServices() {
        return List.copyOf(registeredGeneratedServices);
    }

    public PhysicalRuntimeCatalog loadPhysicalRuntimeCatalog(String resourceName) {
        return loadPhysicalRuntimeCatalog(PhysicalRuntimeCatalog.fromResource(resourceName));
    }

    public PhysicalRuntimeCatalog loadPhysicalRuntimeCatalog(InputStream stream) {
        return loadPhysicalRuntimeCatalog(PhysicalRuntimeCatalog.fromProperties(stream));
    }

    private PhysicalRuntimeCatalog loadPhysicalRuntimeCatalog(PhysicalRuntimeCatalog catalog) {
        if (localTestDataSource != null && catalog.quantumStores().stream().anyMatch(store ->
                !Set.of("jdbcQuantum", "jdbc-quantum").contains(store.adapterName())))
            throw new IllegalArgumentException("S++ tests require a local JDBC quantum store. Select a local PHY profile.");
        physicalRuntimeCatalog = catalog;
        com.servpp.service.idempotency.RequestPolicy.configure(physicalRuntimeCatalog.configuration());
        physicalDataSources.clear();
        physicalBackendRegistry = createPhysicalBackendRegistry(physicalRuntimeCatalog);
        applyCatalogSagaCoordinator(physicalRuntimeCatalog);
        applyCatalogFrameworkBackend(physicalRuntimeCatalog);
        applyCatalogQuantumStore(physicalRuntimeCatalog);
        applyCatalogRepositoryAdapters(physicalRuntimeCatalog);
        applyRequestIdempotencyAdapter(physicalRuntimeCatalog.configuration());
        applyCatalogAppDdlSchemas();
        refreshFrameworkIdempotencyBypassServices();
        return physicalRuntimeCatalog;
    }

    private void applyRequestIdempotencyAdapter(Map<String,String> configuration) {
        String name = configuration.getOrDefault("requestIdempotencyAdapter", "jdbc");
        if ("jdbc".equals(name)) { physicalRuntime.setRequestStore(null); return; }
        com.servpp.service.idempotency.RequestIdempotencyStore store;
        if ("memory".equals(name)) store = new com.servpp.service.idempotency.InMemoryBusinessIdempotencyStore();
        else {
            try {
                store = (com.servpp.service.idempotency.RequestIdempotencyStore) Class.forName(name).getConstructor().newInstance();
            } catch (ReflectiveOperationException | ClassCastException failure) {
                throw new IllegalStateException("REQUEST_IDEMPOTENCY_ADAPTER_INVALID: " + name, failure);
            }
        }
        store.configure(configuration); physicalRuntime.setRequestStore(store);
    }

    private void applyCatalogSagaCoordinator(PhysicalRuntimeCatalog catalog) {
        // Community runs SAGA groups in process (NGR S6); the generator rejects a PHY coordinator or SEATA_SAGA.
        for (PhysicalRuntimeCatalog.PhysicalBackend backend : catalog.backends()) {
            String coordinator = backend.configuration().getOrDefault("coordinator", "");
            if (!coordinator.isBlank() && !"native".equalsIgnoreCase(coordinator))
                throw com.servpp.service.extension.DistributedExtensions.required(
                        "Physical backend " + backend.name() + " coordinator " + coordinator.trim());
            if ("SEATA_SAGA".equalsIgnoreCase(backend.configuration().getOrDefault("sagaImplementation", "")))
                throw com.servpp.service.extension.DistributedExtensions.required(
                        "Physical backend " + backend.name() + " sagaImplementation SEATA_SAGA");
        }
    }

    public PhysicalRuntimeCatalog getPhysicalRuntimeCatalog() {
        return physicalRuntimeCatalog;
    }

    public AppDdlCatalog loadAppDdlCatalog(String resourceName) {
        appDdlCatalog = AppDdlCatalog.fromResource(resourceName);
        applyCatalogAppDdlSchemas();
        return appDdlCatalog;
    }

    public AppDdlCatalog loadAppDdlCatalog(InputStream stream) {
        appDdlCatalog = AppDdlCatalog.fromProperties(stream);
        applyCatalogAppDdlSchemas();
        return appDdlCatalog;
    }

    public AppDdlCatalog getAppDdlCatalog() {
        return appDdlCatalog;
    }

    private void loadDefaultAppDdlCatalogIfPresent() {
        if (!appDdlCatalog.tables().isEmpty()) {
            return;
        }
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        InputStream stream = classLoader == null
                ? LocalGeneratedServiceRuntime.class.getResourceAsStream(DEFAULT_APP_DDL_RESOURCE)
                : classLoader.getResourceAsStream(stripLeadingSlash(DEFAULT_APP_DDL_RESOURCE));
        if (stream != null) {
            loadAppDdlCatalog(stream);
        }
    }

    public List<RoleParticipantPlan> loadRoleParticipantPlans(String resourceName) {
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        InputStream stream = classLoader == null
                ? LocalGeneratedServiceRuntime.class.getResourceAsStream(addLeadingSlash(resourceName))
                : classLoader.getResourceAsStream(stripLeadingSlash(resourceName));
        if (stream == null) {
            throw new IllegalStateException("Cannot find generated role participant catalog " + resourceName);
        }
        return loadRoleParticipantPlans(stream);
    }

    public List<RoleParticipantPlan> loadRoleParticipantPlans(InputStream stream) {
        Properties properties = new Properties();
        try (InputStream input = stream) {
            properties.load(input);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load generated role participant catalog", e);
        }
        generatedRoleParticipantPlans = parseGeneratedRoleParticipantPlans(properties);
        roleParticipantCatalogLoaded = true;
        return generatedRoleParticipantPlans;
    }

    private void loadDefaultRoleParticipantPlansIfPresent() {
        if (roleParticipantCatalogLoaded) {
            return;
        }
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        InputStream stream = classLoader == null
                ? LocalGeneratedServiceRuntime.class.getResourceAsStream(DEFAULT_ROLE_PARTICIPANTS_RESOURCE)
                : classLoader.getResourceAsStream(stripLeadingSlash(DEFAULT_ROLE_PARTICIPANTS_RESOURCE));
        if (stream != null) {
            loadRoleParticipantPlans(stream);
        }
    }

    public List<RoleParticipantPlan> getGeneratedRoleParticipantPlans() {
        return List.copyOf(generatedRoleParticipantPlans);
    }

    public Optional<RoleParticipantPlan> roleParticipantPlan(String roleType) {
        return roleParticipantPlans(roleType).stream().findFirst();
    }

    public List<RoleParticipantPlan> roleParticipantPlans(String roleType) {
        if (roleType == null || roleType.isBlank()) {
            return List.of();
        }
        List<RoleParticipantPlan> source = generatedRoleParticipantPlans;
        PlanIndex index = planIndex;
        if (index == null || index.source() != source) {
            Map<String, List<RoleParticipantPlan>> byRole = new HashMap<>();
            for (RoleParticipantPlan plan : source) {
                byRole.computeIfAbsent(plan.roleType(), key -> new ArrayList<>()).add(plan);
            }
            byRole.replaceAll((key, plans) -> List.copyOf(plans));
            index = new PlanIndex(source, byRole);
            planIndex = index;
        }
        return index.byRole().getOrDefault(roleType, List.of());
    }

    private record PlanIndex(List<RoleParticipantPlan> source, Map<String, List<RoleParticipantPlan>> byRole) { }

    private volatile PlanIndex planIndex;

    public Optional<RoleParticipantIdentity> resolveRoleParticipantIdentity(String roleType, Object roleValue) {
        if (roleValue == null) {
            return Optional.empty();
        }
        Optional<List<Object>> contextPerformers = roleContextPerformers(roleType, roleValue);
        List<RoleParticipantPlan> plans = roleParticipantPlans(roleType);
        return contextPerformers
                .flatMap(performers -> roleParticipantPlan(roleType, performers.toArray()))
                .or(() -> plans.stream().findFirst())
                .map(plan -> roleIdentityFromContext(plan, contextPerformers)
                        .orElseGet(() -> roleParticipantIdentity(plan, plan.roleSourceKeyPaths(),
                                plan.roleSourceKeyPaths().stream()
                                        .map(path -> readPath(roleValue, path))
                                        .toList(),
                                // Runtime may still consume generated compatibility fields, while
                                // roleKeyComplete remains a semantic catalog signal.
                                "ROLE", true)));
    }

    private Optional<List<Object>> roleContextPerformers(String roleType, Object roleValue) {
        return RoleIdentityContext.performers(roleValue, roleType)
                .or(() -> CurrentObjectContext.findAll(roleType).stream()
                        .filter(candidate -> candidate != roleValue)
                        .filter(candidate -> Objects.equals(candidate, roleValue))
                        .map(candidate -> RoleIdentityContext.performers(candidate, roleType))
                        .flatMap(Optional::stream)
                        .findFirst());
    }

    private Optional<RoleParticipantIdentity> roleIdentityFromContext(RoleParticipantPlan plan,
                                                                     Optional<List<Object>> contextPerformers) {
        return contextPerformers
                .map(performers -> roleParticipantIdentity(plan, plan.performerKeyPaths(),
                        plan.performerKeyPaths().stream()
                                .map(path -> readPerformerPath(plan, path, performers.toArray()))
                                .toList(),
                        "ROLE_CONTEXT", plan.performerKeyComplete()));
    }

    public Optional<RoleParticipantIdentity> resolveRoleParticipantIdentityFromPerformers(String roleType,
                                                                                         Object... performers) {
        return roleParticipantPlan(roleType, performers)
                .map(plan -> roleParticipantIdentity(plan, plan.performerKeyPaths(),
                        plan.performerKeyPaths().stream()
                                .map(path -> readPerformerPath(plan, path, performers))
                                .toList(),
                        "PERFORMER", plan.performerKeyComplete()));
    }





    private Optional<RoleParticipantPlan> roleParticipantPlan(String roleType, Object... performers) {
        List<RoleParticipantPlan> plans = roleParticipantPlans(roleType);
        Optional<RoleParticipantPlan> matchingPlan = plans.stream()
                .filter(plan -> roleParticipantPlanMatchesPerformers(plan, performers))
                .findFirst();
        if (matchingPlan.isPresent()) {
            return matchingPlan;
        }
        boolean hasPerformer = performers != null && java.util.Arrays.stream(performers)
                .anyMatch(Objects::nonNull);
        return hasPerformer ? Optional.empty() : plans.stream().findFirst();
    }

    private boolean roleParticipantPlanMatchesPerformers(RoleParticipantPlan plan, Object... performers) {
        List<String> performerTypes = plan.performerTypes();
        int matched = 0;
        if (performers != null) {
            for (Object performer : performers) {
                if (performer == null) {
                    continue;
                }
                if (matched >= performerTypes.size()
                        || !performerTypes.get(matched).equals(simpleNameOf(performer.getClass()))) {
                    return false;
                }
                matched++;
            }
        }
        return matched == performerTypes.size();
    }

    private Optional<RoleIdentity> resolveRepositoryRoleIdentity(String roleType, Object[] arguments) {
        if (arguments == null || arguments.length == 0) {
            return Optional.empty();
        }
        Optional<RoleParticipantIdentity> roleArgumentIdentity = java.util.Arrays.stream(arguments)
                .filter(Objects::nonNull)
                .filter(argument -> roleType.equals(simpleNameOf(argument.getClass())))
                .findFirst()
                .flatMap(argument -> resolveRoleParticipantIdentity(roleType, argument));
        Optional<RoleParticipantIdentity> identity = roleArgumentIdentity
                .or(() -> resolveRoleParticipantIdentityFromPerformers(roleType, arguments));
        Optional<RoleIdentity> roleIdentity = identity
                .filter(RoleParticipantIdentity::complete)
                .map(item -> new RoleIdentity(item.roleType(), item.keyPaths(), item.keyValues(),
                        item.platformColumns(), item.source(), item.complete()));
        return roleIdentity.or(() -> resolveAppDdlObjectIdentity(roleType, arguments));
    }


    private record TableIndex(AppDdlCatalog source, Map<String, AppDdlCatalog.Table> byType) { }

    private volatile TableIndex tableIndex;

    /** The APP DDL table of a business type (first table of that type), from an index built once per catalog. */
    private AppDdlCatalog.Table ddlTable(String businessType) {
        AppDdlCatalog catalog = appDdlCatalog;
        TableIndex index = tableIndex;
        if (index == null || index.source() != catalog) {
            Map<String, AppDdlCatalog.Table> byType = new HashMap<>();
            for (AppDdlCatalog.Table table : catalog.tables()) {
                byType.putIfAbsent(table.businessType(), table);
            }
            index = new TableIndex(catalog, byType);
            tableIndex = index;
        }
        return index.byType().get(businessType);
    }

    private Optional<RoleIdentity> resolveAppDdlObjectIdentity(String objectType, Object[] arguments) {
        if (objectType == null || objectType.isBlank() || arguments == null || arguments.length == 0) {
            return Optional.empty();
        }
        AppDdlCatalog.Table table = ddlTable(objectType);
        if (table == null) {
            return Optional.empty();
        }
        return java.util.Arrays.stream(arguments)
                .filter(Objects::nonNull)
                .filter(argument -> objectType.equals(simpleNameOf(argument.getClass())))
                .map(argument -> appDdlObjectIdentity(table, argument))
                .flatMap(Optional::stream)
                .findFirst();
    }

    /** The normalised key paths a table can identify an object by, in order, with their columns (static per table). */
    private record DdlCandidates(AppDdlCatalog.Table table, List<List<String>> paths, List<List<String>> columns) { }

    private final Map<String, DdlCandidates> ddlCandidates = new java.util.concurrent.ConcurrentHashMap<>();

    private DdlCandidates ddlCandidates(AppDdlCatalog.Table table) {
        DdlCandidates known = ddlCandidates.get(table.businessType());
        if (known != null && known.table() == table) {
            return known;
        }
        List<List<String>> candidatePaths = new ArrayList<>();
        if (!table.primaryKeys().isEmpty()) {
            candidatePaths.add(normalizeRepositoryPaths(table.primaryKeys(), table.businessType()));
        }
        table.indexPathsByName().values().stream()
                .map(paths -> normalizeRepositoryPaths(paths, table.businessType()))
                .forEach(candidatePaths::add);
        table.indexes().stream()
                .map(path -> normalizeRepositoryPaths(List.of(path), table.businessType()))
                .forEach(candidatePaths::add);
        List<List<String>> columns = new ArrayList<>();
        for (List<String> paths : candidatePaths) {
            columns.add(repositoryColumns(table, paths));
        }
        known = new DdlCandidates(table, List.copyOf(candidatePaths), List.copyOf(columns));
        ddlCandidates.put(table.businessType(), known);
        return known;
    }

    private Optional<RoleIdentity> appDdlObjectIdentity(AppDdlCatalog.Table table, Object argument) {
        DdlCandidates candidates = ddlCandidates(table);
        for (int c = 0; c < candidates.paths().size(); c++) {
            List<String> paths = candidates.paths().get(c);
            List<Object> values = new ArrayList<>(paths.size());
            boolean complete = true;
            for (String path : paths) {
                Object value = readPath(argument, path);
                values.add(value);
                if (value == null || value.toString().isBlank()) {
                    complete = false;
                }
            }
            if (complete) {
                return Optional.of(new RoleIdentity(table.businessType(), paths, Collections.unmodifiableList(values),
                        candidates.columns().get(c), "APP_DDL_OBJECT_KEY", true));
            }
        }
        return Optional.empty();
    }

    private RoleParticipantIdentity roleParticipantIdentity(RoleParticipantPlan plan, List<String> keyPaths,
                                                           List<Object> keyValues, String source,
                                                           boolean keyComplete) {
        boolean complete = plan.complete()
                && keyComplete
                && !keyPaths.isEmpty()
                && keyPaths.size() == keyValues.size()
                && keyValues.stream().allMatch(Objects::nonNull);
        return new RoleParticipantIdentity(plan.roleType(),
                plan.roleTableName(),
                plan.mapperName(),
                plan.performerTypes(),
                keyPaths,
                plan.platformColumns(),
                keyValues,
                source,
                complete,
                plan.binding());
    }

    private Object readPerformerPath(RoleParticipantPlan plan, String path, Object... performers) {
        if (path == null || path.isBlank()) {
            return null;
        }
        int dot = path.indexOf('.');
        String performerType = dot < 0 ? path : path.substring(0, dot);
        String nestedPath = dot < 0 ? "" : path.substring(dot + 1);
        Object performer = findPerformer(plan, performerType, performers);
        return nestedPath.isBlank() ? performer : readPath(performer, nestedPath);
    }

    private Object findPerformer(RoleParticipantPlan plan, String performerType, Object... performers) {
        if (performerType == null || performerType.isBlank() || performers == null) {
            return null;
        }
        for (Object performer : performers) {
            if (performer == null) {
                continue;
            }
            if (performerType.equals(simpleNameOf(performer.getClass()))) {
                return performer;
            }
        }
        int index = plan.performerTypes().indexOf(performerType);
        return index >= 0 && index < performers.length ? performers[index] : null;
    }

    private static final ClassValue<String> SIMPLE_NAMES = new ClassValue<>() {
        @Override protected String computeValue(Class<?> type) {
            String typeName = type.getName();
            int dot = Math.max(typeName.lastIndexOf('.'), typeName.lastIndexOf('$'));
            return dot < 0 ? typeName : typeName.substring(dot + 1);
        }
    };

    /** The simple name of a class (text after the last . or $), computed once per class. */
    private static String simpleNameOf(Class<?> type) {
        return SIMPLE_NAMES.get(type);
    }

    private Object readPath(Object value, String path) {
        Object current = value;
        if (path == null || path.isBlank()) {
            return current;
        }
        for (String segment : PATH_SEGMENTS.computeIfAbsent(path, key -> key.split("\\."))) {
            if (current == null || segment.isBlank()) {
                return null;
            }
            current = readProperty(current, segment);
        }
        return current;
    }

    private static final Map<String, String[]> PATH_SEGMENTS = new java.util.concurrent.ConcurrentHashMap<>();

    /** One way of reading a property: a public no-argument method, or a (possibly inherited) declared field. */
    private interface PropertyRead { Object read(Object value) throws ReflectiveOperationException; }

    private static final ClassValue<Map<String, PropertyRead[]>> PROPERTY_READS = new ClassValue<>() {
        @Override protected Map<String, PropertyRead[]> computeValue(Class<?> type) {
            return new java.util.concurrent.ConcurrentHashMap<>();
        }
    };

    /** The same lookups, in the same order, as an uncached read: getX(), x(), then the field up the hierarchy. */
    private static PropertyRead[] propertyReads(Class<?> type, String property) {
        List<PropertyRead> reads = new ArrayList<>();
        for (String methodName : List.of("get" + Character.toUpperCase(property.charAt(0)) + property.substring(1),
                property)) {
            try {
                Method method = type.getMethod(methodName);
                if (method.getParameterCount() == 0) {
                    reads.add(method::invoke);
                }
            } catch (ReflectiveOperationException ignored) {
                // not a method: next
            }
        }
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(property);
                field.setAccessible(true);
                reads.add(field::get);
            } catch (ReflectiveOperationException ignored) {
                // not declared here: superclass
            }
        }
        return reads.toArray(new PropertyRead[0]);
    }

    private Object readProperty(Object value, String property) {
        Class<?> type = value.getClass();
        Map<String, PropertyRead[]> perClass = PROPERTY_READS.get(type);
        PropertyRead[] reads = perClass.get(property);
        if (reads == null) {
            reads = propertyReads(type, property);
            perClass.put(property, reads);
        }
        for (PropertyRead read : reads) {
            try {
                return read.read(value);
            } catch (ReflectiveOperationException ignored) {
                // Fall through to the next way of reading it.
            }
        }
        return null;
    }

    public List<String> loadAppSemanticMigrationWarnings(String resourceName) {
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        InputStream stream = classLoader == null
                ? LocalGeneratedServiceRuntime.class.getResourceAsStream(addLeadingSlash(resourceName))
                : classLoader.getResourceAsStream(stripLeadingSlash(resourceName));
        if (stream == null) {
            throw new IllegalStateException("Cannot find generated APP semantic migration catalog " + resourceName);
        }
        return loadAppSemanticMigrationWarnings(stream);
    }

    public List<String> loadAppSemanticMigrationWarnings(InputStream stream) {
        Properties properties = new Properties();
        try (InputStream input = stream) {
            properties.load(input);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load generated APP semantic migration catalog", e);
        }
        generatedAppSemanticMigrationWarnings = parseAppSemanticMigrationWarnings(properties);
        generatedAppSemanticMigrationPlans = parseGeneratedAppSemanticMigrationPlans(properties);
        generatedAppSemanticMigrationSummary = parseGeneratedAppSemanticMigrationSummary(properties);
        return generatedAppSemanticMigrationWarnings;
    }

    public List<String> getGeneratedAppSemanticMigrationWarnings() {
        return List.copyOf(generatedAppSemanticMigrationWarnings);
    }

    public List<AppSemanticMigrationPlan> getGeneratedAppSemanticMigrationPlans() {
        return List.copyOf(generatedAppSemanticMigrationPlans);
    }

    public GeneratedAppSemanticMigrationSummary getGeneratedAppSemanticMigrationSummary() {
        return generatedAppSemanticMigrationSummary;
    }

    public PhysicalBackendRegistry getPhysicalBackendRegistry() {
        return physicalBackendRegistry;
    }

    public List<String> validatePhysicalBackendAssignments() {
        List<GeneratedServiceMetadata> metadata = describeGeneratedServices();
        return validatePhysicalBackendAssignments(physicalBackendRegistry.resolve(metadata));
    }

    public void requireValidPhysicalBackendAssignments() {
        List<String> errors = validatePhysicalBackendAssignments();
        if (!errors.isEmpty()) {
            throw new IllegalStateException("Invalid physical backend assignments: " + String.join("; ", errors));
        }
    }





    public LocalGeneratedServiceRuntime registerPhysicalBackendAdapter(PhysicalBackendAdapter adapter) {
        physicalBackendAdapters.add(adapter);
        physicalBackendRegistry.registerAdapter(adapter);
        return this;
    }


    private List<String> validatePhysicalBackendAssignments(List<PhysicalBackendAssignment> assignments) {
        List<String> errors = new ArrayList<>(physicalBackendRegistry.validate(assignments));
        validateRegisteredPhysicalBackendAdapterAmbiguity(assignments, errors);
        return List.copyOf(errors);
    }

    private void validateRegisteredPhysicalBackendAdapterAmbiguity(List<PhysicalBackendAssignment> assignments,
                                                                   List<String> errors) {
        Set<String> adapterNames = new LinkedHashSet<>();
        for (PhysicalRuntimeCatalog.PhysicalBackend backend : physicalRuntimeCatalog.backends()) {
            adapterNames.add(backend.adapterName());
        }
        for (PhysicalBackendAssignment assignment : assignments) {
            if (assignment.adapterName() != null && !assignment.adapterName().isBlank()) {
                adapterNames.add(assignment.adapterName());
            }
        }
        for (String adapterName : adapterNames) {
            List<String> matchingAdapters = new ArrayList<>();
            for (PhysicalBackendAdapter adapter : physicalBackendAdapters) {
                if (adapter.supportsBackend(adapterName)) {
                    matchingAdapters.add(adapter.implementationType());
                }
            }
            if (matchingAdapters.size() > 1) {
                errors.add("Physical backend adapter " + adapterName
                        + " has multiple registered adapters: " + String.join(", ", matchingAdapters) + ".");
            }
        }
    }












    private List<String> configuredPathList(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        for (String item : value.split(",")) {
            String trimmed = item.trim();
            if (!trimmed.isEmpty()) {
                values.add(trimmed);
            }
        }
        return List.copyOf(values);
    }









    private Service decorateRuntimeService(Service service) {
        return decoratePhysicalBackendParticipant(service);
    }


















    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private String valueOrDash(String value) {
        return isBlank(value) ? "-" : value;
    }

    private boolean appDdlPlatformPrimaryKeyClosedIdentity(String identityKind) {
        return "ROLE_PERFORMER_IDENTITY".equals(identityKind)
                || "COMPOSITION_IDENTITY".equals(identityKind)
                || "BUSINESS_FIELD_IDENTITY".equals(identityKind);
    }









    private String objectType(String attributeId) {
        int separator = attributeId == null ? -1 : attributeId.indexOf('.');
        return separator <= 0 ? "" : attributeId.substring(0, separator);
    }






























    private Class<?> resolveGeneratedModelClassByName(String typeName) {
        if (typeName == null || typeName.isBlank()) {
            return null;
        }
        LinkedHashSet<String> packageNames = new LinkedHashSet<>();
        for (Service service : registeredGeneratedServices) {
            if (service == null || service.getClass().getPackageName() == null) {
                continue;
            }
            String packageName = service.getClass().getPackageName();
            packageNames.add(packageName);
            if (packageName.endsWith(".service")) {
                packageNames.add(packageName.substring(0, packageName.length() - ".service".length())
                        + ".model");
            }
        }
        for (String packageName : packageNames) {
            try {
                return Class.forName(packageName + "." + typeName, false,
                        Thread.currentThread().getContextClassLoader());
            } catch (ClassNotFoundException ignored) {
                // Try the next generated package candidate.
            }
        }
        return null;
    }

    private Class<?> resolveGeneratedModelClassByName(GeneratedServiceMetadata service, String typeName) {
        if (typeName == null || typeName.isBlank()) {
            return null;
        }
        if (service != null && service.serviceClassName() != null && !service.serviceClassName().isBlank()) {
            String serviceClassName = service.serviceClassName();
            int lastDot = serviceClassName.lastIndexOf('.');
            if (lastDot > 0) {
                String packageName = serviceClassName.substring(0, lastDot);
                Class<?> resolved = resolveGeneratedModelClassInPackage(packageName, typeName);
                if (resolved != null) {
                    return resolved;
                }
                if (packageName.endsWith(".service")) {
                    resolved = resolveGeneratedModelClassInPackage(
                            packageName.substring(0, packageName.length() - ".service".length()) + ".model",
                            typeName);
                    if (resolved != null) {
                        return resolved;
                    }
                }
            }
        }
        return resolveGeneratedModelClassByName(typeName);
    }

    private Class<?> resolveGeneratedModelClassInPackage(String packageName, String typeName) {
        if (packageName == null || packageName.isBlank() || typeName == null || typeName.isBlank()) {
            return null;
        }
        try {
            return Class.forName(packageName + "." + typeName, false,
                    Thread.currentThread().getContextClassLoader());
        } catch (ClassNotFoundException ignored) {
            return null;
        }
    }





    private boolean isJdbcObjectRepositoryAdapter(String adapterName) {
        return Set.of("jdbcObjectRepository", "jdbc-object-repository").contains(adapterName);
    }







    private void applyCatalogFrameworkBackend(PhysicalRuntimeCatalog catalog) {
        findRuntimeFrameworkBackend(catalog).ifPresent(backend -> {
            Map<String, String> config = backend.configuration();
            if (!hasNonBlank(config, "datasourceUrl")) {
                return;
            }
            if (hasMalformedPhysicalConfigPlaceholder(config)) {
                return;
            }
            DataSource dataSource = physicalDataSource("framework", backend.name(), config, Optional.of(backend));
            physicalRuntime.setIdempotencyStore(new JdbcBusinessIdempotencyStore(
                    dataSource, config.get("idempotencyTable")));
            physicalRuntime.setSagaLogStore(new JdbcSagaLogStore(dataSource, config.get("sagaLogTable")));
        });
    }

    private Optional<PhysicalRuntimeCatalog.PhysicalBackend> findRuntimeFrameworkBackend(
            PhysicalRuntimeCatalog catalog) {
        for (PhysicalRuntimeCatalog.PhysicalBackend backend : catalog.backends()) {
            if ("localJdbc".equals(backend.adapterName()) || "local-jdbc".equals(backend.adapterName())) {
                return Optional.of(backend);
            }
        }
        for (PhysicalRuntimeCatalog.PhysicalBackend backend : catalog.backends()) {
            if ("true".equalsIgnoreCase(backend.configuration().get("frameworkStores"))) {
                return Optional.of(backend);
            }
        }
        return Optional.empty();
    }

    private void applyCatalogRepositoryAdapters(PhysicalRuntimeCatalog catalog) {
        findRuntimeObjectSnapshotRepository(catalog).ifPresent(adapter -> {
            Map<String, String> config = adapter.configuration();
            if (!hasNonBlank(config, "datasourceUrl")
                    || !hasNonBlank(config, "driverClassName")) {
                return;
            }
            if (hasMalformedPhysicalConfigPlaceholder(config)) {
                return;
            }
            DataSource dataSource = physicalDataSource("repository", adapter.repositoryName(), config,
                    catalog.backendFor("repository", adapter.repositoryName()));
            generatedServiceRuntime.installJsonSnapshotRepository(
                    new JdbcObjectSnapshotStore(dataSource, value -> toJson(value), config.get("table")),
                    snapshotMapper);
        });
        findRuntimeJdbcObjectRepository(catalog).ifPresent(adapter -> {
            Map<String, String> config = adapter.configuration();
            if (!hasNonBlank(config, "datasourceUrl")
                    || !hasNonBlank(config, "driverClassName")) {
                return;
            }
            if (hasMalformedPhysicalConfigPlaceholder(config)) {
                return;
            }
            DataSource dataSource = physicalDataSource("repository", adapter.repositoryName(), config,
                    catalog.backendFor("repository", adapter.repositoryName()));
            generatedServiceRuntime.installObjectRepository(
                    new JdbcObjectSnapshotStore(dataSource, value -> toJson(value), config.get("table")),
                    snapshotMapper);
        });
    }

    /** The generated tables of every domain whose services were deployed, by registry class. */
    private final Map<Class<?>, List<com.servpp.service.repository.TableOps>> generatedTables = new LinkedHashMap<>();

    /** Transitional: a domain's generated tables (deployed services hand theirs in); creates them and maps the repository onto them. */
    public void useTables(com.servpp.service.repository.TableRegistry registry) {
        if (generatedTables.putIfAbsent(registry.getClass(), registry.tables()) == null) applyCatalogAppDdlSchemas();
    }

    private void applyCatalogAppDdlSchemas() {
        if (appDdlCatalog.tables().isEmpty()) {
            return;
        }
        findRuntimeJdbcObjectRepository(physicalRuntimeCatalog).ifPresent(adapter -> {
            if (!isAppDdlTablesEnabled(adapter)) {
                return;
            }
            Map<String, String> config = adapter.configuration();
            if (!hasNonBlank(config, "datasourceUrl")
                    || !hasNonBlank(config, "driverClassName")) {
                return;
            }
            if (hasMalformedPhysicalConfigPlaceholder(config)) {
                return;
            }
            DataSource dataSource = physicalDataSource("repository", adapter.repositoryName(), config,
                    physicalRuntimeCatalog.backendFor("repository", adapter.repositoryName()));
            // Transitional (S7 removes this runtime): the tables the deployed generated services name; <App>Application wires <Domain>Tables directly.
            var generated = generatedTables.values().stream().flatMap(List::stream).toList();
            com.servpp.service.repository.TableOps.createTables(dataSource, generated);
            ObjectRepository repository = generatedServiceRuntime.getRepository();
            if (repository instanceof JdbcObjectRepository jdbcObjectRepository) {
                jdbcObjectRepository.useAppDdlCatalog(appDdlCatalog);
                jdbcObjectRepository.useTables(generated);
                jdbcObjectRepository.useNativeUpdateExecutor(com.servpp.service.repository.NativeUpdateExecutor.load(
                        PhysicalRuntimeCatalog.resolveConfigValue(config.getOrDefault("nativeUpdateExecutor","")),
                        Thread.currentThread().getContextClassLoader()));
                var quantumAttributes = physicalRuntimeCatalog.quantumStores().stream()
                        .flatMap(store -> store.attributeIds().stream()).distinct().toList();
                if (!quantumAttributes.isEmpty()) {
                    jdbcObjectRepository.useQuantumFacts(quantumFactLedger(), quantumAttributes);
                }
            }
        });
    }

    /**
     * Where the repository reads and opens quantum facts: the JDBC journal store, or the one QService every
     * quantum store of this application is bound to (committed reads, provisioning on first use).
     */
    private com.servpp.service.transaction.QuantumFactLedger quantumFactLedger() {
        var stores = physicalRuntimeCatalog.quantumStores();
        if (stores.stream().allMatch(store -> Set.of("jdbcQuantum", "jdbc-quantum").contains(store.adapterName())))
            return physicalRuntime.getQuantumJournalStore();
        if (!stores.isEmpty() && stores.stream().allMatch(store -> "quantumService".equals(store.adapterName())
                && usesLogicalQuantumServiceProtocol(store))) {
            var installed = physicalRuntime.getQuantumAccessAdapter();
            if (installed instanceof com.servpp.service.extension.MissingQuantumStoreAdapter missing) throw missing.failure();
            var ledger = com.servpp.service.extension.QuantumStoreAdapterFactory.find("quantumService")
                    .flatMap(factory -> factory.factLedger(installed));
            if (ledger.isPresent()) return ledger.get();
        }
        // Stores of one closed-module adapter (for example TCC settlement): its factory supplies the committed reads.
        if (!stores.isEmpty() && stores.stream().map(PhysicalRuntimeCatalog.QuantumStore::adapterName).distinct().count() == 1) {
            var factory = com.servpp.service.extension.QuantumStoreAdapterFactory.find(stores.get(0).adapterName());
            var installed = physicalRuntime.getQuantumAccessAdapter();
            if (factory.isPresent() && !(installed instanceof com.servpp.service.extension.MissingQuantumStoreAdapter)) {
                var ledger = factory.get().factLedger(installed);
                if (ledger.isPresent()) return ledger.get();
            }
        }
        throw new IllegalStateException("REPOSITORY_QUANTUM_FACT_PROJECTION_BACKEND_UNSUPPORTED");
    }

    private boolean isAppDdlTablesEnabled(PhysicalRuntimeCatalog.RepositoryAdapter adapter) {
        String value = adapter.configuration().get("appDdlTables");
        return value != null && "true".equals(value.trim());
    }

    private Optional<PhysicalRuntimeCatalog.RepositoryAdapter> findRuntimeObjectSnapshotRepository(
            PhysicalRuntimeCatalog catalog) {
        for (PhysicalRuntimeCatalog.RepositoryAdapter adapter : catalog.repositoryAdapters()) {
            if ("objectSnapshot".equals(adapter.adapterName())) {
                return Optional.of(adapter);
            }
        }
        return Optional.empty();
    }

    private Optional<PhysicalRuntimeCatalog.RepositoryAdapter> findRuntimeJdbcObjectRepository(
            PhysicalRuntimeCatalog catalog) {
        for (PhysicalRuntimeCatalog.RepositoryAdapter adapter : catalog.repositoryAdapters()) {
            if (isJdbcObjectRepositoryAdapter(adapter.adapterName())) {
                return Optional.of(adapter);
            }
        }
        return Optional.empty();
    }








    private static QuantumDefinition settlementDefinition(PhysicalRuntimeCatalog.QuantumDefinition definition) {
        if (definition.attributeId() == null || definition.attributeId().isBlank()) {
            throw new IllegalArgumentException("attributeId must not be blank");
        }
        String numberType = definition.numberType() == null ? "" : definition.numberType().trim();
        if (numberType.isEmpty()) {
            throw new IllegalArgumentException("numberType must not be blank");
        }
        try {
            return new QuantumDefinition(QuantumDefinition.NumberType.valueOf(numberType),
                    definition.minValue(), definition.maxValue(), definition.scale());
        } catch (IllegalArgumentException e) {
            if (e.getMessage() != null && e.getMessage().startsWith("No enum constant")) {
                throw new IllegalArgumentException("unsupported numberType " + numberType, e);
            }
            throw e;
        }
    }



    private boolean usesLogicalQuantumServiceProtocol(PhysicalRuntimeCatalog.QuantumStore store) {
        return store != null
                && "LOGICAL_QSERVICE".equals(
                        physicalQuantumServiceProtocol(store.adapterName(), store.configuration()));
    }



    private List<String> validateQuantumServiceStoreCoverage(List<GeneratedServiceMetadata> metadata) {
        List<String> errors = new ArrayList<>();
        validateQuantumServiceStoreCoverage(metadata, errors);
        return List.copyOf(errors);
    }

    private void validateQuantumServiceStoreCoverage(List<GeneratedServiceMetadata> metadata,
                                                     List<String> errors) {
        Set<String> runtimeAttributes = new LinkedHashSet<>();
        for (PhysicalRuntimeCatalog.QuantumStore store : physicalRuntimeCatalog.quantumStores()) {
            runtimeAttributes.addAll(store.attributeIds());
        }
        for (GeneratedServiceMetadata service : metadata) {
            if (service.transactionMode() != TransactionMode.QUANTUM) {
                continue;
            }
            for (String attributeId : service.quantumAttributeIds()) {
                if (!runtimeAttributes.contains(attributeId)) {
                    errors.add("Quantum service " + service.serviceName()
                            + " resource " + service.transactionResourceId()
                            + " attribute " + attributeId
                            + " is not assigned to any runtime quantum store.");
                }
            }
        }
    }







    private void applyCatalogQuantumStore(PhysicalRuntimeCatalog catalog) {
        findRuntimeQuantumStore(catalog).ifPresent(store -> {
            if ("tccObjectStore".equals(store.adapterName()))
                throw com.servpp.service.extension.DistributedExtensions.required(
                        "Quantum store " + store.name() + " adapter tccObjectStore (TCC)");
            Map<String, String> config = store.configuration();
            if ("quantumService".equals(store.adapterName())) {
                if (hasMalformedPhysicalConfigPlaceholder(config)
                        || !validQuantumServiceRuntimeConfig(store)) {
                    return;
                }
                // One transaction is one entanglement: every logical-protocol store bound to the same
                // QService (same endpoint and namespace) shares this adapter, so its quantum transfers
                // are netted into one command instead of being split per store.
                Map<String, QuantumDefinition> definitions = new LinkedHashMap<>();
                if (usesLogicalQuantumServiceProtocol(store)) {
                    for (var sibling : catalog.quantumStores()) {
                        if (sibling != store && !sameQuantumService(store, sibling)) {
                            continue;
                        }
                        for (var definition : sibling.definitions()) {
                            if (definitions.putIfAbsent(definition.attributeId(), settlementDefinition(definition)) != null) {
                                throw new IllegalStateException(
                                        "Duplicate quantum service definition " + definition.attributeId() + ".");
                            }
                        }
                    }
                }
                long timeoutMillis = quantumServiceTimeoutMillis(store.name(), config.get("timeoutMillis"));
                installExtensionQuantumStore(catalog, store, Map.copyOf(definitions), timeoutMillis,
                        physicalQuantumReversalMode(config), "quantumService quantum store " + store.name() + " (QService client)");
                return;
            }
            Optional<com.servpp.service.extension.QuantumStoreAdapterFactory> extensionStore =
                    com.servpp.service.extension.QuantumStoreAdapterFactory.find(store.adapterName());
            if (extensionStore.isPresent()) {
                if (hasMalformedPhysicalConfigPlaceholder(config)) return;
                Map<String, QuantumDefinition> definitions = new LinkedHashMap<>();
                for (var definition : store.definitions()) definitions.put(definition.attributeId(), settlementDefinition(definition));
                installExtensionQuantumStore(catalog, store, Map.copyOf(definitions),
                        quantumServiceTimeoutMillis(store.name(), config.get("timeoutMillis")),
                        physicalQuantumReversalMode(config), "quantum store " + store.name() + " adapter " + store.adapterName());
                return;
            }
            if (!Set.of("jdbcQuantum", "jdbc-quantum").contains(store.adapterName())) {
                if (isExtensionQuantumStoreKind(store.adapterName())) {
                    // A store kind only a closed module implements: never settle it silently in the journal.
                    physicalRuntime.setQuantumAccessAdapter(new com.servpp.service.extension.MissingQuantumStoreAdapter(
                            "quantum store " + store.name() + " adapter " + store.adapterName()));
                }
                return;
            }
            if (!hasNonBlank(config, "datasourceUrl")
                    || !hasNonBlank(config, "driverClassName")
                    || !JdbcQuantumJournalStore.class.getName().equals(config.get("journalStore"))
                    || !hasNonBlank(config, "journalTable")
                    || !hasNonBlank(config, "valueTable")) {
                return;
            }
            if (hasMalformedPhysicalConfigPlaceholder(config)) {
                return;
            }
            Optional<PhysicalRuntimeCatalog.PhysicalBackend> backend = catalog.backends().stream()
                    .filter(item -> store.name().equals(item.quantumStoreName()))
                    .findFirst();
            DataSource dataSource = physicalDataSource("quantumStore", store.name(), config, backend);
            physicalRuntime.setQuantumJournalStore(new JdbcQuantumJournalStore(
                    dataSource,
                    config.get("journalTable"),
                    config.get("valueTable"),
                    config.getOrDefault("decimalStorage", "decimal")));
        });
    }

    /**
     * Installs a quantum store supplied by a closed module (QService client, TCC settlement). Without the module the
     * runtime keeps an adapter that fails every quantum operation with the clear "requires spp-distributed" error.
     */
    private void installExtensionQuantumStore(PhysicalRuntimeCatalog catalog, PhysicalRuntimeCatalog.QuantumStore store,
                                              Map<String, QuantumDefinition> definitions, long timeoutMillis,
                                              String reversalMode, String feature) {
        var factory = com.servpp.service.extension.QuantumStoreAdapterFactory.find(store.adapterName());
        if (factory.isEmpty()) {
            physicalRuntime.setQuantumAccessAdapter(new com.servpp.service.extension.MissingQuantumStoreAdapter(feature));
            return;
        }
        var context = new com.servpp.service.extension.QuantumStoreAdapterFactory.Context() {
            public PhysicalRuntimeCatalog catalog() { return catalog; }
            public PhysicalRuntimeCatalog.QuantumStore store() { return store; }
            public Map<String, QuantumDefinition> definitions() { return definitions; }
            public long timeoutMillis() { return timeoutMillis; }
            public String reversalMode() { return reversalMode; }
            public DataSource dataSource(PhysicalRuntimeCatalog.QuantumStore target) {
                Optional<PhysicalRuntimeCatalog.PhysicalBackend> backend = catalog.backends().stream()
                        .filter(item -> target.name().equals(item.quantumStoreName())).findFirst();
                return physicalDataSource("quantumStore", target.name(), target.configuration(), backend);
            }
            public QuantumDefinition settlementDefinition(PhysicalRuntimeCatalog.QuantumDefinition definition) {
                return LocalGeneratedServiceRuntime.this.settlementDefinition(definition);
            }
        };
        factory.get().install(context).ifPresent(physicalRuntime::setQuantumAccessAdapter);
    }

    private boolean sameQuantumService(PhysicalRuntimeCatalog.QuantumStore store,
                                       PhysicalRuntimeCatalog.QuantumStore other) {
        Map<String, String> config = store.configuration();
        Map<String, String> otherConfig = other.configuration();
        return "quantumService".equals(other.adapterName())
                && usesLogicalQuantumServiceProtocol(other)
                && !hasMalformedPhysicalConfigPlaceholder(otherConfig)
                && validQuantumServiceRuntimeConfig(other)
                && java.util.Objects.equals(config.get("endpoint"), otherConfig.get("endpoint"))
                && java.util.Objects.equals(config.get("namespace"), otherConfig.get("namespace"));
    }



    private DataSource physicalDataSource(String resourceKind, String resourceName,
                                          Map<String, String> configuration,
                                          Optional<PhysicalRuntimeCatalog.PhysicalBackend> backend) {
        if (localTestDataSource != null) return localTestDataSource;
        String backendName = backend.map(PhysicalRuntimeCatalog.PhysicalBackend::name).orElse("");
        String cacheKey = resourceKind + ":" + resourceName + ":" + backendName + ":"
                + configuration.getOrDefault("datasourceUrl", "")+":"+configuration.getOrDefault("schema", "");
        // An explicitly shared local JDBC backend denotes one enlistable connection resource.
        if (backend.filter(item -> Set.of("localJdbc", "local-jdbc").contains(item.adapterName())).isPresent()) {
            String connectionConfig = java.util.Arrays.asList(configuration.get("driverClassName"),
                    configuration.get("datasourceUrl"),
                    firstNonBlank(configuration.get("username"), configuration.get("user")),
                    configuration.get("password"),configuration.get("schema")).stream()
                    .map(value -> value == null ? "-1:" : value.length() + ":" + value)
                    .collect(java.util.stream.Collectors.joining());
            try {
                cacheKey = "sharedJdbc:" + java.util.HexFormat.of().formatHex(
                        java.security.MessageDigest.getInstance("SHA-256").digest(
                                connectionConfig.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        }
        return physicalDataSources.computeIfAbsent(cacheKey, ignored -> {
            DataSource rawDataSource = new DriverManagerJdbcDataSource(
                    configuration.get("driverClassName"),
                    configuration.get("datasourceUrl"),
                    firstNonBlank(configuration.get("username"), configuration.get("user")),
                    configuration.get("password"),configuration.get("schema"))
                    .pooling(configuration.get("connectionPool"), configuration.get("connectionPoolMaxSize"),
                            configuration.get("statementCacheSize"));
            return backend
                    .flatMap(item -> physicalBackendRegistry.adapterFor(item.adapterName()))
                    .map(adapter -> adapter.wrapDataSource(backendName, resourceKind, resourceName, rawDataSource))
                    .orElse(rawDataSource);
        });
    }

    private boolean validQuantumServiceRuntimeConfig(PhysicalRuntimeCatalog.QuantumStore store) {
        if (store == null) {
            return false;
        }
        Map<String, String> config = store.configuration();
        String configuredProtocol = config.get("serviceProtocol");
        if (config.containsKey("serviceProtocol")
                && (configuredProtocol == null || configuredProtocol.isBlank())) {
            return false;
        }
        String protocol = physicalQuantumServiceProtocol(store.adapterName(), config);
        if (!Set.of("HTTP_JSON", "LOGICAL_QSERVICE").contains(protocol)) {
            return false;
        }
        if ("HTTP_JSON".equals(protocol)
                && (config.containsKey("namespace") || !store.definitions().isEmpty())) {
            return false;
        }
        String endpoint = config.get("endpoint");
        if (endpoint == null || endpoint.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(endpoint.trim());
            String scheme = uri.getScheme();
            if (scheme == null || uri.getHost() == null
                    || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
                return false;
            }
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (usesLogicalQuantumServiceProtocol(store)
                && (!hasNonBlank(config, "namespace")
                || !"SERVICE_REVERSAL".equals(physicalQuantumReversalMode(config))
                || store.definitions().isEmpty())) {
            return false;
        }
        String timeoutMillis = config.get("timeoutMillis");
        if (timeoutMillis == null || timeoutMillis.isBlank()) {
            return true;
        }
        try {
            return Long.parseLong(timeoutMillis.trim()) > 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private Optional<PhysicalRuntimeCatalog.QuantumStore> findRuntimeQuantumStore(PhysicalRuntimeCatalog catalog) {
        for (PhysicalRuntimeCatalog.PhysicalBackend backend : catalog.backends()) {
            String quantumStoreName = backend.quantumStoreName();
            if (quantumStoreName == null || quantumStoreName.isBlank()) {
                continue;
            }
            for (PhysicalRuntimeCatalog.QuantumStore store : catalog.quantumStores()) {
                if (store.name().equals(quantumStoreName)) {
                    return Optional.of(store);
                }
            }
        }
        if (catalog.quantumStores().size() == 1) {
            return Optional.of(catalog.quantumStores().get(0));
        }
        return sharedExtensionQuantumStore(catalog.quantumStores());
    }

    /**
     * Several quantum stores and no backend naming one: when they are all extension kinds (not a Basic same-process
     * store) of one family, that is one store implementation over several domains (for example one TCC settlement per
     * domain), so the first store installs it. The family is the factory that supports the adapter, or the adapter
     * name when no factory is on the classpath, so that the install fails loudly instead of falling back to the
     * same-process journal.
     */
    private Optional<PhysicalRuntimeCatalog.QuantumStore> sharedExtensionQuantumStore(
            List<PhysicalRuntimeCatalog.QuantumStore> stores) {
        if (stores.isEmpty()) return Optional.empty();
        Set<Object> families = new HashSet<>();
        for (PhysicalRuntimeCatalog.QuantumStore store : stores) {
            if (!isExtensionQuantumStoreKind(store.adapterName())) return Optional.empty();
            families.add(com.servpp.service.extension.QuantumStoreAdapterFactory.find(store.adapterName())
                    .<Object>map(Object::getClass).orElse(store.adapterName()));
        }
        return families.size() == 1 ? Optional.of(stores.get(0)) : Optional.empty();
    }

    /** Whether {@code adapterName} is not one of the quantum stores open Basic implements in the same process. */
    private boolean isExtensionQuantumStoreKind(String adapterName) {
        return adapterName != null && !adapterName.isBlank() && !isLocalJdbcQuantumStore(adapterName)
                && !"tccObjectStore".equals(adapterName);
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        return second;
    }

    private static long parseLong(String value, long fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static long quantumServiceTimeoutMillis(String storeName, String value) {
        if (value == null || value.isBlank()) {
            return 5000L;
        }
        try {
            long timeoutMillis = Long.parseLong(value.trim());
            if (timeoutMillis <= 0) {
                throw new IllegalStateException("Quantum store " + storeName
                        + " quantumService adapter config timeoutMillis must be positive.");
            }
            return timeoutMillis;
        } catch (NumberFormatException e) {
            throw new IllegalStateException("Quantum store " + storeName
                    + " quantumService adapter config timeoutMillis must be a number.", e);
        }
    }


    private boolean hasNonBlank(Map<String, String> config, String key) {
        String value = config.get(key);
        return value != null && !value.isBlank();
    }

    private static boolean hasMalformedPhysicalConfigPlaceholder(Map<String, String> config) {
        if (config == null || config.isEmpty()) {
            return false;
        }
        return config.values().stream()
                .filter(Objects::nonNull)
                .anyMatch(value -> value.contains("${") || value.contains("}"));
    }



    private String toJson(Object value) {
        try {
            return snapshotMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("Cannot serialize object snapshot", e);
        }
    }

    private Service decoratePhysicalBackendParticipant(Service service) {
        if (!(service instanceof TransactionalService)
                || (service instanceof ScopeMetadataProvider metadata && !metadata.requiresPhysicalBackendBinding())) {
            return service;
        }
        return TransactionParticipantProxy.decorate(service, participant -> {
            PhysicalBackendTransactionParticipant physicalParticipant =
                    new PhysicalBackendTransactionParticipant(participant.getResourceId(),
                            () -> resolveExecutablePhysicalBackend(service));
            return new ChainedTransactionParticipant(
                    participant.getResourceId(), participant, physicalParticipant);
        });
    }

    private Optional<PhysicalBackendTransactionParticipant.ResolvedBackend> resolveExecutablePhysicalBackend(
            Service service) {
        if (physicalRuntimeCatalog.backends().isEmpty()) {
            return Optional.empty();
        }
        GeneratedServiceMetadata metadata = describeGeneratedServiceInstalled(service);
        if (metadata.transactionMode() == null || !metadata.physicalBindingRequired()) {
            return Optional.empty();
        }
        PhysicalBackendAssignment assignment = physicalBackendRegistry.resolve(metadata);
        if (!assignment.resolved()) {
            throw new IllegalStateException("Physical backend is not resolved for "
                    + assignment.transactionKind() + " " + assignment.targetName()
                    + " used by service " + assignment.serviceName() + ".");
        }
        if (!assignment.adapterAvailable()) {
            throw new IllegalStateException("Physical backend " + assignment.backendName()
                    + " has no registered adapter for " + assignment.transactionKind()
                    + " " + assignment.targetName() + " used by service " + assignment.serviceName() + ".");
        }
        if (!assignment.adapterSupportsTransaction()) {
            throw new IllegalStateException("Physical backend " + assignment.backendName()
                    + " adapter " + assignment.adapterImplementationType()
                    + " does not support " + assignment.transactionKind()
                    + " " + assignment.targetName() + " used by service " + assignment.serviceName() + ".");
        }
        return physicalBackendRegistry.adapterFor(assignment.adapterName())
                .map(adapter -> new PhysicalBackendTransactionParticipant.ResolvedBackend(assignment, adapter));
    }

















    private boolean requiresRuntimeIdempotencyKey(GeneratedServiceMetadata service) {
        if (!service.scopeLocal()) {
            return false;
        }
        boolean hasAppScopeHeader = service.inputHeaderName() != null && !service.inputHeaderName().isBlank();
        return service.idempotencyKeyRequired()
                || (hasAppScopeHeader
                && requiresRuntimeIdempotencyServiceKind(service)
                && (service.physicalBindingRequired()
                || service.transactionMode() == TransactionMode.SAGA
                || service.transactionMode() == TransactionMode.TCC
                || service.transactionMode() == TransactionMode.QUANTUM));
    }

    private boolean requiresRuntimeIdempotencyServiceKind(GeneratedServiceMetadata service) {
        return service.serviceKind() == GeneratedServiceKind.ATOMIC_UPDATE
                || service.serviceKind() == GeneratedServiceKind.SCENARIO;
    }

    private List<IdempotencyPlan> idempotencyPlans(List<GeneratedServiceMetadata> metadata,
                                                   List<PhysicalBackendAssignment> assignments,
                                                   List<PhysicalQuantumPlan> quantumPlans) {
        Map<String, PhysicalBackendAssignment> assignmentsByService = new LinkedHashMap<>();
        for (PhysicalBackendAssignment assignment : assignments) {
            assignmentsByService.putIfAbsent(assignment.serviceName(), assignment);
        }
        List<IdempotencyPlan> plans = new ArrayList<>();
        for (GeneratedServiceMetadata service : metadata) {
            if (!requiresRuntimeIdempotencyKey(service)) {
                continue;
            }
            PhysicalBackendAssignment assignment = assignmentsByService.get(service.serviceName());
            Map<String, String> adapterConfig = assignment == null ? Map.of() : assignment.adapterConfiguration();
            String idempotencyMode = idempotencyModeForService(service, quantumPlans);
            boolean frameworkOwnedIdempotency = "FRAMEWORK_IDEMPOTENCY".equals(idempotencyMode);
            List<PhysicalQuantumPlan> serviceQuantumPlans =
                    service.transactionMode() == TransactionMode.QUANTUM
                            ? quantumPlansForAttributes(quantumPlans, service.quantumAttributeIds())
                            : List.of();
            plans.add(new IdempotencyPlan(service.serviceName(), service.serviceKind(),
                    service.transactionMode(), service.transactionResourceId(), service.inputHeaderName(),
                    service.idempotencyKeyRequired(), service.idempotencyKeyFieldName(),
                    service.idempotencyKeyPath(), service.idempotencyKeyAvailable(),
                    service.physicalBindingRequired(),
                    assignment == null ? "" : nullToBlank(assignment.backendName()),
                    assignment == null ? "" : nullToBlank(assignment.adapterName()),
                    idempotencyMode,
                    idempotencyOwner(idempotencyMode),
                    idempotencyOwnerStoreNames(serviceQuantumPlans, idempotencyMode),
                    idempotencyOwnerAdapterNames(serviceQuantumPlans, idempotencyMode),
                    idempotencyOwnerAccessModes(serviceQuantumPlans, idempotencyMode),
                    idempotencyOwnerAttributeIds(service.quantumAttributeIds(), idempotencyMode),
                    assignment != null && assignment.adapterAvailable(),
                    assignment != null && assignment.adapterSupportsTransaction(),
                    frameworkOwnedIdempotency ? adapterConfig.getOrDefault("idempotencyStore", "") : "",
                    frameworkOwnedIdempotency ? adapterConfig.getOrDefault("idempotencyTable", "") : "",
                    frameworkOwnedIdempotency
                            ? adapterConfig.getOrDefault("localJdbcDatasourceUrl",
                                    adapterConfig.getOrDefault("datasourceUrl", ""))
                            : "",
                    frameworkOwnedIdempotency
                            ? adapterConfig.getOrDefault("localJdbcDriverClassName",
                                    adapterConfig.getOrDefault("driverClassName", ""))
                            : "",
                    "",
                    List.of(),
                    List.of(),
                    List.of(),
                    "",
                    "",
                    ""));
        }
        return List.copyOf(plans);
    }





    private static String quantumAccessRecoveryOwner(List<String> implementationStrategies) {
        if (implementationStrategies == null || implementationStrategies.isEmpty()) {
            return "";
        }
        return implementationStrategies.stream()
                .map(LocalGeneratedServiceRuntime::quantumAccessRecoveryOwner)
                .filter(value -> value != null && !value.isBlank())
                .distinct()
                .collect(Collectors.joining("+"));
    }

    private static String quantumAccessRecoveryOwner(String implementationStrategy) {
        if ("QUANTUM_SERVICE".equals(implementationStrategy)) {
            return "QUANTUM_SERVICE";
        }
        if ("TCC_OBJECT_STORE".equals(implementationStrategy)) {
            return "OBJECT_STORE";
        }
        if ("GLOBAL_QUANTUM_STORE".equals(implementationStrategy)) {
            return "FRAMEWORK";
        }
        return blankAsDash(implementationStrategy);
    }

    private String idempotencyModeForService(GeneratedServiceMetadata service, List<PhysicalQuantumPlan> quantumPlans) {
        if (service == null || service.transactionMode() != TransactionMode.QUANTUM) {
            return "FRAMEWORK_IDEMPOTENCY";
        }
        List<PhysicalQuantumPlan> attributePlans =
                quantumPlansForAttributes(quantumPlans, service.quantumAttributeIds());
        if (attributePlans.stream().anyMatch(plan -> "SERVICE_IDEMPOTENCY".equals(plan.idempotencyMode()))) {
            return "SERVICE_IDEMPOTENCY";
        }
        if (attributePlans.stream().anyMatch(plan -> "OBJECT_STORE_IDEMPOTENCY".equals(plan.idempotencyMode()))) {
            return "OBJECT_STORE_IDEMPOTENCY";
        }
        if (attributePlans.stream().anyMatch(plan -> "FRAMEWORK_IDEMPOTENCY".equals(plan.idempotencyMode()))) {
            return "FRAMEWORK_IDEMPOTENCY";
        }
        return attributePlans.stream()
                .map(PhysicalQuantumPlan::idempotencyMode)
                .filter(value -> value != null && !value.isBlank())
                .findFirst()
                .orElse("FRAMEWORK_IDEMPOTENCY");
    }

    private static String idempotencyOwner(String idempotencyMode) {
        if ("SERVICE_IDEMPOTENCY".equals(idempotencyMode)) {
            return "QUANTUM_SERVICE";
        }
        if ("OBJECT_STORE_IDEMPOTENCY".equals(idempotencyMode)) {
            return "OBJECT_STORE";
        }
        return "FRAMEWORK";
    }

    private static String idempotencyOwnerStoreNames(List<PhysicalQuantumPlan> quantumPlans,
                                                     String idempotencyMode) {
        return idempotencyOwnerQuantumPlans(quantumPlans, idempotencyMode).stream()
                .map(PhysicalQuantumPlan::storeName)
                .filter(value -> value != null && !value.isBlank())
                .distinct()
                .collect(Collectors.joining("+"));
    }

    private static String idempotencyOwnerAdapterNames(List<PhysicalQuantumPlan> quantumPlans,
                                                       String idempotencyMode) {
        return idempotencyOwnerQuantumPlans(quantumPlans, idempotencyMode).stream()
                .map(PhysicalQuantumPlan::adapterName)
                .filter(value -> value != null && !value.isBlank())
                .distinct()
                .collect(Collectors.joining("+"));
    }

    private static String idempotencyOwnerAccessModes(List<PhysicalQuantumPlan> quantumPlans,
                                                      String idempotencyMode) {
        return idempotencyOwnerQuantumPlans(quantumPlans, idempotencyMode).stream()
                .map(PhysicalQuantumPlan::accessMode)
                .filter(value -> value != null && !value.isBlank())
                .distinct()
                .collect(Collectors.joining("+"));
    }

    private static String idempotencyOwnerAttributeIds(List<String> quantumAttributeIds,
                                                       String idempotencyMode) {
        if (quantumAttributeIds == null || quantumAttributeIds.isEmpty()
                || idempotencyMode == null || idempotencyMode.isBlank()
                || "FRAMEWORK_IDEMPOTENCY".equals(idempotencyMode)) {
            return "";
        }
        return quantumAttributeIds.stream()
                .filter(value -> value != null && !value.isBlank())
                .distinct()
                .collect(Collectors.joining("+"));
    }

    private static List<PhysicalQuantumPlan> idempotencyOwnerQuantumPlans(List<PhysicalQuantumPlan> quantumPlans,
                                                                          String idempotencyMode) {
        if (quantumPlans == null || quantumPlans.isEmpty()
                || idempotencyMode == null || idempotencyMode.isBlank()
                || "FRAMEWORK_IDEMPOTENCY".equals(idempotencyMode)) {
            return List.of();
        }
        return quantumPlans.stream()
                .filter(plan -> idempotencyMode.equals(plan.idempotencyMode()))
                .toList();
    }







































    private static String derivedBusinessFactContract(DerivedCalculationPlan calculation,
                                                      String targetOwnerType,
                                                      String targetOwnerCategory,
                                                      List<String> factKinds) {
        return derivedBusinessFactIndexKey(calculation.serviceName()) + ":"
                + derivedBusinessFactIndexKey(calculation.targetPath())
                + ":" + derivedBusinessFactIndexKey(targetOwnerType)
                + ":" + derivedBusinessFactIndexKey(targetOwnerCategory)
                + ":" + (safeList(factKinds).isEmpty() ? "NO_FACT_KIND" : String.join("+", factKinds))
                + ":" + derivedBusinessFactIndexKey(calculation.readiness());
    }

    private static String derivedBusinessFactContract(DerivedBusinessFactPlan plan, String readiness) {
        return derivedBusinessFactIndexKey(plan.serviceName()) + ":"
                + derivedBusinessFactIndexKey(plan.targetPath())
                + ":" + derivedBusinessFactIndexKey(plan.targetOwnerType())
                + ":" + derivedBusinessFactIndexKey(plan.targetOwnerCategory())
                + ":" + (safeList(plan.businessFactKinds()).isEmpty()
                        ? "NO_FACT_KIND"
                        : String.join("+", plan.businessFactKinds()))
                + ":" + derivedBusinessFactIndexKey(readiness);
    }

    private static String derivedBusinessFactIndexKey(String value) {
        return value == null || value.isBlank() ? "UNASSIGNED" : value;
    }









    private static <T> List<T> safeList(List<T> values) {
        return values == null ? List.of() : List.copyOf(values);
    }










    static String appDdlTablePlatformMissingActions(String missingKind) {
        if (missingKind == null || missingKind.isBlank()) {
            return "";
        }
        return switch (missingKind) {
            case "platformPrimaryKey" -> "promoteAppDdlPrimaryKeyToPlatformColumn";
            case "platformIndex" -> "promoteAppDdlIndexToPlatformColumn";
            case "platformColumn" -> "declareAppDdlPlatformColumn";
            default -> "resolveAppDdlPlatformBinding";
        };
    }




    private static String blankAsDash(String value) {
        return value == null || value.isBlank() ? "-" : value;
    }





    private static boolean backendQuantumDatasourceCoordinated(PhysicalBackendPlan plan) {
        return plan != null
                && "seata".equals(plan.adapterName())
                && plan.seataQuantumSupported()
                && !isBlankStatic(plan.transactionServiceGroup())
                && !isBlankStatic(plan.transactionBridgeName());
    }













    static String physicalBackendMissingActions(String missingKind) {
        if (isBlankStatic(missingKind) || "-".equals(missingKind)) {
            return "-";
        }
        if ("assignmentResolution".equals(missingKind) || "unresolved".equals(missingKind)) {
            return "bindServiceToPhysicalBackend";
        }
        if ("adapterAvailability".equals(missingKind) || "adapterUnavailable".equals(missingKind)) {
            return "registerPhysicalBackendAdapter";
        }
        if ("transactionSupport".equals(missingKind) || "unsupportedTransaction".equals(missingKind)) {
            return "enableBackendTransactionSupport";
        }
        if (missingKind.startsWith("localJdbc")) {
            return "configure" + Character.toUpperCase(missingKind.charAt(0)) + missingKind.substring(1);
        }
        if (missingKind.startsWith("seata")) {
            return "configure" + Character.toUpperCase(missingKind.charAt(0)) + missingKind.substring(1);
        }
        return "resolve" + Character.toUpperCase(missingKind.charAt(0)) + missingKind.substring(1);
    }



    private static boolean isBlankStatic(String value) {
        return value == null || value.isBlank();
    }













    static String remoteServiceMissingActions(String missingKind) {
        if (isBlankStatic(missingKind)) {
            return "";
        }
        return switch (missingKind) {
            case "physicalRemote" -> "declarePhysicalRemoteAdapter";
            case "referenceRemote" -> "bindObjectRepositoryRemoteAdapter";
            case "referenceObjectKey" -> "declareReferenceRemoteObjectKey";
            case "referenceRepositoryBinding" -> "bindReferenceRemoteObjectRepository";
            case "referenceRepositoryAppDdl" -> "enableReferenceRemoteAppDdlRepository";
            case "referenceRepositoryStorage" -> "configureReferenceRemoteStorageTable";
            case "referenceRepositoryDatasource" -> "configureReferenceRemoteDatasource";
            case "referenceRepositoryDriver" -> "configureReferenceRemoteDriver";
            case "realExternalRemote" -> "replaceReferenceRemoteAdapter+bindExternalDomainAdapter";
            default -> "resolveRemoteServicePhysicalBinding";
        };
    }










    static String snapshotMissingActions(String missingKind) {
        if (isBlankStatic(missingKind)) {
            return "";
        }
        return switch (missingKind) {
            case "businessObjectAppDdlKeyPushdown",
                    "recoveryEvidenceAppDdlKeyPushdown" -> "pushSnapshotKeyToAppDdl";
            default -> "resolveSnapshotBinding";
        };
    }








    private static List<String> businessObjectSnapshotClosureReadyReasons(ObjectSnapshotPlan plan) {
        List<String> reasons = new ArrayList<>();
        if (plan.objectKeyAppDdlDerived()) {
            reasons.add("objectKeyAppDdlDerived");
        }
        if (plan.appDdlObjectKeyPushdown()) {
            reasons.add("keyPushdown");
        }
        if (!plan.objectKeyEscapeHatch()) {
            reasons.add("objectKeyEscapeHatchClear");
        }
        return reasons;
    }


    private static List<String> businessObjectSnapshotClosureMissingReasons(ObjectSnapshotPlan plan) {
        List<String> reasons = new ArrayList<>();
        if (!plan.objectKeyAppDdlDerived()) {
            reasons.add("objectKeyAppDdlDerived");
        }
        if (!plan.appDdlObjectKeyPushdown()) {
            reasons.add("keyPushdown");
        }
        if (plan.objectKeyEscapeHatch()) {
            reasons.add("objectKeyEscapeHatchClear");
        }
        return reasons;
    }








    static String transactionRetentionMissingActions(String missingKind) {
        if (missingKind == null || missingKind.isBlank()) {
            return "";
        }
        return switch (missingKind) {
            case "serviceRetentionMillis" -> "configureTransactionRetentionMillisByService";
            case "resourceRetentionMillis" -> "configureTransactionRetentionMillisByResource";
            case "resourceArchiveRetentionMillis" -> "configureTransactionArchiveRetentionMillisByResource";
            case "execution" -> "createTransactionRetentionExecutionPlan";
            case "archiveExecution" -> "createTransactionArchiveRetentionExecutionPlan";
            case "retentionPhysicalConfig" -> "configureTransactionSnapshotRetentionRepository";
            case "scheduledExecution" -> "bindTransactionRetentionAutomationPlan";
            default -> "resolveTransactionSnapshotRetentionBinding";
        };
    }















    static String tccReservationMissingBindingActions(String missingKind) {
        if (missingKind == null || missingKind.isBlank()) {
            return "";
        }
        return switch (missingKind) {
            case "sourcePhysicalQuantumStore" -> "bindReservationSourceQuantumStore";
            case "targetAppDdlRepository" -> "bindReservationTargetAppDdlRepository";
            case "targetAppDdlPlatformColumn" -> "promoteReservationTargetToAppDdlPlatformColumn";
            case "quantumToAppDdlPlatformColumnReservation" ->
                    "closeQuantumToAppDdlPlatformColumnReservation";
            default -> "resolveTccReservationPhysicalBinding";
        };
    }







    static String repositoryQueryMissingActions(String missingKind) {
        if (isBlankStatic(missingKind)) {
            return "";
        }
        return switch (missingKind) {
            case "appDdlIndexCoverage" -> "declareRepositoryQueryAppDdlIndex";
            case "appDdlForeignKeyQuery" -> "deriveRepositoryForeignKeyQueryFromAppDdl";
            case "replacementReady" -> "deriveRepositoryFromAppDdl+pushRepositoryColumnsToAppDdl+clearRepositoryEscapeHatch";
            case "appDdlRepositoryQueryClosure" -> "closeRepositoryQueryAppDdlSemantics";
            default -> "resolveRepositoryQuerySemanticBinding";
        };
    }

























    static String objectRepositoryMissingActions(String missingKind) {
        if (missingKind == null || missingKind.isBlank()) {
            return "";
        }
        return switch (missingKind) {
            case "appDdlRepository" -> "bindObjectRepositoryToAppDdl";
            case "appDdlColumnPushdown" -> "pushObjectRepositoryKeyColumnsToAppDdl";
            default -> "resolveObjectRepositoryPhysicalBinding";
        };
    }











    static String recoveryWorkItemMissingActions(String missingKind) {
        if (isBlankStatic(missingKind)) {
            return "";
        }
        return switch (missingKind) {
            case "supportedDecisions" -> "declareSupportedRecoveryDecisions";
            case "manualRecoveryEndpoint" -> "exposeManualRecoveryEndpoint";
            case "schedulerConfiguration" -> "configureRecoveryScheduler";
            default -> "resolveRecoveryWorkItemBinding";
        };
    }


    static String recoveryDeploymentMissingActions(String missingKind) {
        if (isBlankStatic(missingKind)) {
            return "";
        }
        return switch (missingKind) {
            case "TCC" -> "enableTccRecoveryDeployment";
            case "REMOTE_COMPENSATION" -> "enableRemoteCompensationRecoveryDeployment";
            default -> "resolveRecoveryDeploymentBinding";
        };
    }








    private String coverage(List<String> requiredNames, List<String> availableNames) {
        List<String> required = requiredNames == null ? List.of() : requiredNames;
        Set<String> available = availableNames == null
                ? Set.of()
                : availableNames.stream()
                        .filter(value -> value != null && !value.isBlank())
                        .collect(Collectors.toCollection(LinkedHashSet::new));
        long covered = required.stream()
                .filter(value -> value != null && !value.isBlank())
                .filter(available::contains)
                .count();
        return covered + "/" + required.size();
    }

    private String coverage(long covered, long total) {
        return covered + "/" + total;
    }




    static String currentContextMissingActions(String missingKind) {
        if (isBlankStatic(missingKind)) {
            return "";
        }
        return switch (missingKind) {
            case "resolvedFromSagaParameter" -> "bindCurrentContextToSingleSagaParameter";
            case "ambiguousSagaParameter" -> "disambiguateCurrentContextSagaParameter";
            case "appDdlDerived" -> "deriveCurrentContextKeyFromAppDdl";
            case "appDdlObjectKeyPushdown" -> "pushCurrentContextObjectKeyToAppDdl";
            default -> "resolveCurrentSnapshotContextBinding";
        };
    }


















    static String sagaTransactionCallMissingActions(String missingKind) {
        if (isBlankStatic(missingKind)) {
            return "";
        }
        return switch (missingKind) {
            case "registeredTarget" -> "registerSagaTargetService";
            case "localAtomicUpdateTarget" -> "makeTargetLocalAtomicUpdate";
            case "argumentSnapshot" -> "declareSnapshotArgumentRecovery";
            case "argumentRecoveryEvidence" -> "persistArgumentRecoveryEvidence";
            case "rollbackRecoveryEvidence" -> "persistRollbackRecoveryEvidence";
            case "recoveryEvidenceClosure" -> "closeSagaRecoveryEvidence";
            case "currentOnlyRecoveryEvidence", "currentSnapshotCannotReplaceArgumentRecovery" ->
                    "declareSnapshotArgumentRecovery";
            default -> "resolveSagaTransactionCallBinding";
        };
    }








    private boolean remainingAppSemanticMigrationAction(AppSemanticMigrationPlan plan) {
        return remainingAppSemanticMigrationAction(plan, generatedRoleParticipantPlans);
    }

    private boolean remainingAppSemanticMigrationAction(AppSemanticMigrationPlan plan,
                                                       List<RoleParticipantPlan> roleParticipantPlans) {
        return remainingAppSemanticMigrationAction(plan, roleParticipantPlans, Set.of());
    }

    private boolean remainingAppSemanticMigrationAction(AppSemanticMigrationPlan plan,
                                                       List<RoleParticipantPlan> roleParticipantPlans,
                                                       Set<String> roleOnlyReadyServiceParticipantPaths) {
        if (plan == null) {
            return false;
        }
        if ("APP_DDL_PLATFORM_PRIMARY_KEY".equals(plan.migrationType())
                && appDdlPlatformPrimaryKeyClosedIdentity(plan.identityKind())) {
            return false;
        }
        if ("APP_DDL_PLATFORM_PRIMARY_KEY".equals(plan.migrationType())
                && appDdlPlatformPrimaryKeyResolvedByRoleIdentity(plan, roleParticipantPlans)) {
            return false;
        }
        if ("SERVICE_NON_ROLE_PARTICIPANT".equals(plan.migrationType())
                && serviceParticipantPathsRoleOnlyReady(plan, roleOnlyReadyServiceParticipantPaths)) {
            return false;
        }
        return "OBJECT_BACKED_PRIMARY_KEY".equals(plan.migrationType())
                || "APP_DDL_PLATFORM_PRIMARY_KEY".equals(plan.migrationType())
                || "OBJECT_BACKED_INDEX".equals(plan.migrationType())
                || "SPP_TECHNICAL_FIELD_PLATFORM_COLUMN".equals(plan.migrationType())
                || "REPOSITORY_ESCAPE_HATCH".equals(plan.migrationType())
                || "SNAPSHOT_ESCAPE_HATCH".equals(plan.migrationType())
                || "REMOTE_REFERENCE_ADAPTER".equals(plan.migrationType())
                || "SERVICE_NON_ROLE_PARTICIPANT".equals(plan.migrationType())
                || "QUANTUM_SERVICE_INTERNAL_PROTOCOL".equals(plan.migrationType());
    }

    private Set<String> roleOnlyReadyServiceParticipantPaths(
            List<ServiceParticipantRoleOnlyMigrationActionPlan> plans) {
        if (plans == null || plans.isEmpty()) {
            return Set.of();
        }
        return plans.stream()
                .filter(ServiceParticipantRoleOnlyMigrationActionPlan::roleOnlyReady)
                .map(ServiceParticipantRoleOnlyMigrationActionPlan::path)
                .filter(value -> value != null && !value.isBlank())
                .collect(Collectors.toUnmodifiableSet());
    }

    private boolean serviceParticipantPathsRoleOnlyReady(
            AppSemanticMigrationPlan plan, Set<String> roleOnlyReadyServiceParticipantPaths) {
        if (plan == null || plan.paths() == null || plan.paths().isEmpty()
                || roleOnlyReadyServiceParticipantPaths == null || roleOnlyReadyServiceParticipantPaths.isEmpty()) {
            return false;
        }
        return roleOnlyReadyServiceParticipantPaths.containsAll(plan.paths());
    }

    private static boolean appDdlPlatformPrimaryKeyResolvedByRoleIdentity(
            AppSemanticMigrationPlan plan, List<RoleParticipantPlan> roleParticipantPlans) {
        String identityKind = appDdlPlatformPrimaryKeyIdentityKind(plan, roleParticipantPlans);
        return appDdlPlatformPrimaryKeyClosedIdentityStatic(identityKind);
    }

    private static boolean appDdlPlatformPrimaryKeyClosedIdentityStatic(String identityKind) {
        return "ROLE_PERFORMER_IDENTITY".equals(identityKind)
                || "COMPOSITION_IDENTITY".equals(identityKind)
                || "BUSINESS_FIELD_IDENTITY".equals(identityKind);
    }






    private static String appDdlPlatformPrimaryKeyIdentityKind(AppSemanticMigrationPlan plan,
                                                              List<RoleParticipantPlan> roleParticipantPlans) {
        if (plan != null && plan.identityKind() != null && !plan.identityKind().isBlank()) {
            return plan.identityKind();
        }
        RoleParticipantPlan exactRoleParticipant = appDdlPlatformPrimaryKeyRoleParticipant(plan,
                roleParticipantPlans);
        if (exactRoleParticipant != null) {
            return "ROLE_PERFORMER_IDENTITY";
        }
        RoleParticipantPlan compositionRoleParticipant = appDdlPlatformPrimaryKeyCompositionRoleParticipant(plan,
                roleParticipantPlans);
        return compositionRoleParticipant == null ? "SIDECAR_PLATFORM_IDENTITY" : "COMPOSITION_IDENTITY";
    }

    private static RoleParticipantPlan appDdlPlatformPrimaryKeyRoleParticipant(AppSemanticMigrationPlan plan,
                                                                              List<RoleParticipantPlan> roleParticipantPlans) {
        if (plan == null || roleParticipantPlans == null || roleParticipantPlans.isEmpty()) {
            return null;
        }
        List<String> pathColumns = appDdlPlatformPrimaryKeyPathColumns(plan);
        if (pathColumns.isEmpty()) {
            return null;
        }
        return roleParticipantPlans.stream()
                .filter(rolePlan -> rolePlan != null
                        && matchesAppDdlPlatformPrimaryKeyRoleParticipant(plan, rolePlan, pathColumns))
                .findFirst()
                .orElse(null);
    }

    private static RoleParticipantPlan appDdlPlatformPrimaryKeyCompositionRoleParticipant(
            AppSemanticMigrationPlan plan, List<RoleParticipantPlan> roleParticipantPlans) {
        if (plan == null || roleParticipantPlans == null || roleParticipantPlans.isEmpty()) {
            return null;
        }
        List<String> pathColumns = appDdlPlatformPrimaryKeyPathColumns(plan);
        if (pathColumns.isEmpty()) {
            return null;
        }
        return roleParticipantPlans.stream()
                .filter(rolePlan -> rolePlan != null
                        && matchesAppDdlPlatformPrimaryKeyComposition(plan, rolePlan, pathColumns))
                .findFirst()
                .orElse(null);
    }


    private static boolean matchesAppDdlPlatformPrimaryKeyRoleParticipant(AppSemanticMigrationPlan plan,
                                                                         RoleParticipantPlan rolePlan,
                                                                         List<String> pathColumns) {
        boolean tableMatches = plan.tableName() != null
                && !plan.tableName().isBlank()
                && plan.tableName().equals(rolePlan.roleTableName());
        boolean typeMatches = plan.objectType() != null
                && !plan.objectType().isBlank()
                && plan.objectType().equals(rolePlan.roleType());
        return (tableMatches || typeMatches)
                && !rolePlan.platformColumns().isEmpty()
                && rolePlan.platformColumns().containsAll(pathColumns);
    }

    private static boolean matchesAppDdlPlatformPrimaryKeyComposition(AppSemanticMigrationPlan plan,
                                                                      RoleParticipantPlan rolePlan,
                                                                      List<String> pathColumns) {
        boolean tableMatches = plan.tableName() != null
                && !plan.tableName().isBlank()
                && plan.tableName().equals(rolePlan.roleTableName());
        boolean typeMatches = plan.objectType() != null
                && !plan.objectType().isBlank()
                && plan.objectType().equals(rolePlan.roleType());
        return (tableMatches || typeMatches)
                && !rolePlan.platformColumns().isEmpty()
                && pathColumns.containsAll(rolePlan.platformColumns())
                && pathColumns.size() > rolePlan.platformColumns().size();
    }

    private static List<String> appDdlPlatformPrimaryKeyPathColumns(AppSemanticMigrationPlan plan) {
        if (plan == null || plan.paths() == null || plan.paths().isEmpty()) {
            return List.of();
        }
        return plan.paths().stream()
                .map(LocalGeneratedServiceRuntime::appDdlPlatformPrimaryKeyPathColumn)
                .filter(value -> value != null && !value.isBlank())
                .toList();
    }

    private static String appDdlPlatformPrimaryKeyPathColumn(String path) {
        if (path == null || path.isBlank()) {
            return "";
        }
        int dot = path.lastIndexOf('.');
        return dot >= 0 && dot + 1 < path.length() ? path.substring(dot + 1) : path;
    }






















    private String serviceParticipantRoleOnlyError(ServiceParticipantMigrationEntry entry,
                                                   ServiceParticipantRoleOnlyMigrationActionPlan actionPlan) {
        if (entry == null || entry.serviceName() == null || entry.serviceName().isBlank()) {
            return "";
        }
        String base = "Service/scenario " + entry.serviceName()
                + " participant " + valueOrDash(entry.path())
                + " (" + valueOrDash(entry.participantType()) + ") must be a Role participant";
        if (actionPlan == null) {
            return base;
        }
        return base
                + "; action=" + valueOrDash(actionPlan.migrationAction())
                + "; roleOnlyReady=" + actionPlan.roleOnlyReady()
                + "; targetRoles=" + valueOrDash(String.join("+", actionPlan.targetRoleTypes()))
                + "; targetRoleParams=" + valueOrDash(String.join("+", actionPlan.targetRoleParameterNames()))
                + "; candidateRoles=" + valueOrDash(String.join("+", actionPlan.candidateRoleTypes()))
                + "; reasons=" + serviceParticipantRoleOnlyMigrationActionReadinessReasons(actionPlan);
    }

    private String serviceParticipantRoleOnlyError(ServiceParticipantRoleOnlyMigrationActionPlan actionPlan) {
        if (actionPlan == null || actionPlan.serviceName() == null || actionPlan.serviceName().isBlank()) {
            return "";
        }
        String base = "Service/scenario " + actionPlan.serviceName()
                + " participant " + valueOrDash(actionPlan.path())
                + " (" + valueOrDash(actionPlan.participantType()) + ") must be a Role participant";
        return base
                + "; action=" + valueOrDash(actionPlan.migrationAction())
                + "; roleOnlyReady=" + actionPlan.roleOnlyReady()
                + "; targetRoles=" + valueOrDash(String.join("+", actionPlan.targetRoleTypes()))
                + "; targetRoleParams=" + valueOrDash(String.join("+", actionPlan.targetRoleParameterNames()))
                + "; candidateRoles=" + valueOrDash(String.join("+", actionPlan.candidateRoleTypes()))
                + "; reasons=" + serviceParticipantRoleOnlyMigrationActionReadinessReasons(actionPlan);
    }

    private String serviceParticipantRoleOnlyMigrationAction(ServiceParticipantMigrationEntry entry) {
        if (entry == null) {
            return "";
        }
        String category = entry.category();
        if ("contracts".equals(category)) {
            return "CONTRACT_CONTEXT_TO_ROLE_SIGNED_SCENARIO";
        }
        if ("entities".equals(category)) {
            return "ENTITY_TO_ROLE_PERFORMER_OR_REPOSITORY_QUERY";
        }
        if ("roles".equals(category)) {
            return "KEEP_ROLE_PARTICIPANT";
        }
        if ("references".equals(category)) {
            return "REFERENCE_TO_REMOTE_ROLE_ADAPTER";
        }
        return "REFERENCE_TO_REMOTE_ROLE_ADAPTER";
    }








    private String serviceParticipantRoleOnlyMigrationActionBinding(ServiceParticipantMigrationEntry entry) {
        if (entry == null || entry.path() == null || entry.path().isBlank()) {
            return "";
        }
        return valueOrDash(entry.serviceName())
                + ":" + valueOrDash(entry.participantType())
                + ":category=" + valueOrDash(entry.category())
                + ":action=" + serviceParticipantRoleOnlyMigrationAction(entry)
                + ":path=" + entry.path();
    }

    private String serviceParticipantRoleOnlyMigrationActionBinding(
            ServiceParticipantRoleOnlyMigrationActionPlan plan) {
        if (plan == null || plan.path() == null || plan.path().isBlank()) {
            return "";
        }
        return valueOrDash(plan.serviceName())
                + ":" + valueOrDash(plan.participantType())
                + ":category=" + valueOrDash(plan.participantCategory())
                + ":action=" + valueOrDash(plan.migrationAction())
                + ":path=" + plan.path()
                + ":roleParticipantPresent=" + plan.roleParticipantPresent()
                + ":targetRolePresent=" + plan.targetRolePresent()
                + ":targetRoles=" + valueOrDash(String.join("+", plan.targetRoleTypes()))
                + ":targetRoleParams=" + valueOrDash(String.join("+", plan.targetRoleParameterNames()))
                + ":roleOnlyReady=" + plan.roleOnlyReady()
                + ":candidateRoles=" + valueOrDash(String.join("+", plan.candidateRoleTypes()));
    }


























    private String serviceParticipantRoleOnlyMigrationActionReadinessReasons(
            ServiceParticipantRoleOnlyMigrationActionPlan plan) {
        if (plan == null) {
            return "-";
        }
        if (plan.readinessReasonSummary() != null && !plan.readinessReasonSummary().isBlank()) {
            return plan.readinessReasonSummary();
        }
        return String.join("+", serviceParticipantRoleOnlyMigrationActionReadinessReasonList(
                plan.roleOnlyReady(), plan.roleParticipantPresent(), plan.targetRolePresent(),
                plan.migrationAction()));
    }

    private List<String> serviceParticipantRoleOnlyMigrationActionReadinessReasonList(
            boolean roleOnlyReady, boolean roleParticipantPresent, boolean targetRolePresent,
            String migrationAction) {
        List<String> reasons = new ArrayList<>();
        if (roleOnlyReady) {
            reasons.add("ROLE_PARTICIPANT_PRESENT");
            reasons.add("TARGET_ROLE_PRESENT");
            reasons.add("NON_ROLE_PARTICIPANT_REMOVABLE");
        } else {
            if (!roleParticipantPresent) {
                reasons.add("MISSING_ROLE_PARTICIPANT");
            }
            if (!targetRolePresent) {
                reasons.add("MISSING_TARGET_ROLE");
            }
            if ("REFERENCE_TO_REMOTE_ROLE_ADAPTER".equals(migrationAction)) {
                reasons.add("REMOTE_ROLE_ADAPTER_REQUIRED");
            }
            if (reasons.isEmpty()) {
                reasons.add("MIGRATION_ACTION_NOT_READY");
            }
        }
        return List.copyOf(reasons);
    }


    private record ServiceParticipantMigrationEntry(String serviceName,
                                                    String path,
                                                    String participantType,
                                                    String category,
                                                    String categorySource) {
    }






















    private String scenarioContractSigningContractKey(ScenarioContractContextPlan plan) {
        if (plan == null) {
            return "NO_SCENARIO_CONTRACT_CONTEXT";
        }
        if (plan.signingContract() != null && !plan.signingContract().isBlank()) {
            return plan.signingContract();
        }
        return scenarioContractSigningContractKey(plan.contractType(),
                scenarioContractSignerRoleSetKey(plan.signerRoleTypes()),
                plan.readiness());
    }

    private String scenarioContractExecutionContractKey(ScenarioContractContextPlan plan) {
        if (plan == null) {
            return "NO_SCENARIO_CONTRACT_CONTEXT";
        }
        if (plan.executionContract() != null && !plan.executionContract().isBlank()) {
            return plan.executionContract();
        }
        return scenarioContractExecutionContractKey(plan.contractParameterKey(), plan.contractType(),
                scenarioContractSignerRoleSetKey(plan.signerRoleTypes()),
                plan.readiness());
    }

    private String scenarioContractSigningContractKey(String contractType,
                                                      String signerRoleSet,
                                                      String readiness) {
        return valueOrUnassigned(contractType)
                + "<-" + valueOrUnassigned(signerRoleSet)
                + ":" + valueOrUnassigned(readiness);
    }

    private String scenarioContractExecutionContractKey(String contractParameterKey,
                                                       String contractType,
                                                       String signerRoleSet,
                                                       String readiness) {
        return valueOrUnassigned(contractParameterKey)
                + ":" + valueOrUnassigned(contractType)
                + "<-" + valueOrUnassigned(signerRoleSet)
                + ":" + valueOrUnassigned(readiness);
    }


    private String scenarioContractSignerRoleSetKey(List<String> signerRoleTypes) {
        if (signerRoleTypes == null || signerRoleTypes.isEmpty()) {
            return "NO_SIGNER_ROLE";
        }
        List<String> roles = signerRoleTypes.stream()
                .filter(role -> role != null && !role.isBlank())
                .distinct()
                .toList();
        return roles.isEmpty() ? "NO_SIGNER_ROLE" : String.join("+", roles);
    }

    private String valueOrUnassigned(String value) {
        return value == null || value.isBlank() ? "UNASSIGNED" : value;
    }













































































    static String compensationEvidenceMissingActions(String missingKind) {
        if (isBlankStatic(missingKind)) {
            return "";
        }
        return switch (missingKind) {
            case "targetRecoveryEvidence" -> "declareCompensationArgumentRecoveryEvidence";
            case "appDdlDerivedEvidence" -> "deriveCompensationEvidenceFromAppDdl";
            case "appDdlObjectKeyPushdown" -> "pushCompensationEvidenceObjectKeyToAppDdl";
            default -> "resolveCompensationEvidenceBinding";
        };
    }







    static String repositoryAdapterMissingActions(String missingKind) {
        if (missingKind == null || missingKind.isBlank()) {
            return "";
        }
        return switch (missingKind) {
            case "jdbcObjectRepository" -> "configureJdbcObjectRepositoryAdapter";
            case "jsonSnapshotStore" -> "configureJsonSnapshotRepositoryAdapter";
            case "referenceStore" -> "configureReferenceRepositoryAdapter";
            case "appDdlRepository" -> "enableRepositoryAppDdlTables";
            case "storageTable" -> "configureRepositoryStorageTable";
            case "transactionHistoryTable" -> "configureRepositoryTransactionHistoryTable";
            case "transactionArchiveTable" -> "configureRepositoryTransactionArchiveTable";
            case "datasource" -> "configureRepositoryDatasource";
            case "driver" -> "configureRepositoryDriver";
            default -> "resolveRepositoryAdapterPhysicalBinding";
        };
    }

















    private static String quantumAccessExecutionOwner(PhysicalQuantumPlan plan) {
        if (plan == null) {
            return "-";
        }
        return quantumAccessExecutionOwner(plan.implementationStrategy());
    }

    private static String quantumAccessExecutionOwner(String implementationStrategy) {
        if ("QUANTUM_SERVICE".equals(implementationStrategy)) {
            return "QUANTUM_SERVICE";
        }
        if ("TCC_OBJECT_STORE".equals(implementationStrategy)) {
            return "OBJECT_STORE";
        }
        if ("GLOBAL_QUANTUM_STORE".equals(implementationStrategy)) {
            return "FRAMEWORK";
        }
        return blankAsDash(implementationStrategy);
    }

    private static String quantumAccessBackendBindingRole(PhysicalQuantumPlan plan) {
        if (plan == null) {
            return "-";
        }
        return quantumAccessBackendBindingRole(plan.implementationStrategy());
    }

    private static String quantumAccessBackendBindingRole(String implementationStrategy) {
        if ("QUANTUM_SERVICE".equals(implementationStrategy)) {
            return "SERVICE_CALL_BRIDGE";
        }
        if ("TCC_OBJECT_STORE".equals(implementationStrategy)) {
            return "OBJECT_STORE_TCC_COORDINATOR";
        }
        if ("GLOBAL_QUANTUM_STORE".equals(implementationStrategy)) {
            return "TRANSACTION_COORDINATOR";
        }
        return blankAsDash(implementationStrategy);
    }
























    static String quantumStoreMissingActions(String missingKind) {
        if (missingKind == null || missingKind.isBlank()) {
            return "";
        }
        return switch (missingKind) {
            case "attributeBacked" -> "bindQuantumAttributesToPhysicalStore";
            case "jdbcQuantum" -> "configureJdbcQuantumStoreAdapter";
            case "datasource" -> "configureQuantumStoreDatasource";
            case "driver" -> "configureQuantumStoreDriver";
            case "journalStore" -> "configureQuantumJournalStore";
            case "journalTable" -> "configureQuantumJournalTable";
            case "valueTable" -> "configureQuantumValueTable";
            case "backendBinding" -> "bindQuantumStoreToPhysicalBackend";
            default -> "resolveQuantumStorePhysicalBinding";
        };
    }




























    private static List<PhysicalQuantumPlan> quantumPlansForAttributes(List<PhysicalQuantumPlan> plans,
                                                                       List<String> attributes) {
        if (plans == null || attributes == null || attributes.isEmpty()) {
            return List.of();
        }
        Set<String> attributeSet = attributes.stream()
                .filter(value -> value != null && !value.isBlank())
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return plans.stream()
                .filter(plan -> plan.attributeIds().stream().anyMatch(attributeSet::contains))
                .toList();
    }

    private static String quantumStoreNameForAttribute(List<PhysicalQuantumPlan> plans, String attribute) {
        if (plans == null || attribute == null || attribute.isBlank()) {
            return null;
        }
        return plans.stream()
                .filter(plan -> plan.attributeIds().contains(attribute))
                .map(PhysicalQuantumPlan::storeName)
                .filter(value -> value != null && !value.isBlank())
                .findFirst()
                .orElse(null);
    }

















    static String idempotencyMissingActions(String missingKind) {
        if (missingKind == null || missingKind.isBlank()) {
            return "";
        }
        return switch (missingKind) {
            case "key" -> "declareIdempotencyKeyInAppHeader";
            case "physicalBinding" -> "bindIdempotentServiceToPhysicalBackend";
            case "adapterUnavailable" -> "registerIdempotencyPhysicalAdapter";
            case "unsupportedTransaction" -> "enableAdapterTransactionSupport";
            case "storeName" -> "configureIdempotencyStoreName";
            case "tableName" -> "configureIdempotencyTableName";
            case "datasource" -> "configureIdempotencyDatasource";
            case "driver" -> "configureIdempotencyDriver";
            case "serviceInternalIdempotency" -> "completeServiceInternalIdempotencyContract";
            case "runtimeStore" -> "configureFrameworkIdempotencyRuntimeStore";
            default -> "resolveIdempotencyRuntimeBinding";
        };
    }







    private PhysicalBackendRegistry createPhysicalBackendRegistry(PhysicalRuntimeCatalog catalog) {
        PhysicalBackendRegistry registry = new PhysicalBackendRegistry(catalog)
                .registerAdapter(
                        new LocalJdbcPhysicalBackendAdapter(physicalRuntime));
        registerCatalogPhysicalBackendAdapters(catalog, registry);
        for (PhysicalBackendAdapter adapter : physicalBackendAdapters) {
            registry.registerAdapter(adapter);
        }
        return registry;
    }

    private void registerCatalogPhysicalBackendAdapters(PhysicalRuntimeCatalog catalog,
                                                        PhysicalBackendRegistry registry) {
        for (PhysicalRuntimeCatalog.PhysicalBackend backend : catalog.backends()) {
            if ("localJdbc".equals(backend.adapterName()) || "local-jdbc".equals(backend.adapterName())) {
                registry.registerAdapter(new LocalJdbcPhysicalBackendAdapter(
                        physicalRuntime, backend.configuration(), backend.quantumStoreName()));
            }
            if ("seata".equals(backend.adapterName())) {
                throw com.servpp.service.extension.DistributedExtensions.required(
                        "Physical backend " + backend.name() + " adapter seata (Seata AT)");
            }
        }
    }




    private List<Service> rememberGeneratedServices(List<Service> services) {
        for (Service service : services) {
            rememberGeneratedServiceWithoutRefresh(service);
        }
        refreshFrameworkIdempotencyBypassServices();
        return services;
    }

    private Service rememberGeneratedService(Service service) {
        rememberGeneratedServiceWithoutRefresh(service);
        refreshFrameworkIdempotencyBypassServices();
        return service;
    }

    private void rememberGeneratedServiceWithoutRefresh(Service service) {
        if (originalService(service) instanceof com.servpp.service.repository.TableRegistry.Provider provider) useTables(provider.sppTables());
        registeredGeneratedServices.removeIf(item -> item.getName().equals(service.getName()));
        registeredGeneratedServices.add(service);
        registeredServicesVersion++;
    }

    public GeneratedServiceMetadata describeGeneratedService(Service service) {
        install();
        return describeGeneratedServiceInstalled(service);
    }

    private GeneratedServiceMetadata describeGeneratedServiceInstalled(Service service) {
        Service original = originalService(service);
        TransactionalService transactional = service instanceof TransactionalService value ? value : null;
        ObjectSnapshotRuleProvider objectSnapshotRuleProvider =
                service instanceof ObjectSnapshotRuleProvider value ? value : null;
        RepositoryHydrationRuleProvider repositoryHydrationRuleProvider =
                service instanceof RepositoryHydrationRuleProvider value ? value : null;
        ScopeMetadataProvider scopeMetadataProvider =
                original instanceof ScopeMetadataProvider value ? value : null;
        GeneratedServiceKindProvider generatedServiceKindProvider =
                original instanceof GeneratedServiceKindProvider value ? value : null;
        CalculationMetadataProvider calculationMetadataProvider =
                original instanceof CalculationMetadataProvider value ? value : null;
        QuantumServiceMetadataProvider quantumServiceMetadataProvider =
                original instanceof QuantumServiceMetadataProvider value ? value : null;
        SagaTransactionCallProvider sagaTransactionCallProvider =
                original instanceof SagaTransactionCallProvider value ? value : null;
        return new GeneratedServiceMetadata(
                service.getName(),
                original.getClass().getName(),
                generatedServiceKindProvider == null
                        ? GeneratedServiceKind.UNKNOWN
                        : generatedServiceKindProvider.getGeneratedServiceKind(),
                transactional == null ? null : transactional.getTransactionMode(),
                transactional == null ? null : transactional.getTransactionResourceId(),
                quantumServiceMetadataProvider == null
                        ? List.of()
                        : List.copyOf(quantumServiceMetadataProvider.getQuantumAttributeIds()),
                sagaTransactionCallProvider == null
                        ? List.of()
                        : List.copyOf(sagaTransactionCallProvider.getSagaTransactionCallServiceNames()),
                serviceParameterTypes(original),
                scopeMetadataProvider == null
                        ? List.of()
                        : List.copyOf(scopeMetadataProvider.getServiceParameterNames()),
                scopeMetadataProvider == null
                        ? List.of()
                        : List.copyOf(scopeMetadataProvider.getServiceContextParameterNames()),
                objectSnapshotRuleProvider == null
                        ? List.of()
                        : List.copyOf(objectSnapshotRuleProvider.getObjectSnapshotRules()),
                repositoryHydrationRuleProvider == null
                        ? List.of()
                        : List.copyOf(repositoryHydrationRuleProvider.getRepositoryHydrationRules()),
                scopeMetadataProvider == null || scopeMetadataProvider.isLocalScope(),
                scopeMetadataProvider != null && scopeMetadataProvider.isAsyncScope(),
                scopeMetadataProvider == null ? null : scopeMetadataProvider.getInputHeaderName(),
                scopeMetadataProvider == null ? null : scopeMetadataProvider.getOutputHeaderName(),
                scopeMetadataProvider != null && scopeMetadataProvider.requiresIdempotencyKey(),
                scopeMetadataProvider == null ? null : scopeMetadataProvider.getIdempotencyKeyFieldName(),
                scopeMetadataProvider == null ? "" : idempotencyKeyPath(scopeMetadataProvider),
                scopeMetadataProvider != null && scopeMetadataProvider.hasIdempotencyKeyField(),
                scopeMetadataProvider == null || scopeMetadataProvider.requiresPhysicalBackendBinding(),
                calculationMetadataProvider == null
                        ? List.of()
                        : List.copyOf(calculationMetadataProvider.getCalculationAssignments()));
    }

    private void refreshFrameworkIdempotencyBypassServices() {
        var registry = physicalBackendRegistry;
        long registryVersion = registry.version();
        var catalog = physicalRuntimeCatalog;
        long servicesVersion = registeredServicesVersion;
        if (registeredGeneratedServices.isEmpty()) {
            BusinessIdempotencyManager.clearFrameworkBypassServices();
            bypassSnapshot = new BypassSnapshot(registry, registryVersion, catalog, servicesVersion, List.of());
            return;
        }
        List<GeneratedServiceMetadata> metadata = registeredGeneratedServices.stream()
                .map(this::describeGeneratedServiceInstalled)
                .toList();
        List<PhysicalBackendAssignment> physicalAssignments = physicalBackendRegistry.resolve(metadata);
        List<PhysicalQuantumPlan> quantumPlans = physicalQuantumPlans();
        List<String> bypassServices = idempotencyPlans(metadata, physicalAssignments, quantumPlans).stream()
                .filter(plan -> "SERVICE_IDEMPOTENCY".equals(plan.idempotencyMode()))
                .map(IdempotencyPlan::serviceName)
                .toList();
        BusinessIdempotencyManager.setFrameworkBypassServices(bypassServices);
        bypassSnapshot = new BypassSnapshot(registry, registryVersion, catalog, servicesVersion, bypassServices);
    }

    private String idempotencyKeyPath(ScopeMetadataProvider scopeMetadataProvider) {
        String fieldName = scopeMetadataProvider.getIdempotencyKeyFieldName();
        if (fieldName == null || fieldName.isBlank()) {
            return "";
        }
        return "appHeader." + fieldName;
    }

    private List<String> serviceParameterTypes(Service service) {
        return GeneratedServiceSignatures.parameters(service);
    }

    private String nullToBlank(String value) {
        return value == null ? "" : value;
    }

    public Object executeGeneratedService(String serviceName, Object request) {
        return executeGeneratedService(DefaultServiceContainer.getInstance(), serviceName, request);
    }

    public Object executeGeneratedService(DefaultServiceContainer services, String serviceName, Object request) {
        install();
        Service service = services.getService(serviceName);
        if (service == null) {
            throw new IllegalStateException("Generated S++ service is not registered: " + serviceName);
        }
        if (originalService(service) instanceof com.servpp.service.ngr.RoleAttaching roles) roles.sppAttachRoles(request);

        return GeneratedServiceEntry.dispatch(service, () -> CurrentObjectContext.withObjects(new Object[] { request }, () -> service.execute(request)));
    }

    public Optional<String> idempotencyKey(String serviceName, Object request) {
        install();
        return BusinessIdempotencyManager.idempotencyKey(serviceName, request);
    }

    public boolean hasIdempotentResponse(String serviceName, Object request) {
        return idempotencyKey(serviceName, request)
                .map(key -> getIdempotencyStore().contains(key))
                .orElse(false);
    }

    public TransactionContext getLastTransactionContext() {
        install();
        return DefaultTransactionManager.getLastContext();
    }

    public List<QuantumJournalEntry> findLastQuantumJournalEntries() {
        TransactionContext context = getLastTransactionContext();
        if (context == null) {
            return List.of();
        }
        return getQuantumJournalStore().findByTransactionId(context.getId());
    }

    public List<QuantumJournalEntry> findQuantumJournalEntries() {
        install();
        return getQuantumJournalStore().findAll();
    }

    public List<QuantumAttributeValue> findCurrentQuantumValues() {
        install();
        return getQuantumJournalStore().findCurrentValues();
    }

    public void seedCurrentQuantumValue(String groupId, String attributeId, BigDecimal currentValue) {
        install();
        getQuantumJournalStore().seedCurrentValue(groupId, attributeId, currentValue);
    }

    public void seedCurrentQuantumValue(String groupId, String attributeId, String objectId, BigDecimal currentValue) {
        install();
        getQuantumJournalStore().seedCurrentValue(groupId, attributeId, objectId, currentValue);
    }

    public List<SagaLogEntry> findSagaLogs() {
        install();
        return getSagaLogStore().findAll();
    }


























    public List<ObjectSnapshot> findObjectSnapshots() {
        install();
        return getSnapshotStore().findAll();
    }

    public List<ObjectSnapshot> findObjectSnapshots(String objectType) {
        install();
        return getSnapshotStore().findByType(objectType);
    }

    public List<ObjectSnapshot> findTransactionSnapshots() {
        return findObjectSnapshots("TransactionSnapshot");
    }

    public List<ObjectSnapshot> findTransactionSnapshots(String resourceId, String phase) {
        install();
        return getSnapshotStore().findTransactionHistory(null, resourceId, phase);
    }

    public List<ObjectSnapshot> findArchivedTransactionSnapshots() {
        install();
        return getSnapshotStore().findArchivedTransactionHistory();
    }

    public List<ObjectSnapshot> findArchivedTransactionSnapshots(String resourceId, String phase) {
        install();
        return getSnapshotStore().findArchivedTransactionHistory(null, resourceId, phase);
    }

    public List<ObjectSnapshot> findArchivedTransactionSnapshots(String traceId, String resourceId, String phase) {
        install();
        return getSnapshotStore().findArchivedTransactionHistory(traceId, resourceId, phase);
    }

    public List<ObjectSnapshot> findArchivedTransactionSnapshotsByTrace(String traceId) {
        return findArchivedTransactionSnapshots(traceId, null, null);
    }

    public List<ObjectSnapshot> findArchivedTransactionSnapshotsByResource(String resourceId) {
        return findArchivedTransactionSnapshots(resourceId, null);
    }

    public List<ObjectSnapshot> findArchivedTransactionSnapshotsByPhase(String phase) {
        return findArchivedTransactionSnapshots(null, phase);
    }

    public List<ObjectSnapshot> findTransactionSnapshotsByResource(String resourceId) {
        return findTransactionSnapshots(resourceId, null);
    }

    public List<ObjectSnapshot> findTransactionSnapshotsByPhase(String phase) {
        return findTransactionSnapshots(null, phase);
    }

    public Optional<ObjectSnapshot> findTransactionSnapshot(String traceId) {
        install();
        return getSnapshotStore().find("TransactionSnapshot", traceId);
    }

    public int pruneTransactionSnapshotsBefore(Instant cutoff) {
        install();
        return getSnapshotStore().pruneTransactionHistoryBefore(cutoff);
    }

    public int archiveTransactionSnapshotsBefore(Instant cutoff) {
        install();
        return getSnapshotStore().archiveTransactionHistoryBefore(cutoff);
    }

    public int archiveTransactionSnapshotsBefore(String resourceId, Instant cutoff) {
        install();
        return getSnapshotStore().archiveTransactionHistoryBefore(resourceId, cutoff);
    }

    public int pruneArchivedTransactionSnapshotsBefore(Instant cutoff) {
        install();
        return getSnapshotStore().pruneArchivedTransactionHistoryBefore(cutoff);
    }

    public int pruneArchivedTransactionSnapshotsBefore(String resourceId, Instant cutoff) {
        install();
        return getSnapshotStore().pruneArchivedTransactionHistoryBefore(resourceId, cutoff);
    }

    public int retainLatestTransactionSnapshots(String traceId, int keepLatest) {
        install();
        return getSnapshotStore().retainLatestTransactionHistory(traceId, keepLatest);
    }

    public void clearObjectSnapshots() {
        install();
        getSnapshotStore().clear();
    }

    public void saveObjectSnapshot(String objectType, String objectId, Object object) {
        install();
        getRepository().save(objectType, objectId, object);
    }

    public List<ProvisionResponse> provisionQuantumObject(
            String objectId, Map<String, ?> initialValues) {
        install();
        if (!(physicalRuntime.getQuantumAccessAdapter()
                instanceof SettlementQuantumAccessAdapter adapter)) {
            throw new IllegalStateException(
                    "Runtime quantum access adapter does not support QService provisioning.");
        }
        return adapter.provisionObject(objectId, initialValues);
    }

    public JdbcQuantumJournalStore getQuantumJournalStore() {
        return physicalRuntime.getQuantumJournalStore();
    }

    public JdbcBusinessIdempotencyStore getIdempotencyStore() {
        return physicalRuntime.getIdempotencyStore();
    }

    public JdbcSagaLogStore getSagaLogStore() {
        return physicalRuntime.getSagaLogStore();
    }





    public LocalPhysicalRuntime getPhysicalRuntime() {
        return physicalRuntime;
    }

    public GeneratedServiceRuntime getGeneratedServiceRuntime() {
        return generatedServiceRuntime;
    }

    public JdbcObjectSnapshotStore getSnapshotStore() {
        return generatedServiceRuntime.getSnapshotStore();
    }

    public ObjectRepository getRepository() {
        return generatedServiceRuntime.getRepository();
    }

    public JsonObjectSnapshotRepository getObjectRepository() {
        return generatedServiceRuntime.getObjectRepository();
    }

    private static String stripLeadingSlash(String resourceName) {
        return resourceName != null && resourceName.startsWith("/")
                ? resourceName.substring(1)
                : resourceName;
    }

    private static String addLeadingSlash(String resourceName) {
        return resourceName != null && !resourceName.startsWith("/")
                ? "/" + resourceName
                : resourceName;
    }
}
