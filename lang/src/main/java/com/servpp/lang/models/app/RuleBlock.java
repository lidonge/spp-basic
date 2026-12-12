package com.servpp.lang.models.app;

import com.servpp.lang.models.IAnnotation;
import com.servpp.lang.models.IComponent;
import com.servpp.lang.models.IContainer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * @author lidong@date 2023-11-21@version 1.0
 */
public class RuleBlock {
    private final List<AppForm> forms = new ArrayList<>();
    private final Map<String, List<AppForm.Item>> formHeaders = new java.util.LinkedHashMap<>();
    public List<AppForm> getForms() { return forms; }
    public Map<String, List<AppForm.Item>> getFormHeaders() { return formHeaders; }

    private final Map<String, BlankPolicy> blankPolicies = new java.util.LinkedHashMap<>();
    public Map<String, BlankPolicy> getBlankPolicies() { return blankPolicies; }

    private StringCollation stringCollation;
    public StringCollation getStringCollation() { return stringCollation; }
    public void setStringCollation(StringCollation value) { stringCollation = value; }

    private String scenarioPath;
    /** {@code straight} generates the straight-line LOCAL scenario path where a scenario qualifies; null/{@code generic} (the kill switch) does not. */
    public boolean isStraightScenarioPath() { return "straight".equals(scenarioPath) || isDirectScenarioPath(); }
    /**
     * {@code direct} adds to {@code straight} the direct scenario body: a scenario whose every step is a check, a key
     * read (also from another domain of the deployment), a plain calculate, a branch, or a LOCAL transaction of inserts,
     * upserts and fixed-amount quantum updates runs as typed code on one connection; any other scenario keeps the
     * generic body.
     */
    public boolean isDirectScenarioPath() { return "direct".equals(scenarioPath); }
    public void setScenarioPath(String mode) {
        if (!mode.equals("generic") && !mode.equals("straight") && !mode.equals("direct"))
            throw new IllegalArgumentException("scenarioPath must be generic, straight or direct");
        if (scenarioPath != null) throw new IllegalArgumentException("Duplicate scenarioPath policy");
        scenarioPath = mode;
    }

    private final Map<String, Boolean> systemServiceSwitches = new java.util.LinkedHashMap<>();
    public boolean isSystemServiceEnabled(String name) { return systemServiceSwitches.getOrDefault(name, true); }
    public void setSystemServiceEnabled(String name, boolean enabled) {
        if (!Set.of("idempotency", "duplicateGuard", "propertyTracking", "partialUpdate", "optimisticConcurrency").contains(name))
            throw new IllegalArgumentException("Unknown system service " + name);
        if (systemServiceSwitches.putIfAbsent(name, enabled) != null)
            throw new IllegalArgumentException("Duplicate " + name + " policy");
    }
    public boolean isPropertyTracking() { return isSystemServiceEnabled("propertyTracking"); }
    public void setPropertyTracking(boolean enabled) {
        setSystemServiceEnabled("propertyTracking", enabled);
    }

    private final List<ServiceSchedule> schedules = new ArrayList<>();
    public List<ServiceSchedule> getSchedules() { return schedules; }

    public record GroupValue(String group, String type, String owner, String key) { }
    private final List<GroupValue> groupValues = new ArrayList<>();
    public List<GroupValue> getGroupValues() { return groupValues; }

    public record DecimalRepresentation(int precision, int scale, boolean wide) {
        public DecimalRepresentation {
            // 19 digits for long: the whole 64-bit range (per-field storage only, see declareFieldStorage)
            if (precision < 1 || precision > (wide ? 38 : 19) || scale < 0 || scale > precision)
                throw new IllegalArgumentException("Decimal dimensions do not fit the declared representation.");
        }
    }

    private DecimalRepresentation decimalDefault;
    private final Map<List<Integer>, DecimalRepresentation> decimalRepresentations = new HashMap<>();

    public DecimalRepresentation getDecimalDefault() { return decimalDefault; }

    public DecimalRepresentation decimalRepresentation(int precision, int scale) {
        return decimalRepresentations.get(List.of(precision, scale));
    }

    /**
     * A-313: per-field 64-bit storage chosen by the APP ({@code decimal Type.field, ... as long(P,S);}). The business
     * declaration is unchanged; the hosted code stores the field as one long at scale S and rejects any value that
     * does not fit P digits at that scale, or that would need rounding there, with DECIMAL_OVERFLOW. P = 19 means
     * the whole long range (|unscaled| < 2^63 - 1).
     */
    private final Map<String, DecimalRepresentation> fieldStorage = new java.util.LinkedHashMap<>();

    public DecimalRepresentation fieldStorage(String type, String field) { return fieldStorage.get(type + "." + field); }

    public Map<String, DecimalRepresentation> getFieldStorage() { return fieldStorage; }

    public void declareFieldStorage(String field, DecimalRepresentation representation) {
        if (representation.wide()) throw new IllegalArgumentException("Per-field decimal storage must be long.");
        if (field.chars().filter(c -> c == '.').count() != 1)
            throw new IllegalArgumentException("Per-field decimal storage names Type.field: " + field);
        if (fieldStorage.putIfAbsent(field, representation) != null)
            throw new IllegalArgumentException("Duplicate decimal storage for " + field + ".");
    }

    /** Explicit hosted-runtime options ({@code hosted.<area>.<name> = value;}), checked by the hosted generator. */
    private final Map<String, String> hostedSettings = new java.util.LinkedHashMap<>();

    public Map<String, String> getHostedSettings() { return hostedSettings; }

    public void declareHostedSetting(String key, String value) {
        if (key.startsWith("hosted.rows."))
            throw new IllegalArgumentException("APP setting " + key + " has been removed. Use bind Type rows implementation with columns and capacity.");
        if (hostedSettings.putIfAbsent(key, value) != null) throw new IllegalArgumentException("Duplicate APP setting " + key + ".");
    }

    public void declareDecimal(DecimalRepresentation representation, boolean defaultType) {
        if (!representation.wide() && representation.precision() > 18)
            throw new IllegalArgumentException("Decimal dimensions do not fit the declared representation.");
        if (defaultType) {
            if (decimalDefault != null) throw new IllegalArgumentException("Duplicate default decimal representation.");
            decimalDefault = representation;
        } else if (decimalRepresentations.putIfAbsent(List.of(representation.precision(), representation.scale()),
                representation) != null) {
            throw new IllegalArgumentException("Duplicate decimal representation for these dimensions.");
        }
    }

    private final List<PushGroup> pushGroups = new ArrayList<>();
    private final Map<String, String> pushRollbackChecks = new java.util.LinkedHashMap<>();
    public Map<String, String> getPushRollbackChecks() { return pushRollbackChecks; }

    private final java.util.Set<String> ringArrays = new java.util.LinkedHashSet<>();
    public java.util.Set<String> getRingArrays() { return ringArrays; }

    /** A collection bound to a library or user class: APP {@code bind Type.field implementation "cls" { k: "v"; }}. */
    public record CollectionBinding(String implementation, Map<String, String> params) {
        /** {@code cls;key=value;...}, the form spp.lib.CollectionBinding.of turns into a configured collection. */
        public String descriptor() {
            var out = new StringBuilder(implementation);
            params.forEach((key, value) -> out.append(';').append(key).append('=').append(value));
            return out.toString();
        }
    }
    private final Map<String, CollectionBinding> collectionBindings = new java.util.LinkedHashMap<>();
    public Map<String, CollectionBinding> getCollectionBindings() { return collectionBindings; }

    /** The row fields and capacity a bound row store reports after it has validated its own parameters. */
    public record RowLayout(List<String> columns, int capacity) { }

    /** A bound row store: the class and its opaque parameters. The class describes its own layout. */
    public record RowBinding(String implementation, Map<String, String> params) {
        /** {@code cls;key=value;...}, the form the host turns into a configured store (spp.lib.LongRowStore.create). */
        public String descriptor() {
            var out = new StringBuilder(implementation);
            params.forEach((key, value) -> out.append(';').append(key).append('=').append(value));
            return out.toString();
        }

        /** Instantiates and configures the class (it must be on the compiler classpath) and asks it for its layout. */
        public RowLayout layout() {
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            try {
                Class<?> type = Class.forName(implementation, true, loader != null ? loader : RuleBlock.class.getClassLoader());
                Object store = type.getDeclaredConstructor().newInstance();
                type.getMethod("configure", Map.class).invoke(store, params);
                @SuppressWarnings("unchecked") List<String> columns = (List<String>) type.getMethod("columns").invoke(store);
                int capacity = (Integer) type.getMethod("capacity").invoke(store);
                return new RowLayout(List.copyOf(columns), capacity);
            } catch (java.lang.reflect.InvocationTargetException failure) {
                throw new IllegalArgumentException(implementation + ": " + failure.getCause().getMessage());
            } catch (ReflectiveOperationException | ClassCastException failure) {
                throw new IllegalArgumentException(implementation + " cannot describe its row layout: it must be on the compiler classpath,"
                        + " have a public no-argument constructor and implement spp.lib.LongRowStore (" + failure + ")");
            }
        }
    }
    private final Map<String, RowBinding> rowBindings = new java.util.LinkedHashMap<>();
    public Map<String, RowBinding> getRowBindings() { return java.util.Collections.unmodifiableMap(rowBindings); }

    public void bindRows(String owner, CollectionBinding binding) {
        if (!javax.lang.model.SourceVersion.isName(binding.implementation()) || !binding.implementation().contains("."))
            throw new IllegalArgumentException("Row binding for " + owner + " requires a qualified implementation class name.");
        for (var entry : binding.params().entrySet())
            if (entry.getKey().matches(".*[;=].*") || entry.getValue().indexOf(';') >= 0)
                throw new IllegalArgumentException("Row binding for " + owner + " parameter " + entry.getKey() + " must not contain ';' or '='.");
        if (rowBindings.putIfAbsent(owner, new RowBinding(binding.implementation(), binding.params())) != null)
            throw new IllegalArgumentException("Duplicate row binding for " + owner);
    }

    public List<PushGroup> getPushGroups() { return pushGroups; }

    private com.servpp.lang.models.SppSourcePosition strictPushdown;
    public com.servpp.lang.models.SppSourcePosition getStrictPushdown() { return strictPushdown; }
    public void setStrictPushdown(com.servpp.lang.models.SppSourcePosition position) { strictPushdown = position; }

    private final List<com.servpp.lang.models.PushdownCompiler.Declaration> pushdowns = new ArrayList<>();
    public List<com.servpp.lang.models.PushdownCompiler.Declaration> getPushdowns() { return pushdowns; }

    private final Map<String, AppSerialRule> serialRules = new java.util.LinkedHashMap<>();
    public Map<String, AppSerialRule> getSerialRules() { return serialRules; }
    private AppSerialRule currentSerialRule;
    public AppSerialRule getCurrentSerialRule() { return currentSerialRule; }
    public void setCurrentSerialRule(AppSerialRule rule) { currentSerialRule = rule; }

    private final TechnicalServices technicalServices = new TechnicalServices();
    public TechnicalServices getTechnicalServices() { return technicalServices; }
    private final Map<String, DomainRoute> domainRoutes = new java.util.LinkedHashMap<>();
    public Map<String, DomainRoute> getDomainRoutes() { return domainRoutes; }

    private final Map<String, Map<String, DeploymentEnvironment>> deploymentEnvironments = new java.util.LinkedHashMap<>();
    public Map<String, Map<String, DeploymentEnvironment>> getDeploymentEnvironments() { return deploymentEnvironments; }
    private String deploymentEnvironment;
    private String deploymentTransactionMode;
    private String deploymentQuantumSystem;
    private String deploymentQuantumResource;
    public String getDeploymentEnvironment() { return deploymentEnvironment; }
    public String getDeploymentTransactionMode() { return deploymentTransactionMode; }
    public String getDeploymentQuantumSystem() { return deploymentQuantumSystem; }
    public String getDeploymentQuantumResource() { return deploymentQuantumResource; }
    public void selectDeployment(String environment, String mode, String quantumSystem, String quantumResource) {
        if (deploymentEnvironment != null && (!deploymentEnvironment.equals(environment)
                || !java.util.Objects.equals(deploymentTransactionMode, mode)
                || !java.util.Objects.equals(deploymentQuantumSystem, quantumSystem)
                || !java.util.Objects.equals(deploymentQuantumResource, quantumResource)))
            throw new IllegalArgumentException("Conflicting deployment contract");
        deploymentEnvironment = environment; deploymentTransactionMode = mode;
        deploymentQuantumSystem = quantumSystem; deploymentQuantumResource = quantumResource;
    }
    private String ordinaryUpdates;
    private String deploymentOrdinaryUpdates;
    public boolean isParallelOrdinaryUpdates() { return "PARALLEL".equals(deploymentOrdinaryUpdates == null ? ordinaryUpdates : deploymentOrdinaryUpdates); }
    public void setOrdinaryUpdates(String value) {
        if (ordinaryUpdates != null) throw new IllegalArgumentException("Duplicate ordinaryUpdates policy");
        ordinaryUpdates = value;
    }
    public void selectOrdinaryUpdates(String value) {
        if (deploymentOrdinaryUpdates != null && !deploymentOrdinaryUpdates.equals(value))
            throw new IllegalArgumentException("Conflicting deployment ordinaryUpdates policy");
        deploymentOrdinaryUpdates = value;
    }
    private String defaultUpdateMode;
    private String defaultUpdateResource;
    public boolean hasTransactionPolicy() { return defaultUpdateMode != null; }
    public String getDefaultUpdateMode() { return defaultUpdateMode; }
    public String getDefaultUpdateResource() { return defaultUpdateResource; }
    public void setDefaultUpdateTransaction(String mode, String resource) {
        defaultUpdateMode = mode; defaultUpdateResource = resource;
    }
    private final Map<String,String> requestPolicies = new java.util.LinkedHashMap<>();
    public Map<String,String> getRequestPolicies() { return requestPolicies; }
    private final ReplyFormats replyFormats = new ReplyFormats();
    public ReplyFormats getReplyFormats() { return replyFormats; }

    private String defaultLocale;
    private List<String> supportedLocales = List.of();
    private final Map<String, Map<String,String>> constantTranslations = new java.util.LinkedHashMap<>();
    public String getDefaultLocale() { return defaultLocale; }
    public void setDefaultLocale(String locale) { defaultLocale = locale; }
    public List<String> getSupportedLocales() { return supportedLocales; }
    public void setSupportedLocales(List<String> locales) { supportedLocales = List.copyOf(locales); }
    public Map<String, Map<String,String>> getConstantTranslations() { return constantTranslations; }
    private final Map<String, List<String>> applicationDeployments = new java.util.LinkedHashMap<>();
    private final List<RolePlay> rolePlays = new ArrayList<>();
    public List<RolePlay> getRolePlays() { return rolePlays; }
    private final List<LocalServiceBinding> localServiceBindings = new ArrayList<>();
    public Map<String, List<String>> getApplicationDeployments() { return applicationDeployments; }
    public List<LocalServiceBinding> getLocalServiceBindings() { return localServiceBindings; }
    private final Map<String, ExampleFault> exampleFaults = new HashMap<>();
    public Map<String, ExampleFault> getExampleFaults() { return exampleFaults; }
    private final Map<String, ExampleBarrier> exampleBarriers = new HashMap<>();
    public Map<String, ExampleBarrier> getExampleBarriers() { return exampleBarriers; }
    private final Map<String, ExampleRestart> exampleRestarts = new HashMap<>();
    public Map<String, ExampleRestart> getExampleRestarts() { return exampleRestarts; }
    private final Map<String, ExampleJdbcFault> exampleJdbcFaults = new HashMap<>();
    public Map<String, ExampleJdbcFault> getExampleJdbcFaults() { return exampleJdbcFaults; }

    private final List<String> invalidWebActions = new ArrayList<>();
    public List<String> getInvalidWebActions() { return invalidWebActions; }
    private final List<String> webServiceNames = new ArrayList<>();
    private final List<String> webStartupNames = new ArrayList<>();
    public List<String> getWebServiceNames() { return webServiceNames; }
    public List<String> getWebStartupNames() { return webStartupNames; }
    private final List<String> exampleServiceNames = new ArrayList<>();

    public List<String> getExampleServiceNames() { return exampleServiceNames; }

    List<AppHeader> headers = new ArrayList<>();
    List<AppMapper> appMappers = new ArrayList<>();
    AppPrimaryKeys appPrimaryKeys = new AppPrimaryKeys();
    AppScope appScope = new AppScope();
    AppServices appServices = new AppServices();
    List<AppTables> appTables = new ArrayList<>();
    List<AppPhysicalBackend> appPhysicalBackends = new ArrayList<>();
    List<AppRemoteAdapter> appRemoteAdapters = new ArrayList<>();
    List<AppRepositoryAdapter> appRepositoryAdapters = new ArrayList<>();
    List<AppQuantumStore> appQuantumStores = new ArrayList<>();
    List<AppQuantumStoreAdapter> appQuantumStoreAdapters = new ArrayList<>();
    List<NumericBinding> numericBindings = new ArrayList<>();

    public List<NumericBinding> getNumericBindings() { return numericBindings; }

    Map<String, String> physicalConfiguration = new HashMap<>();
    Map<String, AppTable> allTables = new HashMap();
    Set<String> duplicateTableNames = new LinkedHashSet<>();
    Set<String> duplicateMapperNames = new LinkedHashSet<>();
    Set<String> duplicatePhysicalBackendNames = new LinkedHashSet<>();
    Set<String> duplicateRemoteAdapterNames = new LinkedHashSet<>();
    Set<String> duplicateRepositoryAdapterNames = new LinkedHashSet<>();
    Set<String> duplicateQuantumStoreNames = new LinkedHashSet<>();
    Set<String> duplicateQuantumStoreAdapterNames = new LinkedHashSet<>();
    Set<String> duplicatePhysicalConfigurationKeys = new LinkedHashSet<>();

    List<AnnotationDefine> currentLineAnns;
    IAnnotation currentAnnotatable;
    IContainer appAnnotations = new IContainer() {
        @Override
        public void _add(IComponent component) {
            appAnnotationList.add((AppAnnotation) component);
        }

        @Override
        public boolean isContains(IComponent component) {
            return appAnnotationList.contains(component);
        }

        @Override
        public IContainer getParent() {
            return null;
        }

        @Override
        public void setParent(IContainer parent) {

        }
    };
    List<AppAnnotation> appAnnotationList = new ArrayList<>();

    public Map<String, AppTable> getAllTables() {
        return allTables;
    }

    public void addDuplicateTableName(String tableName) {
        duplicateTableNames.add(tableName);
    }

    /** Where a duplicated table is declared: the first declaration and the redeclaration. */
    private final Map<String, String> duplicateTableLocations = new LinkedHashMap<>();
    public void addDuplicateTableName(String tableName, String firstLocation, String duplicateLocation) {
        duplicateTableNames.add(tableName);
        duplicateTableLocations.putIfAbsent(tableName, firstLocation + " and " + duplicateLocation);
    }
    public String getDuplicateTableLocations(String tableName) {
        return duplicateTableLocations.get(tableName);
    }

    public Set<String> getDuplicateTableNames() {
        return duplicateTableNames;
    }

    public void setAllTables(Map<String, AppTable> allTables) {
        this.allTables = allTables;
    }

    public IAnnotation getCurrentAnnotatable() {
        return currentAnnotatable;
    }

    public void setCurrentAnnotatable(IAnnotation currentAnnotatable) {
        this.currentAnnotatable = currentAnnotatable;
    }

    public void addLineAnn(AnnotationDefine lineAnn) {
        if(currentLineAnns == null)
            currentLineAnns = new ArrayList<>();
        currentLineAnns.add(lineAnn);
    }

    public void clearLineAnn(){
        currentLineAnns = null;
    }

    public List<AnnotationDefine> getCurrentLineAnns() {
        return currentLineAnns;
    }

    public void setCurrentLineAnns(List<AnnotationDefine> currentLineAnns) {
        this.currentLineAnns = currentLineAnns;
    }

    public List<AppTables> getAppTables() {
        return appTables;
    }

    public List<AppAnnotation> getAppAnnotationList() {
        return appAnnotationList;
    }

    public IContainer getAppAnnotations() {
        return appAnnotations;
    }

    public AppServices getAppServices() {
        return appServices;
    }

    public List<AppMapper> getAppMappers() {
        return appMappers;
    }

    public List<AppPhysicalBackend> getAppPhysicalBackends() {
        return appPhysicalBackends;
    }

    public void addPhysicalBackend(AppPhysicalBackend backend) {
        for (AppPhysicalBackend existing : appPhysicalBackends) {
            if (existing.getName().equals(backend.getName())) {
                duplicatePhysicalBackendNames.add(backend.getName());
                break;
            }
        }
        appPhysicalBackends.add(backend);
    }

    public Set<String> getDuplicatePhysicalBackendNames() {
        return duplicatePhysicalBackendNames;
    }

    public Map<String, String> getPhysicalConfiguration() {
        return physicalConfiguration;
    }

    public void putPhysicalConfiguration(String key, String value) {
        if (physicalConfiguration.containsKey(key)) {
            duplicatePhysicalConfigurationKeys.add(key);
        }
        physicalConfiguration.put(key, value);
    }

    public Set<String> getDuplicatePhysicalConfigurationKeys() {
        return duplicatePhysicalConfigurationKeys;
    }

    public List<AppRemoteAdapter> getAppRemoteAdapters() {
        return appRemoteAdapters;
    }

    public void addRemoteAdapter(AppRemoteAdapter adapter) {
        for (AppRemoteAdapter existing : appRemoteAdapters) {
            if (existing.getName().equals(adapter.getName())) {
                duplicateRemoteAdapterNames.add(adapter.getName());
                break;
            }
        }
        appRemoteAdapters.add(adapter);
    }

    public Set<String> getDuplicateRemoteAdapterNames() {
        return duplicateRemoteAdapterNames;
    }

    public List<AppRepositoryAdapter> getAppRepositoryAdapters() {
        return appRepositoryAdapters;
    }

    public void addRepositoryAdapter(AppRepositoryAdapter adapter) {
        for (AppRepositoryAdapter existing : appRepositoryAdapters) {
            if (existing.getName().equals(adapter.getName())) {
                duplicateRepositoryAdapterNames.add(adapter.getName());
                break;
            }
        }
        appRepositoryAdapters.add(adapter);
    }

    public Set<String> getDuplicateRepositoryAdapterNames() {
        return duplicateRepositoryAdapterNames;
    }

    public List<AppQuantumStore> getAppQuantumStores() {
        return appQuantumStores;
    }

    public void addQuantumStore(AppQuantumStore store) {
        for (AppQuantumStore existing : appQuantumStores) {
            if (existing.getName().equals(store.getName())) {
                duplicateQuantumStoreNames.add(store.getName());
                break;
            }
        }
        appQuantumStores.add(store);
    }

    public Set<String> getDuplicateQuantumStoreNames() {
        return duplicateQuantumStoreNames;
    }

    public List<AppQuantumStoreAdapter> getAppQuantumStoreAdapters() {
        return appQuantumStoreAdapters;
    }

    public void addQuantumStoreAdapter(AppQuantumStoreAdapter adapter) {
        for (AppQuantumStoreAdapter existing : appQuantumStoreAdapters) {
            if (existing.getName().equals(adapter.getName())) {
                duplicateQuantumStoreAdapterNames.add(adapter.getName());
                break;
            }
        }
        appQuantumStoreAdapters.add(adapter);
    }

    public Set<String> getDuplicateQuantumStoreAdapterNames() {
        return duplicateQuantumStoreAdapterNames;
    }

    public String addMapper(AppMapper appMapper){
        for (AppMapper existing : appMappers) {
            if (existing.getName().equals(appMapper.getName())) {
                duplicateMapperNames.add(appMapper.getName());
                appMappers.add(appMapper);
                return "Duplicate mapper " + appMapper.getName();
            }
        }
        appMappers.add(appMapper);
        return null;
    }

    public Set<String> getDuplicateMapperNames() {
        return duplicateMapperNames;
    }

    public String addAppHeader(AppHeader appHeader){
        AppHeader header = searchAppHeader(appHeader);
        if(header != null) {
            if(!header.isTemp()){
                return "Duplicate header " + appHeader.getName();
            }
            headers.remove(header);
        }
        headers.add(appHeader);
        return null;
    }
    public AppHeader newOrExistAppHeader(String name) {
        AppHeader header = new AppHeader();
        header.setName(name);
        AppHeader exist = searchAppHeader(header);
        if(exist != null){
            header = exist;
        }else{
            header.setTemp(true);
            addAppHeader(header);
        }
        return header;
    }

    public AppHeader searchAppHeader(AppHeader appHeader) {
        return (AppHeader) appHeader.searchAppHeader(headers, appHeader);
    }

    public String addPrimaryKey(String qualifiedName, SppFieldReference key){
        return appPrimaryKeys.addKey(qualifiedName,key);
    }
    public List<AppHeader> getHeaders() {
        return headers;
    }

    public AppPrimaryKeys getPrimaryKeys() {
        return appPrimaryKeys;
    }

    public AppScope getAppScope() {
        return appScope;
    }

    @Override
    public String toString() {
        return "RuleBlock{" +
                "headers=" + headers +
                ", appMappers=" + appMappers +
                ", primaryKeys=" + appPrimaryKeys +
                ", appScope=" + appScope +
                '}';
    }
}
