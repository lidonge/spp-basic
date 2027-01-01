package com.servpp.sdk.basic;

import static com.servpp.service.runtime.AppDdlCatalog.RoleStorage.*;

import com.servpp.service.repository.SqlIdentifiers;
import com.servpp.lang.models.*;
import com.servpp.lang.emit.native_.InterceptEmit;
import com.servpp.lang.models.app.AppHeader;
import com.servpp.lang.models.app.ApiRejections;
import com.servpp.lang.models.app.AppTable;
import com.servpp.lang.models.app.BlankPolicy;
import com.servpp.lang.models.app.InterfaceDeclarations;
import com.servpp.lang.models.app.LocalServiceBinding;
import com.servpp.lang.models.app.NumericBinding;
import com.servpp.lang.models.app.ReplyFormats;
import com.servpp.lang.models.app.RepositoryHydrationRule;
import com.servpp.lang.models.app.RepositoryQueryPath;
import com.servpp.lang.models.app.RolePlay;
import com.servpp.lang.models.app.expr.*;
import com.servpp.sdk.CompilationException;

import javax.lang.model.SourceVersion;
import java.io.IOException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.servpp.lang.general.IConstance.ScenarioType.serial;
import static com.servpp.lang.general.IConstance.ScenarioType.parallel;
import static com.servpp.lang.general.IConstance.ServiceType.*;
import static com.servpp.sdk.basic.SpringProjectEmitter.unsupported;
import com.servpp.sdk.basic.ResourceRoutes.RestFact;

final class SpringDomainEmitter {
    private static final String REVISION_COLUMN = "\"SPP_REVISION\"";
    private static final String INVOCATION_TRACE_TYPE = "com.servpp.service.technical.InvocationTraceService";
    private final SpringProjectEmitter project;
    private final SppDomain domain;
    private final String pkg;
    private final List<SppScenario> scenarios;
    private final Map<String, Table> tables = new LinkedHashMap<>();
    private final Map<SppService, List<PersistenceWrite>> persistenceWrites = new LinkedHashMap<>();
    private final Map<SppService, List<BoundQuery>> boundQueries = new LinkedHashMap<>();
    private final Map<SppService, List<RepositoryQuery>> repositoryQueries = new LinkedHashMap<>();
    private final Map<UniqueLookup, String> uniqueLookups = new LinkedHashMap<>();
    private final Set<Table> transferSources = new HashSet<>();
    private Set<String> updateMergeTables;
    private final Set<Column> encodedText = new HashSet<>();
    private final LinkedHashSet<SppService> atomics = new LinkedHashSet<>();
    private final Set<AppHeader> inputHeaders = new LinkedHashSet<>();
    private final Map<String, String> localServices = new TreeMap<>();
    private boolean testService;
    private final Map<String, String> scenarioRequests = new HashMap<>();
    private final Map<String, ServiceClass> serviceClasses = new LinkedHashMap<>();
    private final List<String> testImports = new ArrayList<>();
    private final Map<String, String> unitOwners = new HashMap<>();
    private final Set<String> tracedUnits = new HashSet<>();
    private final Set<String> statefulUnits = new HashSet<>();
    // Unit plans of quantum updates other than one transfer: service name to the attribute of each scalar participant
    // balance its legs move (participant path such as buyer.wallet to Buyer.wallet).
    private final Map<String, Map<String, SpringTestEmitter.UnitPosition>> unitPlans = new HashMap<>();
    private final Map<SppService, String> atomicBodies = new IdentityHashMap<>();
    private final Map<SppScenario, Boolean> revisionTracking = new IdentityHashMap<>();
    private final Set<SppService> loweringRules = Collections.newSetFromMap(new IdentityHashMap<>());
    private SpringDomainEmitter production;
    private final Map<String, StringBuilder> storage = new LinkedHashMap<>();
    /** The store whose operation is being emitted (its member collection shapes become fields of it), else null. */
    private String memberStore;
    private final Set<String> memberShapes = new HashSet<>();
    private final Map<String, StringBuilder> scenarioStages = new LinkedHashMap<>();
    private final Map<String, StringBuilder> settlements = new LinkedHashMap<>();
    private final Map<String, Boolean> storedOperations = new HashMap<>();
    /** The method name of each stored operation (see emitStorageCall), and the signatures already taken. */
    private final Map<String, String> storedMethods = new HashMap<>();
    private final Set<String> storedSignatures = new HashSet<>();
    private int queryOrdinal;

    SpringDomainEmitter(SpringProjectEmitter project, SppDomain domain, String basePackage) throws CompilationException {
        this.project = project;
        this.domain = domain;
        this.pkg = basePackage + "." + identifier(domain.getName());
        updateMergeTables = InterfaceDeclarations.updateMergeTables(domain);
        scenarios = domain.getMapsOfClass().values().stream().filter(SppScenario.class::isInstance)
                .map(SppScenario.class::cast).filter(SppScenario::isReal)
                .sorted(Comparator.comparing(SppScenario::getFuncName)).toList();
    }

    int scenarioCount() {
        return scenarios.size();
    }

    void prepareTables(Set<String> physicalTables) throws CompilationException {
        if (!updateMergeTables.isEmpty()) {
            // An APP key never makes the same S++ fail to compile (F2): a distributed target has no local JDBC merge.
            if (project.distributedClaimed()) {
                System.err.println("warning: " + domain.getName() + ": APP @updateMerge is ignored: it applies to the local "
                        + "Spring JDBC target only");
                updateMergeTables = Set.of();
            } else project.useUpdateMerge();
        }
        for (var appTable : new TreeMap<>(domain.getRuleBlock().getAllTables()).values()) {
            project.lower(domain.getName() + " table " + appTable.getName(), () -> {
                var table = table(appTable);
                if (!physicalTables.add(table.name()))
                    throw unsupported("multiple bindings for physical table " + table.name());
                if (tables.putIfAbsent(table.model().getName(), table) != null)
                    throw unsupported("multiple tables for " + table.model().getName());
            });
        }
    }

    void collectIdentifiers(Set<String> identifiers) {
        for (var table : tables.values()) {
            identifiers.add(table.name().replace("\"", ""));
            for (var column : table.columns()) identifiers.add(column.name().replace("\"", ""));
        }
    }

    void emitMappers(StringBuilder schema) throws IOException, CompilationException {
        for (var member : MemberStorage.played(domain))
            member.ddl().forEach(sql -> schema.append(sql).append(";\n"));
        for (var table : tables.values()) {
            project.lower(domain.getName() + "." + table.name(), () -> emitMapper(table, schema));
            for (var field : table.model().getSppFieldList())
                if (field.memberStorage() != null) field.memberStorage().ddl().forEach(sql -> schema.append(sql).append(";\n"));
        }
    }

    void emit() throws IOException, CompilationException {
        validateDomain();
        for (var unit : new TreeMap<>(domain.getMapsOfClass()).values()) {
            if (unit instanceof SppService service && needsExplicitPersistence(service))
                project.lower(domain.getName() + "." + service.getFuncName(),
                        () -> persistenceWrites.put(service, persistenceWrites(service)));
        }

        for (var table : domain.getRuleBlock().getAllTables().values()) {
            var direct = table.getPrimaryKeys().stream().map(key -> key.getObjectPath())
                    .filter(path -> !path.contains(".") && table.getEntity().getField(path) != null
                            && table.getEntity().getField(path).getType().getType() == null).toList();
            if (!direct.isEmpty()) {
                table.getEntity().setIdentityPaths(direct);
                if (domain.getSppClass(table.getEntity().getName()) instanceof SppClass businessModel)
                    businessModel.setIdentityPaths(direct);
            }
        }

        emitService();
        emitBoundQueryResources();
        for (var unit : new TreeMap<>(domain.getMapsOfClass()).values()) {
            if (unit instanceof SppClass model && !(unit instanceof SppService)
                    && model.isReal() && !model.isSystemBuiltin() && model.getType() != null)
                project.lower(domain.getName() + "." + model.getName(), () -> emitModel(model));
            if (unit instanceof SppEnum enumeration && enumeration.isReal())
                project.lower(domain.getName() + "." + enumeration.getName(), () -> emitEnum(enumeration));
        }
        if (scenarios.stream().anyMatch(SppScenario::isUsesSystemResult)) {
            emitModel((SppClass) domain.getSppClass("ResultInfo"));
            emitModel((SppClass) domain.getSppClass("FailureInfo"));
        }
        for (var header : inputHeaders)
            project.lower(domain.getName() + "." + header.getName(), () -> emitInputHeader(header));
        project.lower(domain.getName() + " web", this::emitWeb);
        project.lower(domain.getName() + " startup", this::emitStartup);
    }

    void emitTestService() throws IOException, CompilationException {
        var variant = new SpringDomainEmitter(project, domain, project.basePackage());
        variant.testService = true;
        variant.production = this;
        variant.tables.putAll(tables);
        variant.persistenceWrites.putAll(persistenceWrites);
        variant.boundQueries.putAll(boundQueries);
        variant.emitService();
        testImports.addAll(variant.testImports);
        unitOwners.putAll(variant.unitOwners);
        tracedUnits.addAll(variant.tracedUnits);
        statefulUnits.addAll(variant.statefulUnits);
        unitPlans.putAll(variant.unitPlans);
    }

    Stream<String> testServiceImports() {
        return testImports.stream();
    }

    String unitOwner(SppService service) {
        return unitOwners.get(service.getFuncName());
    }

    boolean unitNeedsTrace(SppService service) {
        return tracedUnits.contains(service.getFuncName());
    }

    Map<String, SpringTestEmitter.UnitPosition> unitPlan(SppService service) {
        return unitPlans.get(service.getFuncName());
    }

    boolean singleTransfer(SppService service) {
        var body = service.getDeclaredJavaStatements();
        return body.size() == 1 && body.getFirst() instanceof QuantumTransferStatement;
    }

    boolean unitNeedsWork(SppService service) {
        return service.isImplicitParticipantCrud() || statefulUnits.contains(service.getFuncName());
    }

    static String scenarioClass(String name) {
        return upper(name) + "Service";
    }

    private String providersClass() {
        return providersClass(domain.getName());
    }

    private static String providersClass(String domain) {
        return upper(domain) + "Providers";
    }

    private boolean isUnitService(SppService service) {
        if (!testService || !project.isUnitService(domain.getName(), service.getFuncName())
                || service.hasLocalServiceBinding() || service instanceof SppScenario) return false;
        // Leave unsupported unit dispatch to the individual test so partial emission can report its name.
        if (service.isDeclaredQuantumService()) {
            var body = service.getDeclaredJavaStatements();
            if (body == null || body.isEmpty()) return false;
            if (body.size() == 1 && body.getFirst() instanceof QuantumTransferStatement) return true;
            return !service.hasMemberEndpoints() && MemberStorage.mutations(service, false).isEmpty()
                    && unitPlanStatements(service, body, false, true);
        }
        return service.hasBusinessImplementation() && Set.of(calculate, check).contains(service.getServiceType())
                || service.isImplicitParticipantCrud() && service.getServiceType() == update;
    }

    private boolean hasProviderFakes() {
        return testService && project.hasProviderFakes();
    }

    private record ServiceClass(String members, Map<String, String> dependencies) { }

    private record AtomicMethod(SppService service, String body) { }

    private void emitService() throws IOException, CompilationException {
        var members = new LinkedHashMap<String, StringBuilder>();
        for (var unit : new TreeMap<>(domain.getMapsOfClass()).values()) {
            if (unit instanceof SppService service && proceeding(service))
                emitProceedingService(members, service);
        }
        for (var scenario : scenarios) {
            var body = new StringBuilder();
            project.lower(domain.getName() + "." + scenario.getFuncName(), () -> emitScenario(body, scenario));
            members.put(scenarioClass(scenario.getFuncName()), body);
        }
        for (var unit : new TreeMap<>(domain.getMapsOfClass()).values()) {
            if (!(unit instanceof SppService provider) || !unit.isReal() || !isProvider(provider) && !isUnitService(provider))
                continue;
            project.lower(domain.getName() + "." + provider.getFuncName(), () -> {
                if (provider.hasBusinessImplementation() && Set.of(calculate, check).contains(provider.getServiceType())
                        && !provider.isDeclaredQuantumService()) {
                    atomics.add(provider);
                    return;
                }
                if (provider.isDeclaredQuantumService() && isUnitService(provider)) {
                    String rules = upper(provider.getFuncName()) + "UnitRules";
                    emitUnitTransfer(members.computeIfAbsent(rules, unused -> new StringBuilder()), provider);
                    unitOwners.put(provider.getFuncName(), rules);
                    if (!isProvider(provider)) return;
                }
                String owner = isProvider(provider) ? providersClass() : upper(provider.getFuncName()) + "Unit";
                var body = members.computeIfAbsent(owner, unused -> new StringBuilder());
                if (provider.isDeclaredQuantumService())
                    emitTransferProvider(body, provider);
                else if (provider.isImplicitParticipantCrud() && !provider.hasLocalServiceBinding())
                    emitCrudProvider(body, provider);
                else if (needsExplicitPersistence(provider) && !provider.hasLocalServiceBinding())
                    emitPersistenceProvider(body, provider);
                else if (isRepositoryQuery(provider) && !provider.hasLocalServiceBinding())
                    emitRepositoryProvider(body, provider);
                else throw unsupported("APP local provider " + provider.getFuncName() + " with "
                        + provider.getServiceType() + " binding");
                if (isUnitService(provider)) unitOwners.putIfAbsent(provider.getFuncName(), owner);
            });
        }

        var methods = new LinkedHashMap<String, AtomicMethod>();
        while (!atomics.isEmpty()) {
            var atomic = atomics.removeFirst();
            if (methods.containsKey(atomic.getFuncName())) continue;
            var body = new StringBuilder();
            queryOrdinal = 0;
            project.lower(domain.getName() + "." + atomic.getFuncName(), () -> emitAtomic(body, atomic));
            methods.put(atomic.getFuncName(), new AtomicMethod(atomic, body.toString()));
        }

        members.putAll(storage);
        members.putAll(settlements);
        members.putAll(scenarioStages);
        var injected = dependencies();
        var beans = new LinkedHashSet<String>();
        methods.forEach((name, method) -> {
            if (isProvider(method.service()) || injected.keySet().stream().filter(dep -> !dep.equals("$invocationTrace")).anyMatch(dep -> uses(method.body(), dep)))
                beans.add(name);
        });
        boolean changed;
        do {
            changed = false;
            for (var entry : methods.entrySet())
                if (beans.stream().anyMatch(name -> uses(entry.getValue().body(), atomicCall(name))))
                    changed |= beans.add(entry.getKey());
        } while (changed);

        var tracedRules = new HashSet<String>();
        methods.forEach((name, method) -> {
            if (!beans.contains(name) && uses(method.body(), "$invocationTrace")) tracedRules.add(name);
        });
        do {
            changed = false;
            for (var entry : methods.entrySet()) {
                if (!beans.contains(entry.getKey()) && tracedRules.stream()
                        .anyMatch(name -> uses(entry.getValue().body(), atomicCall(name))))
                    changed |= tracedRules.add(entry.getKey());
            }
        } while (changed);

        var owners = new LinkedHashMap<String, String>();
        methods.forEach((name, method) -> {
            String owner = isProvider(method.service()) ? providersClass()
                    : beans.contains(name) ? operationsClass(method.service()) : ruleClass(method.service());
            if (testService && !beans.contains(name) && !production.atomicNames.contains(name))
                owner = upper(name) + "UnitRules";
            owners.put(name, owner);
            if (isUnitService(method.service())) {
                unitOwners.put(name, owner);
                if (tracedRules.contains(name)) tracedUnits.add(name);
                if (uses(method.body(), "$work")) statefulUnits.add(name);
            }
            String body = beans.contains(name) ? method.body() : method.body().replaceFirst("(?m)^    public void ", "    static void ");
            if (tracedRules.contains(name))
                body = body.replaceFirst("(?m)^    static void " + name + "\\(",
                        java.util.regex.Matcher.quoteReplacement("    static void " + name + "("
                                + project.basePackage() + ".InvocationTrace $invocationTrace, "));
            members.computeIfAbsent(owner, unused -> new StringBuilder()).append(body);
        });
        atomicNames.addAll(methods.keySet());

        var formulas = new StringBuilder();
        for (var prefab : domain.getPrefabs())
            project.lower(domain.getName() + "." + prefab.getName(), () -> emitPrefab(formulas, prefab));
        if (!formulas.isEmpty()) members.put("Formulas", formulas);

        var finalBodies = new LinkedHashMap<String, ServiceClass>();
        var variantStores = new HashSet<String>();
        for (var entry : members.entrySet()) {
            String name = entry.getKey();
            String body = entry.getValue().toString();
            if (storage.containsKey(name))
                body = SpringJava.replaceCode(body, "$" + lower(name), "this");
            var available = new LinkedHashMap<>(injected);
            for (var atomic : owners.entrySet()) {
                String token = atomicCall(atomic.getKey());
                if (!uses(body, token)) continue;
                String owner = atomic.getValue();
                String receiver;
                if (!beans.contains(atomic.getKey())) receiver = owner + ".";
                else if (owner.equals(name)) receiver = "this.";
                else {
                    String dependency = "$" + lower(owner);
                    available.put(dependency, "org.springframework.beans.factory.ObjectProvider<" + owner + ">");
                    receiver = dependency + ".getObject().";
                }
                body = SpringJava.replaceInvocation(body, token, receiver + atomic.getKey(),
                        tracedRules.contains(atomic.getKey()) ? "$invocationTrace, " : "");
            }
            if (testService && name.endsWith("Rules") && !name.endsWith("UnitRules")) continue;
            finalBodies.put(name, new ServiceClass(body, available));
            if (testService && storage.containsKey(name) && hasVariant(name, body))
                variantStores.add(name);
        }

        for (var entry : finalBodies.entrySet()) {
            String name = entry.getKey();
            var member = entry.getValue();
            boolean component = !name.equals("Formulas") && !name.endsWith("Rules");
            emitServiceClass(name, member.members(), member.dependencies(), component, variantStores);
        }
    }

    private final Set<String> atomicNames = new HashSet<>();

    private boolean isProvider(SppService service) {
        return project.isLocalProvider(domain.getName(), service.getFuncName());
    }

    private String operationsClass(SppService service) {
        var position = domain.sourceOf(service);
        String[] path = position == null ? new String[0] : position.file().split("/");
        String group = path.length > 2 ? typeWords(path[path.length - 2]) : "";
        return group.isEmpty() ? upper(service.getFuncName()) + "Operation" : group + "Operations";
    }

    private String ruleClass(SppService service) {
        var position = domain.sourceOf(service);
        if (position == null) return "BusinessRules";
        String file = position.file().substring(position.file().lastIndexOf('/') + 1);
        String stem = file.substring(0, file.lastIndexOf('.'));
        String prefix = domain.getName() + "-";
        if (stem.startsWith(prefix)) stem = stem.substring(prefix.length());
        String name = typeWords(stem);
        String[] path = position.file().split("/");
        if (Set.of("Agreements", "Checks", "Model", "Postings", "Rules", "Services").contains(name)
                && path.length > 2) {
            String group = typeWords(path[path.length - 2]);
            return group + (name.equals("Rules") ? "" : name) + "Rules";
        }
        return (name.isEmpty() || name.equalsIgnoreCase(domain.getName()) ? "Business" : name) + "Rules";
    }

    static String typeWords(String text) {
        return Arrays.stream(text.split("[^A-Za-z0-9]+"))
                .filter(word -> !word.isEmpty() && Character.isLetter(word.charAt(0)))
                .map(SpringDomainEmitter::upper).collect(Collectors.joining());
    }

    private static boolean uses(String code, String name) {
        return SpringJava.hasCode(code, name);
    }

    private Map<String, String> dependencies() {
        var dependencies = new LinkedHashMap<String, String>();
        if (!proceedingBeans.isEmpty()) {
            dependencies.put("$transactionManager", "org.springframework.transaction.PlatformTransactionManager");
            for (String bean : proceedingBeans) dependencies.put("$" + lower(bean), bean);
        }
        dependencies.put("$invocationTrace", project.basePackage() + ".InvocationTrace");
        dependencies.put("$transactions", project.basePackage() + ".SourceTransactions");
        dependencies.put("$jdbc", "org.springframework.jdbc.core.JdbcTemplate");
        if (project.residentBoundCollections(domain)) dependencies.put("$books", project.basePackage() + ".SppBooks");
        dependencies.put("$querySession", "org.mybatis.spring.SqlSessionTemplate");
        dependencies.put("$providerJson", "com.fasterxml.jackson.databind.ObjectMapper");
        dependencies.put("$providerOverrides", "org.springframework.beans.factory.ObjectProvider<"
                + project.basePackage() + ".ProviderOverrides>");
        dependencies.putAll(localServices);
        for (var table : tables.values()) dependencies.put(table.variable(), table.mapper());
        storage.keySet().forEach(name -> dependencies.put("$" + lower(name), name));
        settlements.keySet().forEach(name -> dependencies.put("$" + lower(name), name));
        scenarioStages.keySet().forEach(name -> dependencies.put("$" + lower(name), name));
        return dependencies;
    }

    private boolean hasVariant(String name, String body) {
        var original = production.serviceClasses.get(name);
        return original != null && !body.equals(original.members());
    }

    private void emitServiceClass(String name, String body, Map<String, String> candidates, boolean component,
                                  Set<String> variantStores) throws IOException {
        var original = testService ? production.serviceClasses.get(name) : null;
        var dependencies = new LinkedHashMap<String, String>();
        candidates.forEach((variable, type) -> {
            if (component && uses(body, variable)) {
                if (testService && original == null && variantStores.contains(type))
                    type += "WithProviderOverrides";
                dependencies.put(variable, type);
            }
        });
        if (dependencies.containsKey("$transactions")) project.useSourceTransactions();
        // Key claims also use JDBC, independently of collection settlements.
        if (dependencies.containsKey("$jdbc") && !uses(body, "SppMembers") && !uses(body, "LocalOrderKeys"))
            project.useCollectionSettlement();

        if (original != null && !hasVariant(name, body)) return;
        serviceClasses.put(name, new ServiceClass(body, dependencies));
        var java = new StringBuilder("""
                import java.math.BigDecimal;
                import java.math.RoundingMode;
                import java.time.LocalDate;
                import java.util.Objects;
                import org.springframework.stereotype.Service;
                import org.springframework.transaction.annotation.Transactional;

                """);
        java.append("import ").append(project.basePackage()).append(".BusinessException;\n\n");
        for (String helper : List.of("SppMath", "SppDates", "SppDateTimes", "SppText", "SppCollections", "SppPaths", "SppParticipants", "SppMembers", "UnitOfWork", "NumberService")) {
            if (uses(body, helper)) {
                java.append("import ").append(project.basePackage()).append('.').append(helper).append(";\n");
                project.domainUtility(helper, testService);
            }
        }
        java.append('\n');
        String className = original == null ? name : name + "WithProviderOverrides";
        line(java, 0, "/** " + description(name) + " for " + domain.getName() + ". */");
        if (testService && component) {
            line(java, 0, "@org.springframework.boot.test.context.TestComponent");
            testImports.add(pkg + "." + className + ".class");
        } else if (name.endsWith("Store")) line(java, 0, "@org.springframework.stereotype.Repository");
        else if (scenarioStages.containsKey(name) || settlements.containsKey(name))
            line(java, 0, "@org.springframework.stereotype.Component");
        else if (component) line(java, 0, "@Service");
        if (original != null) line(java, 0, "@org.springframework.context.annotation.Primary");
        line(java, 0, (component ? "public class " : "final class ") + className
                + (original == null ? "" : " extends " + name)
                + (proceedingBeans.contains(name) ? " implements com.servpp.service.technical.ProceedingService.Host" : "") + " {");
        if (original != null) original.dependencies().forEach(dependencies::putIfAbsent);
        dependencies.forEach((variable, type) -> line(java, 1, "private final " + type + " " + variable + ";"));
        if (!dependencies.isEmpty()) {
            line(java, 1, "public " + className + "(" + dependencies.entrySet().stream()
                    .map(entry -> entry.getValue() + " " + entry.getKey())
                    .collect(Collectors.joining(", ")) + ") {");
            if (original != null && !original.dependencies().isEmpty())
                line(java, 2, "super(" + String.join(", ", original.dependencies().keySet()) + ");");
            dependencies.keySet().forEach(variable -> line(java, 2, "this." + variable + " = " + variable + ";"));
            line(java, 1, "}");
        } else if (!component) line(java, 1, "private " + className + "() {}");
        if (original == null) java.append(scenarioRequests.getOrDefault(name, ""));
        java.append(body).append("}\n");
        if (testService) project.testJavaFile(pkg, className, java.toString());
        else project.javaFile(pkg, className, java.toString());

    }

    private String sourceDoc(Object unit, String name) throws IOException {
        return project.sourceDoc(domain.sourceOf(unit), description(name) + ".");
    }

    static String description(String name) {
        String words = name.replaceAll("([a-z0-9])([A-Z])", "$1 $2").replace('_', ' ');
        return upper(words.toLowerCase(Locale.ROOT));
    }

    private static String atomicCall(String name) {
        return "$atomic_" + name;
    }

    private void validateDomain() throws CompilationException {
        // Validates the optimistic-step budget (@optimisticRetry); the scenarios replay their optimistic steps with it.
        InterfaceDeclarations.optimisticRetries(domain);
        var rules = domain.getRuleBlock();
        reportIf(!rules.getForms().isEmpty(), "APP record forms");
        for (var play : rules.getRolePlays()) {
            boolean hydrated = domain.getMapsOfClass().values().stream().filter(SppService.class::isInstance)
                    .map(SppService.class::cast).flatMap(service -> service.getRoleHydrations().stream())
                    .anyMatch(step -> step.mapper().getRole().getName().equals(play.role())
                            && (play.providerDomain() + "." + play.providerType()).equals(
                                    ParticipantRoleBindings.identity(domain, step.performer()))
                            && play.fields().equals(performerFields(step.mapper(), step.performer())));
            reportIf((!hydrated && playerTable(play) == null) || !play.codeTables().isEmpty(),
                    "APP role provider play " + play.role() + " by " + play.providerDomain() + "." + play.providerType());
        }
        reportIf(!project.distributedClaimed() && !rules.getDomainRoutes().isEmpty(), "APP remote domain routes");
        boolean explicitDistributed = rules.getDeploymentEnvironments().values().stream()
                .map(environments -> environments.get(rules.getDeploymentEnvironment()))
                .filter(Objects::nonNull).map(e -> e.getTransactionMode())
                .anyMatch(mode -> mode != null && !"LOCAL".equals(mode));
        String deployment = rules.getDeploymentTransactionMode();
        // Match the local fallback used by TypeScript: inferred SAGA is local without APP tables.
        boolean localFallback = !project.distributedClaimed() && !explicitDistributed
                && (deployment == null || "LOCAL".equals(deployment)
                || "SAGA".equals(deployment) && rules.getAllTables().isEmpty());
        boolean unsupportedUnhostedPush = !localFallback;
        // A push group is only an optimisation. Without a hosted backend, eligible groups run in place.
        reportIf(rules.getSchedules().stream().anyMatch(s -> s.triggers().isEmpty()
                        || s.triggers().stream().anyMatch(t -> !(domain.getSppClass(upper(t)) instanceof SppService trigger)
                        || !trigger.isDeclaredQuantumService())) || (!rules.getPushGroups().isEmpty()
                        && project.hostedSettlementEntry(domain) == null && unsupportedUnhostedPush),
                "APP schedules or push groups");
        reportIf(!project.distributedClaimed() && explicitDistributed || !project.distributedClaimed() && (!rules.getAllTables().isEmpty()
                        && Set.of("AT", "XA", "TCC", "SAGA").contains(Objects.toString(rules.getDeploymentTransactionMode(), ""))),
                "distributed APP transaction mode " + rules.getDeploymentTransactionMode());
        for (var unit : domain.getMapsOfClass().values()) {
            if (unit instanceof SppClass model)
                reportIf(model.getRetireCondition() != null, "retirement rules on " + model.getName());
            if (unit instanceof SppService service && unit.isReal())
                project.lower(domain.getName() + "." + service.getFuncName(), () -> validateBinding(service));
        }
    }

    private void reportIf(boolean condition, String construct) throws CompilationException {
        if (condition) project.reportUnsupported(domain.getName(), unsupported(construct));
    }

    private static boolean proceeding(SppService service) {
        return com.servpp.lang.models.app.TechnicalServices.canProceed(service)
                && !INVOCATION_TRACE_TYPE.equals(service.getTechnicalBindings().getFirst().implementation().className());
    }

    private static boolean scenarioHooks(SppService service) {
        return service instanceof SppScenario && service.getTechnicalBindings().stream()
                .anyMatch(binding -> !INVOCATION_TRACE_TYPE.equals(binding.implementation().className()));
    }

    private boolean localTransactionFallback() {
        var rules = domain.getRuleBlock();
        boolean explicitDistributed = rules.getDeploymentEnvironments().values().stream()
                .map(environments -> environments.get(rules.getDeploymentEnvironment()))
                .filter(Objects::nonNull).map(e -> e.getTransactionMode())
                .anyMatch(mode -> mode != null && !"LOCAL".equals(mode));
        String deployment = rules.getDeploymentTransactionMode();
        return !project.distributedClaimed() && !explicitDistributed
                && (deployment == null || "LOCAL".equals(deployment)
                || "SAGA".equals(deployment) && rules.getAllTables().isEmpty());
    }

    private void validateBinding(SppService service) throws CompilationException {
        var scope = service.getScopeItem();
        for (var binding : service.getTechnicalBindings()) {
            if (service instanceof SppScenario && !INVOCATION_TRACE_TYPE.equals(binding.implementation().className())) continue;
            if (proceeding(service)) continue;
            if (!INVOCATION_TRACE_TYPE.equals(binding.implementation().className())
                    || !Set.of("before", "after", "failure").contains(binding.phase())
                    || binding.implementation().configuration().keySet().stream().anyMatch(key -> !key.equals("logger")))
                throw unsupported("APP technical service " + binding.name() + " (" + binding.phase() + ") on "
                        + service.getFuncName());
        }
        if (scope == null) return;
        for (var number : scope.getBusinessNumbers()) {
            var target = number.target();
            if (needsExplicitPersistence(service) && scope.getPersistenceRules().stream().anyMatch(rule ->
                    rule.argumentIndex() == target.argumentIndex() && rule.objectType().equals(target.getObjectType())
                    && "insert".equals(rule.operation()))) continue;
            var model = service.getImplicitCrudTarget();
            var parameters = service.getServiceBody().getSppLocalVarList();
            var field = model == null ? null : model.getField(target.getObjectIdPath());
            if (!service.isImplicitParticipantCrud() || !"insert".equals(service.getPersistenceOperation())
                    || parameters.size() != 1 || target.argumentIndex() != 0
                    || parameters.getFirst().getType() != model || parameters.getFirst().getArrayDimension() > 1
                    || !model.getName().equals(target.getObjectType())
                    || field == null || field.getArrayDimension() != 0 || !"String".equals(field.getType().getName()))
                throw unsupported("APP business numbering for " + target.objectPath() + " on " + service.getFuncName());
        }
        if (scope.isImplicitDefaultBinding()) return;
        if (!service.isImplicitParticipantCrud() && !scope.getRepositoryHydrationRules().isEmpty()
                && !isRepositoryQuery(service)) {
            var hydration = scope.getRepositoryHydrationRules().getFirst();
            String keys = hydration.keyTargets().stream().map(RepositoryHydrationRule.KeyTarget::repositoryObjectPath)
                    .collect(Collectors.joining(", "));
            throw unsupported("APP repository hydration " + hydration.sourceHint() + " on " + service.getFuncName()
                    + " using " + keys);
        }
        String location = " on " + service.getFuncName();
        reportIf(!scope.isLocal() || scope.isAsync(), "remote or asynchronous APP scope" + location);
        reportIf(!scope.getPendingRepositoryQueries().isEmpty(), "unresolved custom APP query binding" + location);
        if (scope.hasQueryBindings())
            boundQueries.put(service, boundQueries(service));
        if (!scope.getIdempotencyKeyPaths().isEmpty() && (!(service instanceof SppScenario)
                || !scope.isLocal() || scope.isAsync()))
            throw unsupported("APP request coordination outside a local scenario" + location);
        reportIf(scope.isBusinessManagedIdempotency(), "APP business-managed idempotency" + location);
        reportIf(!scope.getCompensationServiceNames().isEmpty() || !scope.getRemoteCompensationServiceNames().isEmpty(),
                "APP compensation binding" + location);
        reportIf(!scope.getTccReservationRules().isEmpty(), "APP TCC reservation" + location);
        for (var version : scope.getPersistenceVersions()) {
            var column = version.proposed();
            if (!needsExplicitPersistence(service) || version.expected().argumentIndex() != column.argumentIndex()
                    || column.getObjectIdPath().startsWith("@") || column.getObjectIdPath().contains("."))
                throw unsupported("external or platform APP version" + location);
        }
        reportIf(!scope.getObjectSnapshotRules().isEmpty(), "APP object snapshot rule" + location);
        reportIf(!scope.getRecordValues().isEmpty(), "APP record-level value producer" + location);
        var mode = scope.getTransactionType();
        // A claiming TargetEmitExtension supplies the coordinator; the business lowering stays a local transaction.
        if (mode != null && mode != com.servpp.lang.general.IConstance.TransactionType.db && !project.distributedClaimed()) {
            // Quantum syntax can be bound to the native local JDBC store. The target
            // represents the same balances as columns on the owning table.
            if (!(service.isDeclaredQuantumService() && mode == com.servpp.lang.general.IConstance.TransactionType.quantum)
                    && !(mode == com.servpp.lang.general.IConstance.TransactionType.at && localTransactionFallback()))
                throw unsupported("APP " + mode + " transaction on " + service.getFuncName());
        }
    }

    private static AppHeader inputHeader(SppService service) {
        var scope = service.getScopeItem();
        return scope == null || scope.getScopeDefine() == null ? null : scope.getScopeDefine().getIn();
    }

    private static boolean hasOutputHeader(SppService service) {
        return !"null".equals(service.getScopeOutputHeaderNameLiteral());
    }

    private void emitInputHeader(AppHeader header) throws IOException, CompilationException {
        if (!header.getExtendsHeaders().isEmpty()) throw unsupported("inherited APP input header " + header.getName());
        var components = new ArrayList<String>();
        var ingress = new ArrayList<String>();
        for (var field : header.getSppExtendFields()) {
            String name = identifier(field.getName());
            if (!header.isStringField(field) || field.getArrayDimension() != 0
                    || field.isNotNull() || field.getDefaultValue() != null)
                throw unsupported("APP input header field " + header.getName() + "." + name);
            components.add("String " + name);
            ingress.add(switch (name) {
                case "callerId" -> "context.callerId()";
                case "requestSerialNumber" -> "context.requestSerialNumber()";
                case "callMode" -> "\"REMOTE\"";
                case "callOrigin" -> "context.origin()";
                default -> name.equals(header.getPreferredUniqueIdempotencyFieldName())
                        ? "context.uniqueKey(supplied." + name + ", service)" : "supplied." + name;
            });
        }
        String name = upper(plainName(header.getName()));
        var java = new StringBuilder("import ").append(project.basePackage()).append(".WebCallContext;\n\n");
        line(java, 0, "public record " + name + "(" + String.join(", ", components) + ") {");
        line(java, 1, "static " + name + " forWeb(" + name + " supplied, WebCallContext context, String service) {");
        line(java, 2, "if (supplied == null) supplied = new " + name + "("
                + String.join(", ", Collections.nCopies(components.size(), "null")) + ");");
        line(java, 2, "return new " + name + "(" + String.join(", ", ingress) + ");");
        line(java, 1, "}");
        line(java, 0, "}");
        project.javaFile(pkg, name, java.toString());
        project.useWebCallContext();
    }

    private void emitModel(SppClass model) throws IOException, CompilationException {
        String name = identifier(model.getName());
        var types = new LinkedHashMap<SppField, String>();
        for (var field : model.getSppFieldList()) types.put(field, javaType(field));
        var java = new StringBuilder();
        if (types.values().stream().anyMatch(type -> type.contains("BigDecimal"))) java.append("import java.math.BigDecimal;\n");
        if (types.values().stream().anyMatch(type -> type.contains("LocalDate"))) java.append("import java.time.LocalDate;\n");
        if (!java.isEmpty()) java.append('\n');
        java.append("/** ").append(sourceDoc(model, name)).append(" */\n");
        if (model.getDocumentation() != null)
            line(java, 0, "@io.swagger.v3.oas.annotations.media.Schema(description = " + quote(model.getDocumentation()) + ")");
        project.domainUtility("SppParticipants", false);
        boolean checked = project.referenceCycles() && com.servpp.generator.openapi.OpenApiGenerator.reachesReferenceCycle(model);
        java.append("public class ").append(name).append(" implements ").append(project.basePackage())
                .append(".SppParticipants.Copyable")
                .append(checked ? ", " + project.basePackage() + ".SppReferenceCycles.Checked" : "").append(" {\n");
        var table = tables.get(model.getName());
        var storedArrays = table == null ? Set.of() : table.storedArrays();
        for (var entry : types.entrySet()) {
            var field = entry.getKey();
            String property = javaName(field.getName());
            String initial = storedArrays.contains(field) ? null : fieldDefault(field, entry.getValue());
            String decimal = decimalAnnotation(field);
            if (!decimal.isEmpty()) {
                decimalModels = true;
                requestMapper();
                line(java, 1, decimal);
            }
            if (field.isParticipantCollection()) {
                participantArrays = true;
                requestMapper();
                line(java, 1, "@" + project.basePackage() + ".SppDateJsonWeb.Items");
            }
            if (field.defaultsToZero()) {
                line(java, 1, "@com.fasterxml.jackson.annotation.JsonSetter(nulls = com.fasterxml.jackson.annotation.Nulls.SKIP)");
            }
            line(java, 1, schema(field, !field.isNullableNumeric() && !field.isSystemResult()));
            if (entry.getValue().contains("LocalDate")) dateHelpers();
            if (entry.getValue().startsWith("java.time.Instant") || entry.getValue().equals("java.util.List<java.time.Instant>")) {
                // a DateTime: strict UTC text in (SPP_DATETIME_INVALID), canonical YYYY-MM-DDTHH:MM:SS.SSSZ out
                project.domainUtility("SppDateTimes", false);
                instantModels = true;
                String using = field.getArrayDimension() == 0 ? "using" : "contentUsing";
                line(java, 1, "@com.fasterxml.jackson.databind.annotation.JsonSerialize(" + using + " = " + project.basePackage()
                        + ".SppDateTimes.Writer.class)");
                line(java, 1, "@com.fasterxml.jackson.databind.annotation.JsonDeserialize(" + using + " = " + project.basePackage()
                        + ".SppDateTimes.Reader.class)");
            }
            line(java, 1, "private " + entry.getValue() + " " + property + (initial == null ? "" : " = " + initial) + ";");
        }
        if (!storedArrays.isEmpty()) {
            // MyBatis skips setters for SQL NULL. Only fresh models should default stored arrays to empty.
            line(java, 1, "public " + name + "() {");
            for (var field : types.keySet()) if (storedArrays.contains(field))
                line(java, 2, "this." + javaName(field.getName()) + " = " + fieldDefault(field, types.get(field)) + ";");
            line(java, 1, "}");
            line(java, 1, "private " + name + "(String sppRevision) { this.sppRevision = sppRevision; }");
        }
        if (table != null && table.relationships() != null) {
            project.addStorageIdentity(pkg + "." + name);
            line(java, 1, "private String sppStorageIdentity;");
            java.append('\n');
            line(java, 1, "@com.fasterxml.jackson.annotation.JsonIgnore");
            line(java, 1, "public String getSppStorageIdentity() { return sppStorageIdentity; }");
            line(java, 1, "public void setSppStorageIdentity(String value) { this.sppStorageIdentity = value; }");
        }
        if (table != null && table.column(OWNER_PROPERTY) != null) {
            // The array and owner of the row this member was read from or last added to (owner-scoped member key).
            line(java, 1, "private String sppOwner;");
            java.append('\n');
            line(java, 1, "@com.fasterxml.jackson.annotation.JsonIgnore");
            line(java, 1, "public String getSppOwner() { return sppOwner; }");
            line(java, 1, "public void setSppOwner(String value) { this.sppOwner = value; }");
        }
        if (table != null && table.hasRevision()) {
            line(java, 1, "private String sppRevision;");
            java.append('\n');
            line(java, 1, "@com.fasterxml.jackson.annotation.JsonIgnore");
            line(java, 1, "public String getSppRevision() { return sppRevision; }");
            line(java, 1, "public void setSppRevision(String sppRevision) { this.sppRevision = sppRevision; }");
        }
        if (table != null) for (var ordinal : ordinals(table)) {
            // A technical column: the space ordinal kept with the row; never part of the business model.
            String type = ordinal.type().equals("BIGINT") ? "Long" : "Integer";
            String property = ordinal.property();
            line(java, 1, "private " + type + " " + property + ";");
            java.append('\n');
            line(java, 1, "@com.fasterxml.jackson.annotation.JsonIgnore");
            line(java, 1, "public " + type + " get" + upper(property) + "() { return " + property + "; }");
            line(java, 1, "public void set" + upper(property) + "(" + type + " value) { this." + property + " = value; }");
        }
        emitModelCopies(java, model, name, table);
        if (checked) emitCycleCheck(java, model);
        for (var field : model.getSppFieldList()) {
            String property = javaName(field.getName());
            String type = javaType(field);
            java.append('\n');
            line(java, 1, "public " + type + " get" + upper(field.getName()) + "() {");
            line(java, 2, "return " + property + ";");
            line(java, 1, "}");
            java.append('\n');
            line(java, 1, "public void set" + upper(field.getName()) + "(" + type + " " + property + ") {");
            line(java, 2, "this." + property + " = " + property + ";");
            line(java, 1, "}");
        }
        project.javaFile(pkg, name, java.append("}\n").toString());
    }

    private static final java.util.regex.Pattern SHARED_VALUE = java.util.regex.Pattern.compile(
            "boolean|int|long|double|float|short|byte|char|String|BigDecimal|LocalDate|Boolean|Integer|Long|Double|Float"
                    + "|Short|Byte|Character|java\\.(lang|math|time)\\.\\w+");

    /**
     * Generated copies of a model (D-NGR-NOGENERIC, no bean reflection): {@code sppCopyInto} is the deep copy of
     * {@code SppParticipants.hydrateCopy} (every property but the revision; a value of {@code java.*} or an enum is
     * shared; lists, arrays and nested models are copied, reusing the target's list and nested object, one copy per
     * source object), {@code sppShallowCopy} the shallow copy of every property including the revision.
     */
    private void emitModelCopies(StringBuilder java, SppClass model, String name, Table table) throws CompilationException {
        var technical = new ArrayList<String>();
        if (table != null && table.relationships() != null) technical.add("sppStorageIdentity");
        if (table != null && table.column(OWNER_PROPERTY) != null) technical.add(OWNER_PROPERTY);
        if (table != null) for (var ordinal : ordinals(table)) technical.add(ordinal.property());
        var deep = new ArrayList<String>();
        boolean cast = false;
        for (var field : model.getSppFieldList()) {
            String property = javaName(field.getName());
            String type = javaType(field);
            if (field.getType() instanceof SppEnum || SHARED_VALUE.matcher(type).matches()) {
                deep.add("sppOut." + property + " = this." + property + ";");
            } else {
                deep.add("sppOut." + property + " = (" + type + ") " + project.basePackage()
                        + ".SppParticipants.copyValue(sppOut." + property + ", this." + property + ", sppCopies);");
                cast = true;
            }
        }
        for (String property : technical) deep.add("sppOut." + property + " = this." + property + ";");
        java.append('\n');
        line(java, 1, "/** Generated deep copy into {@code sppTarget} (reused when of this class), as SppParticipants.hydrateCopy. */");
        if (cast) line(java, 1, "@SuppressWarnings(\"unchecked\")");
        line(java, 1, "public Object sppCopyInto(Object sppTarget, java.util.IdentityHashMap<Object, Object> sppCopies) {");
        line(java, 2, name + " sppOut = sppTarget != null && sppTarget.getClass() == " + name + ".class ? (" + name
                + ") sppTarget : new " + name + "();");
        line(java, 2, "sppCopies.put(this, sppOut);");
        for (String assignment : deep) line(java, 2, assignment);
        line(java, 2, "return sppOut;");
        line(java, 1, "}");
        java.append('\n');
        line(java, 1, "/** Generated shallow copy of every property, the revision included. */");
        line(java, 1, "public " + name + " sppShallowCopy() {");
        line(java, 2, "var sppOut = new " + name + "();");
        for (var field : model.getSppFieldList()) {
            String property = javaName(field.getName());
            line(java, 2, "sppOut." + property + " = this." + property + ";");
        }
        for (String property : technical) line(java, 2, "sppOut." + property + " = this." + property + ";");
        if (table != null && table.hasRevision()) line(java, 2, "sppOut.sppRevision = this.sppRevision;");
        line(java, 2, "return sppOut;");
        line(java, 1, "}");
    }

    /**
     * The generated reference-cycle check of a model from which a cycle can be reached (SppReferenceCycles.Checked),
     * used before the model is stored: refuses the model when it is already on the current path, else walks the facts
     * that can reach a cycle. A reply needs no generated code: the serializer cuts the cycle for Checked classes.
     */

    private void emitCycleCheck(StringBuilder java, SppClass model) throws CompilationException {
        String cycles = project.basePackage() + ".SppReferenceCycles";
        java.append('\n');
        line(java, 1, "/** Generated reference-cycle check: the facts from which a reference cycle can be reached. */");
        line(java, 1, "@Override");
        line(java, 1, "public void sppAcyclic(java.util.Set<Object> sppPath) {");
        line(java, 2, "if (!sppPath.add(this)) throw new " + cycles + ".Refused();");
        for (var field : model.getSppFieldList())
            if (field.getType() instanceof SppClass next && next.getType() != null
                    && com.servpp.generator.openapi.OpenApiGenerator.reachesReferenceCycle(next))
                line(java, 2, cycles + ".walk(this." + javaName(field.getName()) + ", sppPath);");
        line(java, 2, "sppPath.remove(this);");
        line(java, 1, "}");
    }

    private void emitEnum(SppEnum enumeration) throws IOException, CompilationException {
        String name = identifier(enumeration.getName());
        var declarations = new ArrayList<String>();
        var cases = new ArrayList<String>();
        boolean wireCodes = customWireCodes(enumeration);
        boolean open = enumeration.preservesUnknownWireValues();
        for (var item : enumeration.getItems()) {
            String member = identifier(item.getName());
            declarations.add(member + (wireCodes ? "(" + quote(item.getWireValue()) + ")" : ""));
            cases.add("            case " + item.getWireValues().stream().map(SpringDomainEmitter::quote)
                    .collect(Collectors.joining(", ")) + " -> " + member + ";");
        }
        String members = "    " + String.join(",\n    ", declarations);
        if (!wireCodes) {
            project.javaFile(pkg, name, """
                    public enum %1$s {
                    %2$s;

                        public static %1$s fromCode(String code) {
                            if (code == null) throw new IllegalArgumentException("Missing %1$s code");
                            return valueOf(code);
                        }
                    }
                    """.formatted(name, members));
            return;
        }

        var java = new StringBuilder();
        var missing = enumeration.getMissingItem();
        boolean decodeJsonNull = missing != null && missing.getFallback() != null;
        if (decodeJsonNull)
            line(java, 0, "@com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = " + name + ".CodeDeserializer.class)");
        if (open) {
            project.domainUtility("SppParticipants", false);
            emitOpenEnum(java, enumeration, name);
        } else {
            line(java, 0, "public enum " + name + " {");
            java.append(members).append(";\n\n");
            line(java, 1, "private final String code;");
            line(java, 1, name + "(String code) { this.code = code; }");
        }
        java.append('\n');
        line(java, 1, "@com.fasterxml.jackson.annotation.JsonValue");
        line(java, 1, "public String code() { return code; }");
        if (!open) {
            line(java, 1, "@Override");
            line(java, 1, "public String toString() { return code; }");
        }
        java.append('\n');
        if (!open) {
            line(java, 1, "@com.fasterxml.jackson.annotation.JsonCreator");
            line(java, 1, "public static " + name + " fromValue(String code) { return decode(code); }");
        }
        line(java, 1, "public static " + name + " fromCode(String code) { return decode(code); }");
        java.append('\n');
        line(java, 1, "private static " + name + " decode(String code) {");
        if (missing != null) line(java, 2, "if (code == null) return " + identifier(missing.getName()) + ";");
        else line(java, 2, "if (code == null) throw new IllegalArgumentException(" + quote("Missing " + name + " code") + ");");
        line(java, 2, "return switch (code) {");
        java.append(String.join("\n", cases)).append('\n');
        String invalid = "throw new IllegalArgumentException(" + quote("Unknown " + name + " code ") + " + code);";
        if (open) {
            line(java, 3, "default -> new " + name + "(" + identifier(enumeration.getOtherItem().getName()) + ".member, code);");
        } else line(java, 3, "default -> " + invalid);
        line(java, 2, "};");
        line(java, 1, "}");

        if (decodeJsonNull) java.append("""

                    public static final class CodeDeserializer extends com.fasterxml.jackson.databind.JsonDeserializer<%1$s> {
                        @Override
                        public %1$s getNullValue(com.fasterxml.jackson.databind.DeserializationContext context) {
                            return fromCode(null);
                        }

                        @Override
                        public %1$s deserialize(com.fasterxml.jackson.core.JsonParser parser,
                                com.fasterxml.jackson.databind.DeserializationContext context) throws java.io.IOException {
                            return decode(context.readValue(parser, String.class));
                        }
                    }
                """.formatted(name));
        java.append("""

                    public static final class CodeHandler extends org.apache.ibatis.type.BaseTypeHandler<%1$s> {
                        @Override
                        public void setNonNullParameter(java.sql.PreparedStatement statement, int index, %1$s value,
                                                        org.apache.ibatis.type.JdbcType jdbcType) throws java.sql.SQLException {
                            statement.setString(index, value.code());
                        }

                        @Override
                        public %1$s getNullableResult(java.sql.ResultSet result, String column) throws java.sql.SQLException {
                            return fromStoredCode(result.getString(column));
                        }

                        @Override
                        public %1$s getNullableResult(java.sql.ResultSet result, int column) throws java.sql.SQLException {
                            return fromStoredCode(result.getString(column));
                        }

                        @Override
                        public %1$s getNullableResult(java.sql.CallableStatement result, int column) throws java.sql.SQLException {
                            return fromStoredCode(result.getString(column));
                        }

                        public static %1$s fromStoredCode(String code) {
                            return %2$sdecode(code);
                        }
                    }
                }
                """.formatted(name, missing == null ? "code == null ? null : " : ""));
        project.javaFile(pkg, name, java.toString());
    }

    private static String fieldDefault(SppField field, String type) throws CompilationException {
        if (field.isParticipantCollection()) return "new java.util.ArrayList<>()";
        if (field.getArrayDimension() > 0) return "new " + type.replaceFirst("\\[\\]", "[0]");
        if (field.defaultsToZero()) return switch (type) {
            case "Integer" -> "0";
            case "Long" -> "0L";
            case "BigDecimal" -> "BigDecimal.ZERO";
            default -> throw unsupported("numeric default for " + type);
        };
        return "boolean".equals(field.getType().getName()) ? "false" : null;
    }

    private void emitOpenEnum(StringBuilder java, SppEnum enumeration, String name) throws CompilationException {
        var members = new ArrayList<String>();
        for (var item : enumeration.getItems()) members.add(identifier(item.getName()));
        String kind = name.equals("Kind") || members.contains("Kind") ? "$Kind" : "Kind";
        line(java, 0, "public final class " + name + " implements " + project.basePackage() + ".SppParticipants.OpenEnum {");
        line(java, 1, "public enum " + kind + " { " + String.join(", ", members) + " }");
        java.append('\n');
        for (int index = 0; index < members.size(); index++) {
            String member = members.get(index);
            line(java, 1, "public static final " + name + " " + member + " = new " + name
                    + "(" + kind + "." + member + ", " + quote(enumeration.getItems().get(index).getWireValue()) + ");");
        }
        java.append("""

                    private final %2$s member;
                    private final String code;

                    private %1$s(%2$s member, String code) {
                        this.member = member;
                        this.code = code;
                    }

                    public %2$s kind() { return member; }

                    public static boolean sameMember(%1$s left, %1$s right) {
                        return left == right || left != null && right != null && left.member == right.member;
                    }

                    @Override
                    public boolean equals(Object other) {
                        return other instanceof %1$s value && code.equals(value.code);
                    }

                    @Override
                    public int hashCode() { return code.hashCode(); }

                    @Override
                    public String toString() { return code; }
                """.formatted(name, kind));
    }

    private static boolean customWireCodes(SppEnum enumeration) {
        return enumeration.getMissingItem() != null
                || enumeration.getItems().stream().anyMatch(item -> !item.getWireValues().equals(List.of(item.getName())));
    }

    record Column(SppField field, String property, String name, String type, boolean required) {
        Column(SppField field, String name, String type, boolean required) {
            this(field, field.getName(), name, type, required);
        }
    }

    private String parameter(Column column, String property) {
        String handler = columnHandler(column);
        if (instantColumn(column)) return "#{" + property + ",typeHandler=" + handler + "}";
        return "#{" + property + (handler == null ? "" : ",jdbcType=VARCHAR,typeHandler=" + handler) + "}";
    }

    private static boolean instantColumn(Column column) {
        return column.field().getArrayDimension() == 0 && "DateTime".equals(column.field().getType().getName());
    }

    private void requestMapper() throws IOException {
        project.domainUtility("SppDateJson", false);
        project.domainUtility("SppDateJsonWeb", false);
        project.domainUtility("SppMath", false);
    }

    private void dateHelpers() {
        try { requestMapper(); }
        catch (IOException failure) { throw new java.io.UncheckedIOException(failure); }
        dateModels = true;
    }

    /** The helper that recognizes a business rejection wrapped by Jackson. */
    private String requestRejections() {
        return project.basePackage() + (domain.usesDateTime() || instantModels ? ".SppDateTimes" : ".SppDateJson");
    }

    private void instantHelper() {
        try { project.domainUtility("SppDateTimes", false); }
        catch (IOException failure) { throw new java.io.UncheckedIOException(failure); }
    }

    private String columnHandler(Column column) {
        if (instantColumn(column)) {
            // TIMESTAMP WITH TIME ZONE bound at offset zero: never java.sql.Timestamp and the JVM time zone
            instantHelper();
            return project.basePackage() + ".SppDateTimes$Column";
        }
        if (snapshotColumn(column)) return pkg + "." + snapshotHandler(column);
        if (encodedText.contains(column)) return project.basePackage() + ".SppJdbcText";
        return column.field().getType() instanceof SppEnum enumeration && customWireCodes(enumeration)
                ? pkg + "." + enumeration.getName() + "$CodeHandler" : null;
    }

    static boolean encodesJdbcText(Table table, Column column) {
        return column.field().getArrayDimension() == 0 && "String".equals(column.field().getType().getName())
                && !table.keys().contains(column)
                && table.indexes().stream().noneMatch(index -> index.columns().contains(column.name()))
                && table.foreignKeys().stream().noneMatch(foreign -> foreign.column() == column)
                && ("TEXT".equals(column.type()) || column.type().matches("VARCHAR\\([0-9]+\\)"));
    }

    private String storedColumnType(Column column) {
        if (!encodedText.contains(column) || !column.type().startsWith("VARCHAR(")) return column.type();
        int size = Integer.parseInt(column.type().substring(8, column.type().length() - 1));
        return "VARCHAR(" + Math.multiplyExact(size, 2) + ")";
    }

    private List<String> encodedTextConstraints(Table table) {
        var constraints = new ArrayList<String>();
        for (var column : table.columns()) {
            if (!encodedText.contains(column) || !column.type().startsWith("VARCHAR(")) continue;
            String size = column.type().substring(8, column.type().length() - 1);
            String length = "CHAR_LENGTH(REPLACE(REPLACE(" + column.name() + ", '\uE0010', 'x'), '\uE0011', 'x'))";
            constraints.add("    CHECK (" + length + " <= " + size + ")");
        }
        return constraints;
    }

    private static boolean snapshotColumn(Column column) {
        return column.type().equals("TEXT")
                && (column.field().isStoredArray() || column.field().getType() instanceof SppClass);
    }

    /**
     * A stored array of plain values (String[], long[] ...): the row copy kept by a readCache needs only the array
     * itself cloned (see {@code sppCopy} of the mapper), unlike participant-valued snapshots.
     */
    private static boolean scalarStoredArray(Column column) {
        var field = column.field();
        return snapshotColumn(column) && field.isStoredArray()
                && !(field.getType() instanceof SppClass model && model.getType() != null)
                && !field.isParticipantCollection() && field.getArrayDimension() == 1;
    }

    private static String snapshotHandler(Column column) {
        var field = column.field();
        String shape = field.isParticipantCollection() ? "$List" : field.isStoredArray() ? "$Array" : "";
        return field.getType().getName() + shape + "JsonHandler";
    }

    record Index(String name, String legacyName, boolean unique, List<String> columns) { }

    Stream<Table> mappedTables() { return tables.values().stream(); }

    // Only validated APP identifiers enter these literals. Match the table too, including its
    // visibility on the PostgreSQL search path, so a neighbour's schema cannot block startup.
    static String legacyIndexRows(Stream<Table> tables) {
        return tables.flatMap(table -> table.indexes().stream().map(index ->
                "('" + table.name().replace("\"", "") + "', '" + index.legacyName() + "', '"
                        + index.name().replace("\"", "") + "')")).collect(Collectors.joining(", "));
    }

    static String postgresLegacyIndexes(String rows) {
        return "select old_name, new_name from (values " + rows + ") as expected(tbl, old_name, new_name)"
                + " join pg_catalog.pg_class t on t.relname = tbl::name"
                + " join pg_catalog.pg_index i on i.indrelid = t.oid"
                + " join pg_catalog.pg_class x on x.oid = i.indexrelid and x.relname = old_name::name"
                + " where pg_catalog.pg_table_is_visible(t.oid) and old_name::name <> new_name::name";
    }

    static final String INDEX_UPGRADE_NOTE = "See sdk-tools/docs/user-guide.md#upgrade-note-app-schema-names";

    record InlinePerformer(String property, String type, String column) {
        String handler() { return type + "JsonHandler"; }
    }

    /** One column of a foreign key; a composite target key contributes one record per target key part, all with {@code composite} set. */
    private record ForeignKey(String property, String targetModel, String targetKey, Column column, boolean composite) { }

    record PerformerLink(String slot, String property, String type, String key) {
        String handler() { return type + "JsonHandler"; }
    }

    record Relationships(String table, List<PerformerLink> links) { }

    /**
     * How the rows of a table are read through the read-cache technical service: not cached, served from the
     * shared Caffeine cache (readCache: caffeine), or from the per-invocation cache. Decided once when the table is
     * built, so the production emitter and the test-service variant read the same answer from the same Table.
     */
    enum ReadCache { NONE, SHARED, INVOCATION }

    record Table(SppClass model, String name, List<Column> columns, List<Column> keys, List<Index> indexes,
                 InlinePerformer performer, List<ForeignKey> foreignKeys, Relationships relationships, boolean mergeUpdates,
                 ReadCache readCache) {
        boolean rowCached() { return readCache != ReadCache.NONE; }
        boolean sharedCached() { return readCache == ReadCache.SHARED; }
        boolean invocationCached() { return readCache == ReadCache.INVOCATION; }
        String mapper() { return model.getName() + "Mapper"; }
        String variable() { return lower(mapper()); }
        Column column(String property) { return columns.stream().filter(c -> c.property().equals(property)).findFirst().orElse(null); }
        Column key() { return keys.getFirst(); }
        List<Column> ordinary() { return columns.stream().filter(c -> !c.field().isQuantum() && !keys.contains(c)).toList(); }
        boolean writablePlayedFact(String property) {
            var ordinary = ordinary();
            if (ordinary.contains(column(property))) return true;
            // An inline fact is written as a whole, so none of its members may be part of the key.
            String prefix = property + ".";
            return ordinary.stream().anyMatch(c -> c.property().startsWith(prefix))
                    && keys.stream().noneMatch(c -> c.property().startsWith(prefix));
        }
        boolean hasQuantum() { return columns.stream().anyMatch(c -> c.field().isQuantum()); }
        boolean hasRevision() { return !hasQuantum() || !ordinary().isEmpty(); }
        Set<SppField> storedArrays() {
            return columns.stream().map(Column::field).filter(SppField::isStoredArray).collect(Collectors.toSet());
        }
    }

    /**
     * A technical ordinal column of a row (owner rule 12-19 14:10). With an external quantum store the space
     * allocates an ordinal for each position when its owner row is created; the row keeps only the ordinal
     * and later commands and reads address the space by it only. Community storage has none. Collection members
     * (S++ {@code Hold[] holds}) carry their own position ordinals; the collection itself (member rows and links
     * tables) stays in the database (a book is a business structure, the store holds only positions), unless
     * the APP binds the array to a collection class and the edition keeps bound collections resident (* TargetEmitExtension#residentBoundCollections): then the member images, ordinals included, live in the bound
     * class in this process and the intent log, and no member row is written.
     */
    record Ordinal(String property, String column, String type) { }

    List<Ordinal> ordinals(Table table) throws CompilationException {
        if (!project.externalQuantumStore(domain)) return List.of();
        var result = new ArrayList<Ordinal>();
        for (var column : table.columns())
            if (column.field().isQuantum()) result.add(new Ordinal(ordinalProperty(column),
                    "\"SPP_Q_" + unquoted(column.name()) + "\"", "INTEGER"));
        return result;
    }

    static String ordinalProperty(Column column) throws CompilationException {
        if (!SourceVersion.isIdentifier(column.property()))
            throw unsupported("quantum column " + column.name() + " on a nested property " + column.property());
        return "sppQ" + upper(column.property());
    }

    private static String unquoted(String name) {
        return name.startsWith("\"") && name.endsWith("\"") ? name.substring(1, name.length() - 1) : name;
    }

    Table table(AppTable table) throws CompilationException {
        if (table.getEntity().getReferenceSource() != null)
            throw unsupported("persistence of external reference " + table.getEntity().getName());
        if (!table.isVersioned())
            System.err.println("warning: " + domain.getName() + "." + table.getName() + ": APP concurrency: snapshot has no effect on the Spring target;"
                    + " the table keeps its SPP_REVISION column (optimistic revision check)");
        var platformIdentity = platformIdentityColumn(table);
        var relationships = relationships(table);
        if (table.getPrimaryKeys().isEmpty() && platformIdentity == null)
            throw unsupported("table without an object-backed primary key: " + table.getName());
        if (!table.getRecordAutos().isEmpty())
            throw unsupported("record-level auto producer on " + table.getName());
        for (var storage : table.getMappedStorageModes().entrySet()) {
            if ("snapshot".equals(storage.getValue())) continue;
            var field = table.getEntity().getField(storage.getKey());
            boolean hydrated = domain.getMapsOfClass().values().stream().filter(SppService.class::isInstance)
                    .map(SppService.class::cast).flatMap(service -> service.getRoleHydrations().stream())
                    .filter(step -> step.mapper().getRole() == table.getEntity())
                    .anyMatch(step -> performerFields(step.mapper(), step.performer()).containsKey(storage.getKey()));
            if (!"current".equals(storage.getValue()) || field == null || field.isStoredHere() || !hydrated)
                throw unsupported("current performer fact " + storage.getKey() + " on " + table.getName());
        }
        var mappings = new LinkedHashMap<String, com.servpp.lang.models.app.MapperItem>();
        for (var mapper : domain.getRuleBlock().getAppMappers()) {
            if (!mapper.getName().equals(table.getName())) continue;
            if (!mapper.getMapParameters().isEmpty()) throw unsupported("mapper parameters on " + table.getName());
            for (var item : mapper.getMapperItemList()) {
                if (mappings.putIfAbsent(item.getName(), item) != null)
                    throw unsupported("repeated mapping for " + item.getName());
            }
        }
        var associations = new LinkedHashMap<String, AppTable>();
        for (var foreign : table.getForeignKeys()) {
            var target = domain.getRuleBlock().getAllTables().values().stream()
                    .filter(candidate -> candidate.getEntity() == foreign.getForeignReference()).findFirst().orElse(null);
            if (target == null || target.getPrimaryKeys().isEmpty() || foreign.getKeys().size() != 1)
                throw unsupported("foreign key without a local identity on " + table.getName());
            var reference = foreign.getKeys().getFirst();
            if (reference.getObjectPath().contains(".") || reference.getSppField().getArrayDimension() != 0
                    || reference.getSppField().getType() != target.getEntity()
                    || target.getPrimaryKeys().stream().anyMatch(part -> part.getObjectPath().contains("."))
                    || associations.putIfAbsent(reference.getObjectPath(), target) != null)
                throw unsupported("non-scalar foreign key " + reference.getObjectPath() + " on " + table.getName());
        }
        var foreignKeys = new ArrayList<ForeignKey>();
        var columns = new ArrayList<Column>();
        var keys = new LinkedHashMap<String, com.servpp.lang.models.app.SppFieldReference>();
        for (var primaryKey : table.getPrimaryKeys()) {
            String path = primaryKey.getObjectPath();
            if (path.split("\\.").length > 2) throw unsupported("multilevel primary key " + path + " on " + table.getName());
            keys.put(path, primaryKey);
        }
        InlinePerformer inline = null;
        for (var field : table.getEntity().getSppFieldList()) {
            String property = field.getName();
            var foreign = associations.get(property);
            if (foreign != null) {
                // The local columns repeat the targets key parts, one column per part, in the targets key order.
                boolean composite = foreign.getPrimaryKeys().size() > 1;
                for (var targetKey : foreign.getPrimaryKeys()) {
                    String path = property + "." + targetKey.getObjectPath();
                    boolean primary = keys.containsKey(property) || keys.containsKey(path);
                    var mapping = mappings.remove(path);
                    String columnName = mapping == null ? property + "_" + targetKey.getObjectPath() : mapping.getMapName();
                    var column = new Column(targetKey.getSppField(), path, sqlIdentifier(columnName),
                            sqlType(targetKey.getSppField(), mapping == null ? null : mapping.getSqlType()), primary);
                    columns.add(column);
                    foreignKeys.add(new ForeignKey(property, foreign.getEntity().getName(), targetKey.getObjectPath(), column, composite));
                }
                continue;
            }
            var nestedKeys = keys.keySet().stream().filter(path -> path.startsWith(property + ".")).toList();
            if (!nestedKeys.isEmpty()) {
                for (var keyPath : nestedKeys) {
                    String memberName = keyPath.substring(property.length() + 1);
                    var member = keys.get(keyPath).getSppField();
                    if (field.getArrayDimension() != 0 || !(field.getType() instanceof SppClass nested)
                            || nested.getType() == null || nested.getField(memberName) != member)
                        throw unsupported("unresolved primary key " + keyPath + " on " + table.getName());
                    var mapping = mappings.remove(keyPath);
                    String column = mapping == null ? property + "_" + memberName : mapping.getMapName();
                    columns.add(new Column(member, keyPath, sqlIdentifier(column),
                            sqlType(member, mapping == null ? null : mapping.getSqlType()), true));
                    if (table.getPerformerTable() != null && keys.size() == 1)
                        inline = new InlinePerformer(property, identifier(nested.getName()),
                                sqlIdentifier("spp_performer_" + nested.getName()));
                }
                continue;
            }
            if (platformIdentity != null && property.equals(platformIdentity.property())) {
                columns.add(platformIdentity);
            } else if (field.isStoredHere() && (relationships == null
                    || relationships.links().stream().noneMatch(link -> link.property().equals(property)))) {
                addStoredField(columns, mappings, field, property, new HashSet<>());
            }
        }
        var keyColumns = new ArrayList<Column>();
        int expectedKeyColumns = 0;
        for (String path : keys.keySet()) {
            var column = columns.stream().filter(candidate -> candidate.property().equals(path)).findFirst().orElse(null);
            if (column != null) {
                expectedKeyColumns++;
                if (!column.field().isQuantum()) keyColumns.add(column);
                continue;
            }
            // A foreign key that is itself a primary key part contributes every column of the referenced key.
            var parts = foreignKeys.stream().filter(foreign -> foreign.property().equals(path)).map(ForeignKey::column).toList();
            expectedKeyColumns += Math.max(parts.size(), 1);
            keyColumns.addAll(parts);
        }
        if (keyColumns.size() != expectedKeyColumns || !mappings.isEmpty())
            throw unsupported("nested or unmapped columns in " + table.getName());
        if (table.getPerformerTable() != null && relationships == null && inline == null)
            throw unsupported("inline APP performers without a single nested key on " + table.getName());
        if (platformIdentity != null && ownerScoped(table)) {
            // The owner column leads the key: the row is the member of one array of one owner.
            keyColumns.addFirst(platformIdentity);
            columns.addFirst(platformIdentity);
        } else if (platformIdentity != null) {
            keyColumns.add(platformIdentity);
            if (table.isIndependentIdentity()) columns.addFirst(platformIdentity);
        }
        if (columns.stream().map(Column::name).map(name -> name.toUpperCase(Locale.ROOT)).distinct().count() != columns.size())
            throw unsupported("case-insensitive column collision in " + table.getName());
        var indexes = new ArrayList<Index>();
        String prefix = table.getEntity().getName() + ".";
        for (var index : table.getAppIndexes()) {
            var indexedColumns = new ArrayList<String>();
            for (var path : index.getPaths()) {
                var column = columns.stream().filter(c -> (prefix + c.property()).equals(path)).findFirst().orElse(null);
                if (column != null) {
                    indexedColumns.add(column.name());
                    continue;
                }
                var parts = foreignKeys.stream().filter(foreign -> (prefix + foreign.property()).equals(path))
                        .map(foreign -> foreign.column().name()).toList();
                if (parts.isEmpty()) throw unsupported("index path " + path + " on " + table.getName());
                indexedColumns.addAll(parts);
            }
            String suffix = index.declaredName(table);
            String oldSuffix = Objects.toString(index.getName(), Integer.toString(indexes.size() + 1));
            indexes.add(new Index(sqlIdentifier(table.getName() + "_" + suffix),
                    SqlIdentifiers.physicalName("idx_" + table.getName() + "_" + oldSuffix),
                    index.isUnique(), indexedColumns));
        }
        boolean mergeUpdates = updateMergeTables.contains(table.getName());
        // An APP key never makes the same S++ fail to compile: with an external quantum store the quantum columns of an
        // owner table are not in the database, so @updateMerge has nothing to merge there and is ignored.
        if (mergeUpdates && project.quantumReadEntry(domain) != null && columns.stream().anyMatch(column -> column.field().isQuantum())) {
            System.err.println("warning: " + domain.getName() + "." + table.getName() + ": APP @updateMerge is ignored on a table "
                    + "whose quantum values are in an external quantum store");
            mergeUpdates = false;
        }
        // The shape questions of the table are asked of its columns and keys before the Table exists, so that the
        // read-cache kind is a component of the Table (one source for the production emitter and the test variant).
        boolean hasQuantum = columns.stream().anyMatch(column -> column.field().isQuantum());
        boolean hasOrdinary = columns.stream().anyMatch(column -> !column.field().isQuantum() && !keyColumns.contains(column));
        boolean hasRevision = !hasQuantum || hasOrdinary;
        if (mergeUpdates && (inline != null || relationships != null || columns.stream()
                .anyMatch(column -> !column.field().isQuantum() && !keyColumns.contains(column)
                        && (column.property().contains(".") || snapshotColumn(column)))))
            throw unsupported("@updateMerge requires scalar ordinary columns on " + table.getName());
        var readCache = ReadCache.NONE;
        if (table.getReadCache() != null) {
            boolean invocation = "invocation".equals(table.getReadCache());
            if (!invocation && (!"caffeine".equals(table.getReadCache()) || "agreed".equals(table.getCacheConsistency())))
                throw unsupported("readCache: " + table.getReadCache() + ("agreed".equals(table.getCacheConsistency())
                        ? " with consistency: agreed" : "") + " on " + table.getName()
                        + " (the Spring target serves readCache: caffeine only)");
            // Participant-valued columns need more than a shallow copy; role links need more than the row. A stored array
            // of plain values is cloned by the mapper copy, so it does not exclude the table.
            String reason = null;
            if (relationships != null) reason = "the table has role links";
            else if (inline != null) reason = "the table uses inline storage";
            else if (keyColumns.stream().anyMatch(key -> key.property().contains(".")))
                reason = "dotted key " + keyColumns.stream().map(Column::property).filter(key -> key.contains(".")).findFirst().orElseThrow();
            else {
                var excluded = columns.stream().filter(column -> (snapshotColumn(column) && !scalarStoredArray(column))
                        || column.field().isParticipantCollection()).findFirst();
                if (excluded.isPresent()) reason = (snapshotColumn(excluded.get()) ? "participant snapshot column "
                        : "participant collection column ") + excluded.get().property();
            }
            if (reason == null && invocation && !hasQuantum) reason = "invocation read cache needs a quantum column and the table has none";
            if (reason == null) {
                if (!invocation) readCache = ReadCache.SHARED;
                else {
                    readCache = ReadCache.INVOCATION;
                    project.useInvocationReadCache();
                }
            } else {
                // An APP key never makes the same S++ fail to compile, and is never dropped silently.
                System.err.println("warning: " + domain.getName() + "." + table.getName() + ": APP readCache: "
                        + table.getReadCache() + " is ignored on the Spring target: " + reason);
            }
        }
        var result = new Table(table.getEntity(), sqlIdentifier(table.getName()), columns, keyColumns, indexes,
                inline, foreignKeys, relationships, mergeUpdates, readCache);
        if (result.hasRevision() && (result.column("sppRevision") != null
                || columns.stream().anyMatch(column -> REVISION_COLUMN.equals(column.name()))))
            throw unsupported("APP table column or model property reserved for the read revision on " + table.getName());
        return result;
    }

    /** The technical owner property of an owner-scoped member row: its array and owner, never a business fact. */
    static final String OWNER_PROPERTY = "sppOwner";

    /** Whether {@code table} is the default member table of a type whose key is unique only per array and owner. */
    private boolean ownerScoped(AppTable table) {
        return MemberStorage.ownerScoped(domain, table.getEntity().getName()) && table.getAppColumns().size() == 1
                && MemberStorage.OWNER_COLUMN.equals(table.getAppColumns().getFirst().getName());
    }

    private Column platformIdentityColumn(AppTable table) throws CompilationException {
        if (table.getAppColumns().isEmpty()) return null;
        var declared = table.getAppColumns().getFirst();
        if (ownerScoped(table))
            return new Column(new SppField(declared.getType(), OWNER_PROPERTY), OWNER_PROPERTY,
                    sqlIdentifier(declared.getName()), "VARCHAR(" + MemberStorage.OWNER_LENGTH + ")", true);
        if (table.isIndependentIdentity()) {
            String property = "sppStorageIdentity";
            if (table.getAppColumns().size() != 1 || !table.getPrimaryKeys().isEmpty() || !declared.isPrimaryKey()
                    || declared.isObjectBacked() || !"String".equals(declared.getType().getName())
                    || table.getEntity().getField(property) != null)
                throw unsupported("independent identity without a single platform string key on " + table.getName());
            String type = declared.getPrecision() == 0 ? "VARCHAR" : "VARCHAR(" + declared.getPrecision() + ")";
            return new Column(new SppField(declared.getType(), property), property, sqlIdentifier(declared.getName()), type, true);
        }
        var identity = domain.inferSinglePerformerPlatformIdentity(table.getEntity());
        String path = identity.size() == 1 ? identity.getFirst().getObjectIdPath() : "";
        var field = table.getEntity().getField(path);
        if (table.getAppColumns().size() != 1 || !table.getPrimaryKeys().isEmpty()
                || !declared.isPrimaryKey() || declared.isObjectBacked() || field == null || field.isQuantum()
                || !"String".equals(declared.getType().getName()) || !"String".equals(field.getType().getName()))
            throw unsupported("platform column mapping without a single string performer identity on " + table.getName());
        String type = declared.getPrecision() == 0 ? sqlType(field, null) : "VARCHAR(" + declared.getPrecision() + ")";
        return new Column(field, path, sqlIdentifier(declared.getName()), type, true);
    }

    private Relationships relationships(AppTable table) throws CompilationException {
        String relationshipTable = table.getPerformerTable();
        if (!table.isIndependentIdentity() && (relationshipTable == null || relationshipTable.isBlank())) return null;
        if (!table.isIndependentIdentity() || relationshipTable == null || relationshipTable.isBlank())
            throw unsupported("relationship storage outside an independent identity with a separate table on " + table.getName());
        var links = new ArrayList<PerformerLink>();
        for (var performer : domain.roleStoragePerformers(table.getEntity())) {
            String type = identifier(performer.type().getName());
            var target = domain.getRuleBlock().getAllTables().values().stream()
                    .filter(candidate -> candidate.getEntity() == performer.type()).findFirst().orElse(null);
            if (performer.member().isBlank() || target == null || target.getPrimaryKeys().size() != 1)
                throw unsupported("relationship performer without a single local key " + type + " on " + table.getName());
            var key = target.getPrimaryKeys().getFirst();
            if (key.getObjectPath().contains(".") || !"String".equals(javaType(key.getSppField())))
                throw unsupported("relationship performer without a direct string key " + type + " on " + table.getName());
            links.add(new PerformerLink(identifier(performer.slot()), identifier(performer.member()), type,
                    identifier(key.getObjectPath())));
        }
        return new Relationships(sqlIdentifier(relationshipTable), List.copyOf(links));
    }

    private void addStoredField(List<Column> columns, Map<String, com.servpp.lang.models.app.MapperItem> mappings,
                                SppField field, String property, Set<SppClass> ancestors) throws CompilationException {
        if (field.isQuantum() && property.contains("."))
            throw unsupported("embedded quantum column " + property);
        var mapping = mappings.remove(property);
        String name = mapping == null ? property.replace('.', '_') : mapping.getMapName();
        boolean participant = field.getType() instanceof SppClass model && model.getType() != null;
        if (field.isStoredArray() || field.isSnapshotStorageFact() && participant) {
            if (mapping != null || !property.equals(field.getName()) || field.getArrayDimension() > 1)
                throw unsupported("mapped or multidimensional stored snapshot " + property);
            columns.add(new Column(field, property, sqlIdentifier(name), "TEXT", false));
            return;
        }
        if (participant && field.getArrayDimension() == 0 && field.getType() instanceof SppClass model) {
            if (mapping != null || !ancestors.add(model) || field.isPerformerRelation())
                throw unsupported("mapped, cyclic, or materialized participant column " + property);
            for (var member : model.getSppFieldList()) {
                if (member.isStoredHere()) addStoredField(columns, mappings, member, property + "." + member.getName(), ancestors);
            }
            ancestors.remove(model);
            return;
        }
        String type = sqlType(field, mapping == null ? null : mapping.getSqlType());
        columns.add(new Column(field, property, sqlIdentifier(name), type,
                field.isQuantum() || mapping != null && Boolean.TRUE.equals(mapping.getSqlType().isNotnull())));
    }

    private static String sqlType(SppField field, com.servpp.lang.models.app.SQlType mapping) throws CompilationException {
        if (field.getArrayDimension() != 0) throw unsupported("stored collection " + field.getName());
        String type = javaType(field);
        String physical = Objects.toString(field.getPhysicalNumericSpecification(), field.getDeclaredNumericSpecification());
        return switch (type) {
            case "String" -> {
                if (mapping != null && !"String".equals(mapping.getType())) throw unsupported("SQL type conversion on " + field.getName());
                Integer size = mapping == null ? field.getDefaultStringLength() : mapping.getPrecision();
                yield size == null ? "VARCHAR" : "VARCHAR(" + size + ")";
            }
            case "BigDecimal" -> {
                if (mapping != null) throw unsupported("decimal APP column override on " + field.getName());
                var dimensions = NumericBinding.dimensions(physical);
                if (dimensions == null) throw unsupported("unbounded persistent decimal " + field.getName());
                yield "DECIMAL(" + dimensions[0] + ", " + dimensions[1] + ")";
            }
            default -> {
                if (mapping != null) throw unsupported("APP column override on " + field.getName());
                yield switch (type) {
                    case "Integer" -> "INTEGER";
                    case "Long" -> "BIGINT";
                    case "Boolean" -> "BOOLEAN";
                    case "LocalDate" -> "DATE";
                    case "java.time.Instant" -> "TIMESTAMP(3) WITH TIME ZONE";
                    default -> {
                        if (!(field.getType() instanceof SppEnum)) throw unsupported("stored participant field " + field.getName());
                        yield "VARCHAR";
                    }
                };
            }
        };
    }

    static String javaType(SppParameter value) throws CompilationException {
        if (value.getNumericAdapter() != null) throw unsupported("custom numeric value " + value.getName());
        String scalar = switch (value.getType().getName()) {
            case "Date" -> "LocalDate";
            case "DateTime" -> "java.time.Instant";
            case "decimal", "BigDecimal" -> "BigDecimal";
            case "int" -> "Integer";
            case "long" -> "Long";
            case "boolean" -> "Boolean";
            case "String" -> "String";
            default -> {
                if (value.getType().getType() == null)
                    throw unsupported("type " + value.getType().getName() + " on " + value.getName());
                yield identifier(value.getType().getName());
            }
        };
        return value.isParticipantCollection() ? "java.util.List<" + scalar + ">" : scalar + value.getArrayString();
    }

    private void emitMapper(Table table, StringBuilder schema) throws IOException, CompilationException {
        int ddlStart = schema.length();
        emitMapperBody(table, schema);
        var quantum = new ArrayList<TargetEmitExtension.QuantumColumn>();
        for (var column : table.columns())
            if (column.field().isQuantum())
                quantum.add(new TargetEmitExtension.QuantumColumn(table.model().getName() + "." + column.property(),
                        column.name(), column.type()));
        project.recordTable(new TargetEmitExtension.Table(domain.getName(), table.name(), table.model().getName(),
                table.mapper(), table.keys().stream().map(Column::name).toList(), List.copyOf(quantum),
                schema.substring(ddlStart)));
    }

    private void emitMapperBody(Table table, StringBuilder schema) throws IOException, CompilationException {
        var textColumns = table.columns().stream().filter(column -> encodesJdbcText(table, column)).toList();
        if (!textColumns.isEmpty()) {
            project.domainUtility("SppJdbcText", false);
            encodedText.addAll(textColumns);
        }
        String model = table.model().getName();
        var arguments = new ArrayList<String>();
        var conditions = new ArrayList<String>();
        var keyNames = new ArrayList<String>();
        var plainKeys = new ArrayList<String>();
        for (Column key : table.keys()) {
            String parameter = table.keys().size() == 1 ? "id" : "id" + arguments.size();
            arguments.add("@Param(\"" + parameter + "\") " + javaType(key.field()) + " " + parameter);
            conditions.add(key.name() + " = " + parameter(key, parameter));
            keyNames.add(parameter);
            plainKeys.add(javaType(key.field()) + " " + parameter);
        }
        String keyParameters = String.join(", ", arguments);
        String where = String.join(" AND ", conditions);
        var names = new ArrayList<>(table.columns().stream().map(Column::name).toList());
        var parameters = new ArrayList<>(table.columns().stream().map(column -> {
            String binding = parameter(column, column.property());
            return column.field().isQuantum() ? "COALESCE(" + binding + ", 0)" : binding;
        }).toList());
        schema.append("CREATE TABLE ").append(table.name()).append(" (\n");
        var definitions = new ArrayList<>(table.columns().stream().map(c -> "    " + c.name() + " " + storedColumnType(c)
                + (table.keys().size() == 1 && c == table.key() ? " PRIMARY KEY"
                        : c.field().isQuantum() ? " DEFAULT 0 NOT NULL" : c.required() ? " NOT NULL" : "")).toList());
        definitions.addAll(encodedTextConstraints(table));
        if (table.keys().size() > 1)
            definitions.add("    PRIMARY KEY (" + keyColumns(table) + ")");
        if (table.hasRevision()) {
            names.add(REVISION_COLUMN);
            parameters.add("COALESCE(#{sppRevision,jdbcType=VARCHAR}, '0')");
            definitions.add("    " + REVISION_COLUMN + " VARCHAR(36) DEFAULT '0' NOT NULL");
        }
        for (var ordinal : ordinals(table)) {
            names.add(ordinal.column());
            parameters.add("#{" + ordinal.property() + ",jdbcType=" + ordinal.type() + "}");
            definitions.add("    " + ordinal.column() + " " + ordinal.type());
        }
        for (var column : table.columns()) {
            if (!snapshotColumn(column)) continue;
            var field = column.field();
            boolean participantCollection = field.isParticipantCollection();
            String type = participantCollection ? field.getType().getName() : javaType(field);
            emitJsonHandler(type, snapshotHandler(column), participantCollection);
        }
        var inline = table.performer();
        if (inline != null) {
            names.add(inline.column());
            parameters.add("#{" + inline.property() + ",jdbcType=VARCHAR,typeHandler=" + pkg + "." + inline.handler() + "}");
            definitions.add("    " + inline.column() + " TEXT");
            emitJsonHandler(inline.type(), inline.handler(), false);
        }
        schema.append(String.join(",\n", definitions)).append("\n);\n\n");
        if (table.relationships() != null) {
            schema.append("CREATE TABLE IF NOT EXISTS ").append(table.relationships().table()).append(" (\n")
                    .append("    " + ROLE_TYPE + " VARCHAR(255) NOT NULL,\n")
                    .append("    " + ROLE_ID + " VARCHAR(2048) NOT NULL,\n")
                    .append("    " + PERFORMER_TYPE + " VARCHAR(255) NOT NULL,\n")
                    .append("    " + PERFORMER_KEY + " TEXT NOT NULL,\n")
                    .append("    PRIMARY KEY (" + ROLE_TYPE + ", " + ROLE_ID + ", " + PERFORMER_TYPE + ")\n);\n\n");
        }
        for (var index : table.indexes()) {
            schema.append("CREATE ").append(index.unique() ? "UNIQUE " : "").append("INDEX ").append(index.name())
                    .append(" ON ").append(table.name()).append(" (").append(String.join(", ", index.columns())).append(");\n\n");
        }

        var mapper = new StringBuilder("""
                import java.math.BigDecimal;
                import java.time.LocalDate;
                import org.apache.ibatis.annotations.Mapper;
                import org.apache.ibatis.annotations.Param;

                @Mapper
                """);
        if (project.isMultiDomain())
            mapper.append("@org.springframework.stereotype.Component(\"").append(domain.getName()).append('.')
                    .append(table.mapper()).append("\")\n");
        interception = rowCached(table) ? new StringBuilder() : null;
        mapper.append("public interface ").append(table.mapper()).append(" {\n");
        boolean ledger = ledgerReads(table);
        String byId = ledger ? "sppSelectById" : "findById";
        String forUpdate = ledger ? "sppSelectForUpdate" : "findForUpdate";
        line(mapper, 1, model + " " + byId + "(" + keyParameters + ");");
        line(mapper, 1, model + " " + forUpdate + "(" + keyParameters + ");");
        if (ledger) {
            for (var read : List.of("findById:sppSelectById", "findForUpdate:sppSelectForUpdate")) {
                String[] pair = read.split(":");
                line(mapper, 1, "default " + model + " " + pair[0] + "(" + String.join(", ", plainKeys) + ") {");
                line(mapper, 2, "return sppQuantum(" + pair[1] + "(" + String.join(", ", keyNames) + "));");
                line(mapper, 1, "}");
            }
            emitLedgerRead(mapper, table, model);
            // A settlement lock needs the existence and the space ordinals of the row only, no value: the shared
            // cache of the table when it has one (a table this transaction wrote is read from the database there),
            // else one select.
            line(mapper, 1, "default " + model + " sppLocate(" + String.join(", ", plainKeys) + ") {");
            String select = "sppSelectById(" + String.join(", ", keyNames) + ")";
            line(mapper, 2, "return " + select + ";");
            line(mapper, 1, "}");
            if (rowCached(table)) {
                line(interception, 1, "/** Intercepts the lock-free locate of {@code " + table.mapper() + ".sppLocate}: existence and ordinals only. */");
                line(interception, 1, "public static " + model + " locate(" + table.mapper() + " mapper, " + String.join(", ", plainKeys) + ") {");
                line(interception, 2, "return " + cacheHelper(table) + ".read(" + quote(table.name()) + ", " + project.basePackage()
                        + ".SppTxRows.key(" + String.join(", ", keyNames) + "), () -> mapper." + select
                        + ", mapper::sppCopyOrdinary, $located -> $located);");
                line(interception, 1, "}");
            }
        }
        line(mapper, 1, "int insert(" + model + " row);");
        line(mapper, 1, "int delete(" + keyParameters + ");");
        emitRowRegistry(mapper, table, model, keyNames, plainKeys);
        var xml = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN"
                    "https://mybatis.org/dtd/mybatis-3-mapper.dtd">
                """);
        xml.append("<mapper namespace=\"").append(pkg).append('.').append(table.mapper()).append("\">\n");
        line(xml, 1, "<resultMap id=\"row\" type=\"" + pkg + "." + model + "\">");
        boolean storedArrays = !table.storedArrays().isEmpty();
        if (storedArrays)
            line(xml, 2, "<constructor><arg column=\"SPP_REVISION\" javaType=\"string\"/></constructor>");
        for (var key : table.keys()) resultColumn(xml, "id", key);
        for (var column : table.columns()) {
            if (!table.keys().contains(column) && !(ledger && column.field().isQuantum())) resultColumn(xml, "result", column);
        }
        if (table.hasRevision() && !storedArrays) line(xml, 2, "<result property=\"sppRevision\" column=\"SPP_REVISION\"/>");
        for (var ordinal : ordinals(table))
            line(xml, 2, "<result column=\"" + unquoted(ordinal.column()) + "\" property=\"" + ordinal.property() + "\"/>");
        if (inline != null)
            line(xml, 2, "<result property=\"" + inline.property() + "\" column=\""
                    + inline.column().substring(1, inline.column().length() - 1) + "\" typeHandler=\""
                    + pkg + "." + inline.handler() + "\"/>");
        var selected = new ArrayList<>(ledger ? ledgerReadColumns(table, "") : names);
        if (table.relationships() != null) selected.addAll(emitRelationshipResults(xml, table));
        line(xml, 1, "</resultMap>");
        if (table.relationships() != null) emitRelationshipWrites(mapper, xml, table);
        String selectByKey = "SELECT" + sqlList(selected, "    ") + "\nFROM " + table.name() + "\nWHERE " + where;
        sql(xml, "select", byId, " resultMap=\"row\"" + (cachedQuantum(table) ? FRESH_SELECT : ""), selectByKey);
        sql(xml, "select", forUpdate, " resultMap=\"row\"", selectByKey + "\nFOR UPDATE");
        if (cachedQuantum(table)) emitQuantumCacheRead(mapper, xml, table);
        String insert = "INSERT INTO " + table.name() + "\n    " + sqlTuple(names) + "\nVALUES\n    " + sqlTuple(parameters);
        sql(xml, "insert", "insert", "", insert);
        if (capturesInsert(table)) emitInsertImage(mapper, xml, table, names, insert);
        if (domain.getMapsOfClass().values().stream().anyMatch(unit -> unit instanceof SppService service
                && proceeding(service) && service.getServiceBody().getSppLocalVarList().getFirst().getType().getName().equals(model))) {
            line(mapper, 1, "int sppInsertBatch(@Param(\"rows\") java.util.List<" + model + "> rows);");
            var tuple = sqlTuple(parameters).replace("#{", "#{item.");
            sql(xml, "insert", "sppInsertBatch", "", "INSERT INTO " + table.name()
                    + "\n    " + sqlTuple(names) + "\nVALUES\n    <foreach collection=\"rows\" item=\"item\" separator=\",\">"
                    + "\n        " + tuple + "\n    </foreach>");
        }
        sql(xml, "delete", "delete", "", "DELETE FROM " + table.name() + "\nWHERE " + where);
        if (table.mergeUpdates() && !table.ordinary().isEmpty()) {
            emitMergedUpdate(mapper, xml, table, keyParameters, keyNames, where);
        } else if (!table.ordinary().isEmpty()) {
            line(mapper, 1, "int update(" + model + " row);");
            String assignments = table.ordinary().stream().map(c -> c.name() + " = " + parameter(c, c.property())).collect(Collectors.joining(",\n    "));
            assignments += ",\n    " + REVISION_COLUMN + " = #{sppRevision}";
            sql(xml, "update", "update", "", "UPDATE " + table.name() + "\nSET " + assignments
                    + "\nWHERE " + table.keys().stream().map(key -> key.name() + " = " + parameter(key, key.property()))
                            .collect(Collectors.joining(" AND ")));
        }
        if (mergeQuantum(table) && table.ordinary().isEmpty()) {
            line(mapper, 1, "int sppUpdateBalances(" + keyParameters
                    + ", @Param(\"changes\") java.util.Map<String, BigDecimal> changes);");
            sql(xml, "update", "sppUpdateBalances", "", "UPDATE " + table.name() + "\n<set>\n"
                    + String.join("\n", quantumAssignments(table)) + "\n</set>\nWHERE " + where);
        } else if (!mergeQuantum(table)) for (var column : table.columns()) {
            if (!column.field().isQuantum()) continue;
            for (boolean debit : List.of(true, false)) {
                String method = movement(column, debit);
                line(mapper, 1, "int " + method + "(" + keyParameters + ", @Param(\"amount\") BigDecimal amount,");
                line(mapper, 2, "@Param(\"minimum\") BigDecimal minimum, @Param(\"maximum\") BigDecimal maximum);");
                String delta = column.name() + (debit ? " - " : " + ") + "#{amount}";
                sql(xml, "update", method, "", "UPDATE " + table.name() + "\nSET " + column.name() + " = " + delta
                        + "\nWHERE " + where + "\nAND (#{minimum,jdbcType=DECIMAL} IS NULL OR " + delta
                        + " >= #{minimum,jdbcType=DECIMAL})\nAND (#{maximum,jdbcType=DECIMAL} IS NULL OR "
                        + delta + " &lt;= #{maximum,jdbcType=DECIMAL})");
            }
        }
        for (var queries : repositoryQueries.values()) {
            for (var query : queries) {
                if (query.table() == table) emitRepositorySelect(mapper, xml, query);
            }
        }
        for (var lookup : uniqueLookups.entrySet()) {
            if (lookup.getKey().table() == table) emitUniqueLookup(mapper, xml, lookup.getKey(), lookup.getValue());
        }
        if (transferSources.contains(table)) {
            // The transfers of a source transaction are journaled in one multi-row statement before it commits.
            String rows = project.basePackage() + ".SppTxRows";
            line(mapper, 1, "default void recordTransfer(String source, String sourceKey, String destination, String destinationKey,");
            line(mapper, 2, "String amount) {");
            line(mapper, 2, rows + ".journal(this::recordTransfers, new " + rows
                    + ".JournalRow(source, sourceKey, destination, destinationKey, amount));");
            line(mapper, 1, "}");
            line(mapper, 1, "void recordTransfers(@Param(\"rows\") java.util.List<" + rows + ".JournalRow> rows);");
            sql(xml, "insert", "recordTransfers", "", "INSERT INTO " + SpringProjectEmitter.JOURNAL
                    + "\n    (\"SOURCE_ATTRIBUTE\", \"SOURCE_KEY\", \"DESTINATION_ATTRIBUTE\", \"DESTINATION_KEY\", \"AMOUNT\")"
                    + "\nVALUES\n<foreach collection=\"rows\" item=\"row\" separator=\",\">"
                    + "\n    (#{row.source}, #{row.sourceKey}, #{row.destination}, #{row.destinationKey}, #{row.amount})"
                    + "\n</foreach>");
        }
        project.javaFile(pkg, table.mapper(), mapper.append("}\n").toString());
        if (interception != null) emitReadCacheInterception(table);
        project.resource(project.mapperDirectory(domain.getName()) + table.mapper() + ".xml", xml.append("</mapper>\n").toString());
    }

    private static boolean mergeQuantum(Table table) {
        return table.mergeUpdates() && table.columns().stream().anyMatch(SpringDomainEmitter::quantumColumn);
    }

    private static List<String> quantumAssignments(Table table) {
        return table.columns().stream().filter(SpringDomainEmitter::quantumColumn).map(column -> {
            String value = "changes." + changeKey(column);
            return "    <if test=\"" + value + " != null\">" + column.name() + " = "
                    + column.name() + " + #{" + value + "},</if>";
        }).toList();
    }

    private void emitMergedUpdate(StringBuilder mapper, StringBuilder xml, Table table, String keyParameters,
                                  List<String> keyNames, String where) {
        String model = table.model().getName();
        String keys = String.join(", ", keyNames);
        String rows = project.basePackage() + ".SppTxRows";
        line(mapper, 1, "int sppMergeUpdate(" + keyParameters + ", @Param(\"row\") " + model
                + " row, @Param(\"changes\") java.util.Map<String, BigDecimal> changes);");
        line(mapper, 1, "default int update(" + model + " row) {");
        line(mapper, 2, "var proposed = sppCopy(row);");
        for (int i = 0; i < keyNames.size(); i++) {
            line(mapper, 2, "var " + keyNames.get(i) + " = " + getter("row", table.keys().get(i)) + ";");
        }
        line(mapper, 2, "return " + rows + ".stageUpdate(" + quote(table.name()) + ", " + rows + ".key(" + keys + "),");
        line(mapper, 3, "(" + model + " current) -> {");
        line(mapper, 4, "var image = sppCopy(current);");
        for (var column : table.ordinary())
            line(mapper, 4, "image.set" + upper(column.property()) + "(" + getter("proposed", column) + ");");
        line(mapper, 4, "image.setSppRevision(proposed.getSppRevision());");
        line(mapper, 4, "return image;");
        line(mapper, 3, "}, changes -> sppMergeUpdate(" + keys + ", proposed, changes));");
        line(mapper, 1, "}");

        var assignments = new ArrayList<String>();
        assignments.add("    <if test=\"row != null\">");
        for (var column : table.ordinary())
            assignments.add("        " + column.name() + " = " + parameter(column, "row." + column.property()) + ",");
        assignments.add("        " + REVISION_COLUMN + " = #{row.sppRevision},");
        assignments.add("    </if>");
        assignments.addAll(quantumAssignments(table));
        sql(xml, "update", "sppMergeUpdate", "", "UPDATE " + table.name() + "\n<set>\n"
                + String.join("\n", assignments) + "\n</set>\nWHERE " + where);
    }

    // External quantum stores provision positions through the mapper's insert hook and overlay them on reads.
    // Performer links and flattened nested facts require the regular result map.
    private boolean capturesInsert(Table table) {
        // A claiming extension allocates the ordinals of a row in its insert interceptor, which reads the plain row argument.
        return !project.distributedClaimed()
                && table.relationships() == null && table.performer() == null
                && table.columns().stream().noneMatch(column -> column.property().contains("."));
    }

    private void emitInsertImage(StringBuilder mapper, StringBuilder xml, Table table, List<String> names, String insert) throws CompilationException {
        String model = table.model().getName();
        String rows = project.basePackage() + ".SppTxRows";
        var raw = table.columns().stream().filter(column -> snapshotColumn(column)
                || column.field().getType() instanceof SppEnum enumeration && customWireCodes(enumeration)).toList();
        var keyProperties = new ArrayList<String>();
        for (var column : table.columns())
            keyProperties.add((raw.contains(column) ? "raw." : "image.") + column.property());
        if (table.hasRevision()) keyProperties.add("image.sppRevision");
        // Supplying column names makes PgJDBC add INSERT ... RETURNING. Other drivers expose the requested row via
        // getGeneratedKeys. The targets are independent of the business participant and preserve SQL conversions.
        String keyColumns = names.stream().map(name -> name.substring(1, name.length() - 1)).collect(Collectors.joining(","));
        sql(xml, "insert", "insertImage", " useGeneratedKeys=\"true\" keyProperty=\"" + String.join(",", keyProperties)
                + "\" keyColumn=\"" + keyColumns + "\"", insert.replace("#{", "#{row."));
        line(mapper, 1, "int insertImage(@Param(\"row\") " + model + " row, @Param(\"image\") " + model + " image"
                + (raw.isEmpty() ? "" : ", @Param(\"raw\") java.util.Map<String, String> raw") + ");");
        line(mapper, 1, "default int sppInsert(" + model + " row) {");
        line(mapper, 2, "var image = new " + model + "();");
        for (var column : table.keys())
            if (!raw.contains(column)) line(mapper, 2, "image.set" + upper(column.property()) + "(null);");
        if (!raw.isEmpty())
            line(mapper, 2, "var raw = new java.util.HashMap<String, String>();");
        line(mapper, 2, "int count = insertImage(row, image" + (raw.isEmpty() ? "" : ", raw") + ");");
        line(mapper, 2, "if (count != 1) return count;");
        String key = table.keys().stream().map(column -> getter("row", column)).collect(Collectors.joining(", "));
        // A driver may return no image. Non-null returned key parts distinguish that from a persisted row.
        String known = table.keys().stream().map(column -> (raw.contains(column)
                ? "raw.get(" + quote(column.property()) + ")" : getter("image", column)) + " != null")
                .collect(Collectors.joining(" && "));
        line(mapper, 2, "if (" + known + ") {");
        for (var column : table.columns()) {
            String decoded;
            if (snapshotColumn(column)) {
                decoded = "new " + snapshotHandler(column) + "().decodeInserted(raw.get(" + quote(column.property()) + "))";
            } else if (raw.contains(column)) {
                decoded = identifier(column.field().getType().getName()) + ".CodeHandler.fromStoredCode(raw.get("
                        + quote(column.property()) + "))";
            } else if (encodedText.contains(column)) {
                decoded = project.basePackage() + ".SppJdbcText.decode(" + getter("image", column) + ")";
            } else {
                // The regular MyBatis result map leaves a model's defaults alone when the SQL value is null.
                String initial = fieldDefault(column.field(), javaType(column.field()));
                if (initial != null) line(mapper, 3, "if (" + getter("image", column) + " == null) image.set"
                        + upper(column.property()) + "(" + initial + ");");
                continue;
            }
            line(mapper, 3, "image.set" + upper(column.property()) + "(" + decoded + ");");
        }
        String imageKey = table.keys().stream().map(column -> getter("image", column)).collect(Collectors.joining(", "));
        line(mapper, 3, rows + ".inserted(" + quote(table.name()) + ", " + rows + ".key(" + imageKey + "), image);");
        line(mapper, 2, "} else {");
        line(mapper, 3, rows + ".inserted(" + quote(table.name()) + ", " + rows + ".key(" + key + "));");
        line(mapper, 2, "}");
        line(mapper, 2, "return count;");
        line(mapper, 1, "}");
    }

    private static String changeKey(Column column) {
        return "q_" + column.property();
    }

    private String balanceKey(Column column) {
        return quote(changeKey(column));
    }

    /** Project pending movements onto a copy. The registry and MyBatis must retain the unadjusted database image. */
    private void emitBalanceView(StringBuilder mapper, Table table, String model) {
        String rows = project.basePackage() + ".SppTxRows";
        line(mapper, 1, "default " + model + " sppView(" + model + " image, java.util.List<Object> key) {");
        line(mapper, 2, "if (image == null) return null;");
        line(mapper, 2, "var changes = " + rows + ".pending(" + quote(table.name()) + ", key);");
        line(mapper, 2, "if (changes == null) return image;");
        line(mapper, 2, "var copy = sppCopy(image);");
        for (var column : table.columns()) {
            if (!quantumColumn(column)) continue;
            String value = getter("image", column);
            String conversion = switch (column.type()) {
                case "INTEGER" -> ".intValueExact()";
                case "BIGINT" -> ".longValueExact()";
                default -> "";
            };
            if (!conversion.isEmpty()) value = "BigDecimal.valueOf(" + value + ")";
            line(mapper, 2, "if (changes.containsKey(" + balanceKey(column) + ")) copy.set" + upper(column.property())
                    + "(" + value + ".add(changes.get(" + balanceKey(column) + "))" + conversion + ");");
        }
        line(mapper, 2, "return copy;");
        line(mapper, 1, "}");
    }

    /**
     * Mapper defaults over {@code SppTxRows}: in a source transaction each row is locked at most once, a written row is
     * read again only when needed (without a lock), and the read baseline after a write is deferred.
     */
    private void emitRowRegistry(StringBuilder mapper, Table table, String model, List<String> keyNames,
                                 List<String> plainKeys) throws IOException {
        project.domainUtility("SppTxRows", false);
        String rows = project.basePackage() + ".SppTxRows";
        String params = String.join(", ", plainKeys);
        String args = String.join(", ", keyNames);
        String key = rows + ".key(" + args + ")";
        String name = quote(table.name());
        for (var need : List.of("Lock:QUANTUM", "Current:ORDINARY", "Fresh:FULL")) {
            String[] parts = need.split(":");
            line(mapper, 1, "default " + model + " spp" + parts[0] + "(" + params + ") {");
            String read = rows + ".row(" + name + ", " + key + ", " + rows + "." + parts[1]
                    + ", () -> findForUpdate(" + args + "), () -> findById(" + args + "))";
            if (mergeQuantum(table) && parts[1].equals("FULL")) read = "sppView(" + read + ", " + key + ")";
            line(mapper, 2, "return " + read + ";");
            line(mapper, 1, "}");
        }
        if (table.hasQuantum()) {
            line(mapper, 1, "default java.math.BigDecimal sppBalance(" + params + ", String column, java.math.BigDecimal value) {");
            line(mapper, 2, "return " + rows + ".balance(" + name + ", " + key + ", column, value);");
            line(mapper, 1, "}");
            if (mergeQuantum(table)) {
                line(mapper, 1, "default int sppMove(" + params + ", String column, BigDecimal delta) {");
                String write = table.ordinary().isEmpty() ? "sppUpdateBalances(" + args + ", changes)"
                        : "sppMergeUpdate(" + args + ", null, changes)";
                line(mapper, 2, "return " + rows + ".move(" + name + ", " + key + ", column, delta, "
                        + "changes -> " + write + ");");
                line(mapper, 1, "}");
                if (!rowCached(table)) {
                    line(mapper, 1, "default " + model + " sppRead(" + params + ") {");
                    line(mapper, 2, "return sppView(findById(" + args + "), " + key + ");");
                    line(mapper, 1, "}");
                }
                emitBalanceView(mapper, table, model);
            } else {
                line(mapper, 1, "default int sppMoved(int count, " + params + ", String column, java.math.BigDecimal delta) {");
                line(mapper, 2, "return " + rows + ".moved(count, " + name + ", " + key + ", column, delta);");
                line(mapper, 1, "}");
            }
        }
        if (table.relationships() == null && table.keys().stream().noneMatch(column -> column.property().contains("."))) {
            // The rows of a locked list or unique-lookup select are held by the transaction: register them.
            String image = table.keys().stream().map(column -> "(Object) " + getter("$row", column)).collect(Collectors.joining(", "));
            line(mapper, 1, "default java.util.List<" + model + "> sppHeld(boolean locked, java.util.List<" + model + "> rows) {");
            String rowKey = rows + ".key(" + image + ")";
            String held = rows + ".held(locked, " + name + ", rows, $row -> " + rowKey + ")";
            if (mergeQuantum(table)) held += ".stream().map($row -> sppView($row, " + rowKey + ")).toList()";
            line(mapper, 2, "return " + held + ";");
            line(mapper, 1, "}");
        } else {
            line(mapper, 1, "default java.util.List<" + model + "> sppHeld(boolean locked, java.util.List<" + model + "> rows) {");
            line(mapper, 2, "return rows;");
            line(mapper, 1, "}");
        }
        boolean cached = rowCached(table);
        if (cached) {
            // the cache intercepts the query atomic service find-by-key (entry: lookup, a hit returns without the
            // select; exit: the result is stored, absent included); the mapper keeps the transaction row registry only.
            String read = cacheHelper(table) + ".read(" + name + ", " + key + ", () -> mapper.findById(" + args + "), ";
            if (table.hasQuantum()) read += "mapper::sppCopyOrdinary, row -> mapper.sppRefreshQuantum(java.util.List.of(row))"
                    + ".stream().findFirst().orElse(null))";
            else read += "mapper::sppCopy)";
            line(interception, 1, "/** Intercepts the query service find " + model + " by key at its entry and exit. */");
            line(interception, 1, "public static " + model + " findById(" + table.mapper() + " mapper, " + params + ") {");
            line(interception, 2, "return " + read + ";");
            line(interception, 1, "}");
            line(interception, 1, "/** Exit of a write service of the table: the written key leaves the cache at commit. */");
            line(interception, 1, "public static void written(" + params + ") {");
            line(interception, 2, cacheHelper(table) + ".written(" + name + (table.invocationCached() ? "" : ", " + key) + ");");
            line(interception, 1, "}");
            if (mergeQuantum(table) || capturesInsert(table)) {
                String through = "sppQuery.get()";
                if (mergeQuantum(table)) through = "sppView(" + through + ", " + key + ")";
                if (capturesInsert(table)) through = rows + ".readInserted(" + name + ", " + key + ", () -> " + through + ")";
                line(mapper, 1, "default " + model + " sppRead(" + params + ", java.util.function.Supplier<" + model + "> sppQuery) {");
                line(mapper, 2, "return " + through + ";");
                line(mapper, 1, "}");
            }
        } else if (!mergeQuantum(table) && capturesInsert(table)) {
            line(mapper, 1, "default " + model + " sppRead(" + params + ") {");
            line(mapper, 2, "return " + rows + ".readInserted(" + name + ", " + key + ", () -> findById(" + args + "));");
            line(mapper, 1, "}");
        }
        for (var event : List.of("written", "inserted", "deleted")) {
            line(mapper, 1, "default void spp" + upper(event) + "(" + params + ") {");
            if (!table.mergeUpdates() || !event.equals("written"))
                line(mapper, 2, rows + "." + event + "(" + name + ", " + key + ");");
            line(mapper, 1, "}");
        }
        line(mapper, 1, "default " + model + " sppCopy(" + model + " image) {");
        var arrays = table.columns().stream().filter(SpringDomainEmitter::scalarStoredArray).toList();
        if (arrays.isEmpty()) {
            line(mapper, 2, "return image.sppShallowCopy();");
        } else {
            // the shallow copy shares stored arrays with the image; a cached or baseline copy must not
            line(mapper, 2, "var copy = image.sppShallowCopy();");
            for (var column : arrays) {
                String property = upper(column.property());
                line(mapper, 2, "if (copy.get" + property + "() != null) copy.set" + property + "(copy.get" + property + "().clone());");
            }
            line(mapper, 2, "return copy;");
        }
        line(mapper, 1, "}");
        if (table.hasRevision()) {
            line(mapper, 1, "default Object sppWrittenBaseline(boolean defer, String revision, " + params + ") {");
            line(mapper, 2, "return " + rows + ".writtenBaseline(defer, revision, java.util.Arrays.asList((Object) "
                    + String.join(", (Object) ", keyNames) + "), () -> sppCurrent(" + args + "),");
            line(mapper, 4, "(" + model + " image, String written) -> {");
            line(mapper, 5, "var copy = sppCopy(image);");
            line(mapper, 5, "copy.setSppRevision(written);");
            line(mapper, 5, "return copy;");
            line(mapper, 4, "}, " + model + "::getSppRevision);");
            line(mapper, 1, "}");
        }
    }

    private List<String> emitRelationshipResults(StringBuilder xml, Table table) throws IOException {
        var selects = new ArrayList<String>();
        for (var link : table.relationships().links()) {
            emitJsonHandler(link.type(), link.handler(), false);
            String alias = "spp_link_" + link.property();
            line(xml, 2, "<result property=\"" + link.property() + "\" column=\"" + alias
                    + "\" typeHandler=\"" + pkg + "." + link.handler() + "\"/>");
            selects.add("(SELECT rel." + PERFORMER_KEY + "\n"
                    + "     FROM " + table.relationships().table() + " rel\n"
                    + "     WHERE rel." + ROLE_TYPE + " = '" + table.model().getName() + "'\n"
                    + "       AND rel." + ROLE_ID + " = " + table.name() + "." + table.key().name() + "\n"
                    + "       AND rel." + PERFORMER_TYPE + " = '" + link.slot() + "') AS " + alias);
        }
        return selects;
    }

    private static void emitRelationshipWrites(StringBuilder mapper, StringBuilder xml, Table table) {
        String relation = table.relationships().table();
        String role = "'" + table.model().getName() + "'";
        line(mapper, 1, "int insertPerformer(@Param(\"id\") String id, @Param(\"slot\") String slot, @Param(\"key\") String key);");
        line(mapper, 1, "int deletePerformers(@Param(\"id\") String id);");
        sql(xml, "insert", "insertPerformer", "", "INSERT INTO " + relation
                + "\n    (" + ROLE_TYPE + ", " + ROLE_ID + ", " + PERFORMER_TYPE + ", " + PERFORMER_KEY + ")\nVALUES\n    (" + role + ", #{id}, #{slot}, #{key})");
        sql(xml, "delete", "deletePerformers", "", "DELETE FROM " + relation + "\nWHERE " + ROLE_TYPE + " = "
                + role + " AND " + ROLE_ID + " = #{id}");
    }

    private final Set<String> emittedJsonHandlers = new HashSet<>();
    /** Some model of this domain carries a DateTime, also one it plays from another domain (models come before routes). */
    private boolean instantModels;
    private boolean dateModels;
    private boolean decimalModels;
    private boolean participantArrays;
    private static final String FRESH_SELECT = " flushCache=\"true\" useCache=\"false\"";

    private boolean rowCached(Table table) {
        return table.rowCached();
    }

    /** Body of the read-cache interception class of the table whose mapper is being emitted, else null. */
    private StringBuilder interception;

    private static String readCacheInterception(String pkg, Table table) {
        return pkg + "." + table.model().getName() + "ReadCacheInterception";
    }

    /**
     * {@code readCache} on a table expands to the technical service intercepting the table's query
     * atomic services (entry: key lookup, a hit returns without running the query, an absent row included; exit: the
     * result is stored) and its write services at exit (the written primary key is evicted at commit), with the
     * default Caffeine implementer (SppReadCache / SppQuantumReadCache) or the per-invocation one. Static expansion, no
     * proxy and no MyBatis plugin; quantum values are never cached.
     */
    private void emitReadCacheInterception(Table table) throws IOException {
        String name = table.model().getName() + "ReadCacheInterception";
        String kind = table.invocationCached() ? "per invocation" : table.hasQuantum()
                ? "shared, ordinary columns only (quantum values are read from their store on each hit)" : "shared";
        project.javaFile(pkg, name, "/**\n * readCache technical service of " + table.name().replace("\"", "")
                + " (" + kind + "): intercepts the query atomic\n * services of the table at entry (key lookup; a hit returns"
                + " without running the query) and exit (stores the\n * result, an absent row included), and its write services at"
                + " exit (the written key leaves the cache at\n * commit; a cached copy is never written back).\n */\n"
                + "public final class " + name + " {\n  private " + name + "() {}\n\n" + interception + "}\n");
        interception = null;
    }

    /** The unlocked read of a row by key: through the read-cache interception when the table has one. */
    private String cachedFind(Table table, String mapper, String key) {
        if (rowCached(table)) {
            String find = readCacheInterception(pkg, table) + ".findById(" + mapper + ", " + key + ")";
            return mergeQuantum(table) || capturesInsert(table) ? mapper + ".sppRead(" + key + ", () -> " + find + ")" : find;
        }
        return mapper + (mergeQuantum(table) || capturesInsert(table) ? ".sppRead(" : ".findById(") + key + ")";
    }

    /** Exit of a write service: the read-cache interception evicts the written key. */
    private static void writtenExit(StringBuilder java, int depth, SpringDomainEmitter owner, Table table, String key) {
        if (owner.rowCached(table)) line(java, depth, readCacheInterception(owner.pkg, table) + ".written(" + key + ");");
    }

    /** Exit of an insert service: the absent entry of the key leaves the cache (a key part still unknown: the table). */
    private void insertedExit(StringBuilder java, int depth, Table table, String key) {
        if (!capturesInsert(table) || table.sharedCached()) writtenExit(java, depth, this, table, key);
    }

    private boolean cachedQuantum(Table table) {
        return table.hasQuantum() && rowCached(table);
    }

    /**
     * An external quantum store that reads the values itself (TargetEmitExtension#quantumReadEntry): the rows of a
     * quantum-owning table are selected without their quantum columns, which the table may keep but which are not the
     * values, and every generated read takes the values from the store through {@code
     * sppQuantum}. Community output is unchanged.
     */
    private boolean ledgerReads(Table table) throws CompilationException {
        if (!table.hasQuantum() || project.quantumReadEntry(domain) == null) return false;
        return true;
    }

    /** The selected columns of a row read from the store: every column except the quantum ones, prefixed. */
    private List<String> ledgerReadColumns(Table table, String prefix) throws CompilationException {
        var columns = new ArrayList<String>();
        for (var column : table.columns()) if (!column.field().isQuantum()) columns.add(prefix + column.name());
        if (table.hasRevision()) columns.add(prefix + REVISION_COLUMN);
        for (var ordinal : ordinals(table)) columns.add(prefix + ordinal.column());
        if (table.performer() != null) columns.add(prefix + table.performer().column());
        return columns;
    }

    /**
     * {@code sppQuantum}: the values of the quantum fields of rows read without them, in one read of the external
     * store by the space ordinals kept in each row. A row without a key is left as read.
     */
    private void emitLedgerRead(StringBuilder mapper, Table table, String model) throws CompilationException {
        var quantum = table.columns().stream().filter(column -> column.field().isQuantum()).toList();
        String entry = project.basePackage() + "." + project.quantumReadEntry(domain);
        String key = table.keys().size() == 1 ? getter("$row", table.key())
                : project.basePackage() + ".SppScalarSettlement.compositeKey(" + table.keys().stream()
                        .map(column -> getter("$row", column)).collect(Collectors.joining(", ")) + ")";
        int width = quantum.size();
        line(mapper, 1, "default java.util.List<" + model + "> sppQuantum(java.util.List<" + model + "> rows) {");
        line(mapper, 2, "if (rows.isEmpty()) return rows;");
        line(mapper, 2, "int $size = rows.size() * " + width + ";");
        line(mapper, 2, "var $attributes = new String[$size];");
        line(mapper, 2, "var $rows = new Object[$size];");
        line(mapper, 2, "var $ordinals = new Integer[$size];");
        line(mapper, 2, "for (int $i = 0; $i < rows.size(); $i++) {");
        line(mapper, 3, "var $row = rows.get($i);");
        line(mapper, 3, "Object $key = $row == null ? null : " + key + ";");
        line(mapper, 3, "if ($key == null) continue;");
        for (int index = 0; index < width; index++) {
            var column = quantum.get(index);
            String at = "$i * " + width + " + " + index;
            line(mapper, 3, "$attributes[" + at + "] = " + quote(model + "." + column.property()) + ";");
            line(mapper, 3, "$rows[" + at + "] = $key;");
            line(mapper, 3, "$ordinals[" + at + "] = " + getter("$row", ordinalProperty(column)) + ";");
        }
        line(mapper, 2, "}");
        line(mapper, 2, "var $values = " + entry + "($attributes, $rows, $ordinals);");
        line(mapper, 2, "for (int $i = 0; $i < rows.size(); $i++) {");
        line(mapper, 3, "if ($attributes[$i * " + width + "] == null) continue;");
        line(mapper, 3, "var $row = rows.get($i);");
        for (int index = 0; index < width; index++) {
            var column = quantum.get(index);
            String value = "$values.get($i * " + width + " + " + index + ")";
            String converted = switch (column.type()) {
                case "INTEGER" -> value + " == null ? null : " + value + ".intValueExact()";
                case "BIGINT" -> value + " == null ? null : " + value + ".longValueExact()";
                default -> value;
            };
            line(mapper, 3, "$row.set" + upper(column.property()) + "(" + converted + ");");
        }
        line(mapper, 2, "}");
        line(mapper, 2, "return rows;");
        line(mapper, 1, "}");
        line(mapper, 1, "default " + model + " sppQuantum(" + model + " row) {");
        line(mapper, 2, "if (row != null) sppQuantum(java.util.List.of(row));");
        line(mapper, 2, "return row;");
        line(mapper, 1, "}");
    }

    /** The generated list select {@code method}: the rows of {@code select} (no quantum columns) with their values. */
    private static void emitLedgerSelect(StringBuilder mapper, String model, String method, String select,
                                         List<String> arguments) {
        var declared = arguments.stream().map(argument -> argument.replaceFirst("^@Param\\(\"[^\"]*\"\\) ", "")).toList();
        var names = declared.stream().map(argument -> argument.substring(argument.lastIndexOf(' ') + 1)).toList();
        line(mapper, 1, "default java.util.List<" + model + "> " + method + "(" + String.join(", ", declared) + ") {");
        line(mapper, 2, "return sppQuantum(" + select + "(" + String.join(", ", names) + "));");
        line(mapper, 1, "}");
    }

    private String cacheHelper(Table table) {
        String helper;
        if (table.invocationCached()) helper = "SppInvocationReadCache";
        else {
            project.useReadCache();
            helper = table.hasQuantum() ? "SppQuantumReadCache" : "SppReadCache";
        }
        return project.basePackage() + "." + helper;
    }

    private void emitQuantumCacheRead(StringBuilder mapper, StringBuilder xml, Table table) throws IOException, CompilationException {
        if (table.sharedCached()) project.domainUtility("SppQuantumReadCache", false);
        String model = table.model().getName();
        var quantum = table.columns().stream().filter(column -> column.field().isQuantum()).toList();
        line(mapper, 1, "default " + model + " sppCopyOrdinary(" + model + " image) {");
        // The quantum properties keep the model's field defaults, as a new model has them.
        line(mapper, 2, "var copy = image.sppShallowCopy();");
        for (var column : table.columns().stream().filter(SpringDomainEmitter::scalarStoredArray).toList()) {
            String property = upper(column.property());
            line(mapper, 2, "if (copy.get" + property + "() != null) copy.set" + property + "(copy.get" + property + "().clone());");
        }
        if (!ledgerReads(table) && !quantum.isEmpty()) {
            line(mapper, 2, "var blank = new " + model + "();");
            for (var column : quantum)
                line(mapper, 2, "copy.set" + upper(column.property()) + "(blank.get" + upper(column.property()) + "());");
        }
        // With an external store the image holds no quantum value at all, not even a field default.
        if (ledgerReads(table)) for (var column : quantum) line(mapper, 2, "copy.set" + upper(column.property()) + "(null);");
        line(mapper, 2, "return copy;");
        line(mapper, 1, "}");
        if (ledgerReads(table)) {
            // A hit refreshes the values from the external store by the ordinals in the cached row.
            line(mapper, 1, "default java.util.List<" + model + "> sppRefreshQuantum(java.util.List<" + model + "> rows) {");
            line(mapper, 2, "return sppQuantum(rows);");
            line(mapper, 1, "}");
            return;
        }
        line(mapper, 1, "java.util.List<" + model + "> sppReadQuantum(@Param(\"rows\") java.util.List<" + model + "> rows);");
        line(mapper, 1, "default java.util.List<" + model + "> sppRefreshQuantum(java.util.List<" + model + "> rows) {");
        line(mapper, 2, "if (rows.isEmpty()) return rows;");
        String key = table.keys().stream().map(column -> "(Object) " + getter("row", column)).collect(Collectors.joining(", "));
        line(mapper, 2, "var current = new java.util.HashMap<java.util.List<Object>, " + model + ">();");
        line(mapper, 2, "for (var row : sppReadQuantum(rows)) current.put(java.util.Arrays.asList(" + key + "), row);");
        line(mapper, 2, "var refreshed = new java.util.ArrayList<" + model + ">(rows.size());");
        line(mapper, 2, "for (var row : rows) {");
        line(mapper, 3, "var balances = current.get(java.util.Arrays.asList(" + key + "));");
        line(mapper, 3, "if (balances == null) continue;");
        for (var column : quantum)
            line(mapper, 3, "row.set" + upper(column.property()) + "(" + getter("balances", column) + ");");
        line(mapper, 3, "refreshed.add(row);");
        line(mapper, 2, "}");
        line(mapper, 2, "return refreshed;");
        line(mapper, 1, "}");
        var selected = Stream.concat(table.keys().stream(), quantum.stream()).map(Column::name).collect(Collectors.toCollection(ArrayList::new));
        // With stored arrays the row mapping takes the revision as a constructor argument, so the select must carry it.
        if (!table.storedArrays().isEmpty() && table.hasRevision()) selected.add(REVISION_COLUMN);
        var conditions = table.keys().stream().map(column -> column.name() + " = " + parameter(column, "row." + column.property())).toList();
        // The normal result mapping also runs the deployed ledger interceptor (for example QService).
        sql(xml, "select", "sppReadQuantum", " resultMap=\"row\"" + FRESH_SELECT,
                "SELECT" + sqlList(selected, "    ") + "\nFROM " + table.name() + "\nWHERE "
                        + "<foreach collection=\"rows\" item=\"row\" separator=\" OR \">("
                        + String.join(" AND ", conditions) + ")</foreach>");
    }

    private void emitJsonHandler(String model, String name, boolean collection) throws IOException {
        if (!emittedJsonHandlers.add(name)) return;
        project.useJsonColumns();
        String type = collection ? "java.util.List<" + model + ">" : model;
        project.javaFile(pkg, name, """
                import java.math.BigDecimal;
                import java.time.LocalDate;
                import %s.JsonColumnHandler;

                public final class %s extends JsonColumnHandler<%s> {
                    public %s() {
                        super(%s.class, %s);
                    }
                }
                """.formatted(project.basePackage(), name, type, name, model, collection));
    }

    private static String keyColumns(Table table) {
        return table.keys().stream().map(Column::name).collect(Collectors.joining(", "));
    }

    private static String movement(Column column, boolean debit) {
        return (debit ? "debit" : "credit") + upper(column.property());
    }

    private void resultColumn(StringBuilder xml, String element, Column column) {
        String label = column.name().substring(1, column.name().length() - 1);
        String handler = columnHandler(column);
        String typeHandler = handler == null ? "" : " typeHandler=\"" + handler + "\"";
        line(xml, 2, "<" + element + " column=\"" + label + "\" property=\"" + column.property() + "\"" + typeHandler + "/>");
    }

    private static void sql(StringBuilder xml, String tag, String id, String attributes, String sql) {
        xml.append('\n');
        line(xml, 1, "<" + tag + " id=\"" + id + "\"" + attributes + ">");
        for (var part : sql.split("\n")) line(xml, 2, part);
        line(xml, 1, "</" + tag + ">");
    }

    private static String sqlList(List<String> items, String indent) {
        String compact = String.join(", ", items);
        return compact.length() <= 88 && !compact.contains("\n")
                ? " " + compact : "\n" + indent + String.join(",\n" + indent, items);
    }

    private static String sqlTuple(List<String> items) {
        String values = sqlList(items, "        ");
        return values.startsWith("\n") ? "(" + values + "\n    )" : "(" + values.stripLeading() + ")";
    }

    private void emitScenario(StringBuilder java, SppScenario scenario) throws IOException, CompilationException {
        String name = identifier(scenario.getFuncName());
        var rawStatements = scenario.getServiceBody().getSppServiceCallList();
        boolean revisions = !scenario.isReadonly() && needsRevisions(rawStatements);
        revisionTracking.put(scenario, revisions);
        boolean readOnlyParallel = scenario.getScenarioType() == parallel && scenario.isReadonly()
                && queryCalls(rawStatements);
        project.lower(domain.getName() + "." + name, () -> {
            if (scenario.getScenarioType() != serial && !readOnlyParallel)
                throw unsupported("scenario execution mode on " + name);
        });
        var participants = scenario.getServiceBody().getSppLocalVarList();
        String signature = signature(participants);
        String request = upper(name) + "Request";
        boolean traced = !scenario.getTechnicalBindings().isEmpty();
        boolean intercepted = scenarioHooks(scenario);
        var header = inputHeader(scenario);
        if (header != null) inputHeaders.add(header);
        String wire = wireSignature(participants);
        if (header != null) wire += (wire.isEmpty() ? "" : ", ")
                + "@com.fasterxml.jackson.annotation.JsonProperty(\"AppHeader\") "
                + upper(plainName(header.getName())) + " appHeader";
        var statements = serialStatements(scenarioBody(rawStatements));
        boolean nestedOutcome = containsStatement(statements, statement -> statement instanceof TransactionBlock block
                && !propagation(block).equals("REQUIRED"));
        var order = com.servpp.lang.models.app.OrderKeyPolicy.of(scenario);
        if (order != null) project.orderKeys = true;
        boolean transaction = order == null && !traced && !nestedOutcome && statements.size() == 1 && statements.getFirst() instanceof TransactionBlock;
        if (transaction && containsStatement(((TransactionBlock) statements.getFirst()).getTransactionCallList(),
                statement -> statement instanceof ExecuteBlock group && isSerialBlock(group)
                        && containsStatement(group.getExecuteCallList(), SpringDomainEmitter::isCheck)))
            transaction = false;
        // an optimistic step replays outside its transaction, so the scenario does not hold one of its own.
        if (transaction && optimisticRetries(scenario) > 0
                && com.servpp.lang.emit.native_.TxEmit.retryable(scenario, statements, (TransactionBlock) statements.getFirst()))
            transaction = false;
        if (transaction) {
            var block = (TransactionBlock) statements.getFirst();
            project.lower(domain.getName() + "." + name, () -> validateTransaction(scenario, block));
            statements = serialStatements(scenario.transactionStatementsInSourceOrder(block));
        }
        if (statements.isEmpty()) throw unsupported("empty scenario " + name);
        java.append('\n');
        scenarioRequests.put(scenarioClass(name), "\n    public record " + request + "(" + wire + ") { }\n");
        if (intercepted) {
            project.useScenarioTechnicalHooks();
            java.append(InterceptEmit.frameMembers(scenario, quote(domain.getName() + "." + scenario.getFuncName()),
                    "com.servpp.service.runtime.GeneratedServiceKind.", binding -> {
                        if (!INVOCATION_TRACE_TYPE.equals(binding.implementation().className()))
                            return InterceptEmit.configuredHook(binding);
                        project.useFrameTrace();
                        return project.basePackage() + ".InvocationTrace.technicalHook("
                                + quote(binding.implementation().configuration().getOrDefault("logger", "spp.invocations")) + ")";
                    }));
        }
        line(java, 1, "/** " + sourceDoc(scenario, name) + " */");
        if (traced) {
            line(java, 1, "public " + request + " " + name + "(" + signature + ") {");
            String invocationArgs = arguments(participants);
            String invoke = "() -> execute" + upper(name) + "(" + invocationArgs + ")";
            if (intercepted) {
                String input = "new " + request + "(" + invocationArgs + ")";
                if (header != null) {
                    line(java, 2, "return $sppEntry(new " + request + "("
                            + (invocationArgs.isEmpty() ? "null" : invocationArgs + ", null") + "));");
                    line(java, 1, "}");
                    java.append('\n');
                    line(java, 1, request + " $sppEntry(" + request + " $input) {");
                    var accessors = participants.stream().map(p -> "$input." + p.getParticipantWireName() + "()")
                            .collect(Collectors.joining(", "));
                    invoke = "() -> execute" + upper(name) + "(" + accessors + ")";
                    input = "$input";
                }
                if (scenario.isReadonly()) invoke = "() -> $transactions.readOnly(" + invoke + ")";
                line(java, 2, "return " + project.basePackage() + ".ScenarioTechnicalHooks.invoke("
                        + request + ".class, " + input + ", this::$sppIntercept, " + invoke + ");");
            } else line(java, 2, "return " + traceStart(scenario) + ".supply(" + invoke + ");");
            line(java, 1, "}");
            java.append('\n');
        }
        if (!traced && (transaction || scenario.isReadonly()))
            line(java, 1, scenario.isReadonly() ? "@Transactional(readOnly = true)" : "@Transactional");
        var workingSignature = new ArrayList<String>();
        for (var participant : participants) {
            String argument = variable(participant.getName());
            workingSignature.add(javaType(participant) + " " + (isScenarioParticipant(participant) ? "$input_" : "") + argument);
        }
        line(java, 1, (traced ? "private " + request + " execute" + upper(name) : "public " + request + " " + name) + "("
                + String.join(", ", workingSignature) + ") {");
        if (project.usesInvocationReadCache())
            line(java, 2, "try (var $readScope = " + project.basePackage() + ".SppInvocationReadCache.open()) {");
        for (var participant : participants) {
            if (isScenarioParticipant(participant)) {
                String argument = variable(participant.getName());
                String input = "$input_" + argument;
                String fresh = participant.isParticipantCollection() ? "java.util.ArrayList<"
                        + identifier(participant.getType().getName()) + ">" : javaType(participant);
                line(java, 2, "var " + argument + " = Objects.requireNonNullElseGet(" + input + ", " + fresh + "::new);");
            }
        }
        if (order != null) {
            String inputs = arguments(participants) + (header == null ? "" : ", null");
            line(java, 2, "var $claim = " + order.begin("$jdbc.getDataSource()", false) + ";");
            line(java, 2, "if ($claim.result() != null) {");
            line(java, 3, "if ($claim.result().equals(\"success\")) return new " + request + "(" + inputs + ");");
            line(java, 3, "throw BusinessException.checkRejection($claim.result());");
            line(java, 2, "}");
            if (order.previous() != null) line(java, 2, order.assignPrevious(false));
            line(java, 2, "try {");
        }
        var execution = new StringBuilder();
        var entry = java;
        java = execution;
        if (scenario.isUsesSystemResult()) {
            line(java, 2, "var " + variable("ResultInfo") + " = new ResultInfo();");
            line(java, 2, variable("ResultInfo") + ".setStatus(\"PENDING\");");
            line(java, 2, variable("ResultInfo") + ".setHandled(false);");
            line(java, 2, "$work.identify(" + variable("ResultInfo") + ");");
            for (var participant : participants) {
                if (participant.getArrayDimension() == 0 && participant.getType() instanceof SppClass model
                        && model.getField("resultInfo") != null && model.getField("resultInfo").isSystemResult())
                    line(java, 2, variable(participant.getName()) + ".setResultInfo(" + variable("ResultInfo") + ");");
            }
        }
        queryOrdinal = 0;
        if (transaction && statements.size() >= 5) {
            var steps = new StringBuilder();
            emitScenarioStatements(steps, scenario, statements, true);
            emitScenarioStage(java, scenario, statements, steps, "Transaction");
        } else if (!transaction && optimisticRetries(scenario) > 0) emitOptimisticSteps(java, scenario, participants, statements);
        else emitScenarioStatements(java, scenario, statements, transaction);
        if (scenario.isUsesSystemResult()) {
            String system = variable("ResultInfo");
            line(java, 2, "if (\"PENDING\".equals(" + system + ".getStatus())) " + system + ".setStatus(\"SUCCEEDED\");");
        }
        if (uses(execution.toString(), "$sourceRejection"))
            line(java, 2, "if ($sourceRejection.get() != null) throw $sourceRejection.get();");
        String body = execution.toString();
        if (uses(body, "$work")) {
            line(entry, 2, "var $work = " + (!revisions ? "UnitOfWork.withoutRevisions()"
                    : transactionCount(rawStatements) <= 1 ? "UnitOfWork.deferringWriteBaselines()" : "new UnitOfWork()") + ";");
        }
        if (uses(body, "$sourceRejection"))
            line(entry, 2, "var $sourceRejection = new java.util.concurrent.atomic.AtomicReference<BusinessException>();");
        java = entry.append(body);
        String result = arguments(participants);
        if (header != null) result += result.isEmpty() ? "null" : ", null";
        if (order != null) line(java, 2, "$claim.finish(" + order.appliedTest(false) + ");");
        if (transaction && coordinated(scenario) && isWebScenario(scenario.getFuncName()))
            line(java, 2, project.basePackage() + ".ScenarioResponse.checkpoint(new " + request + "(" + result + "));");
        line(java, 2, "return new " + request + "(" + result + ");");
        if (order != null) {
            line(java, 2, "} catch (BusinessException rejected) {");
            line(java, 3, "if (rejected.isCheckRejection()) $claim.finish(false);");
            line(java, 3, "throw rejected;");
            line(java, 2, "}");
        }
        if (project.usesInvocationReadCache()) line(java, 2, "}");
        line(java, 1, "}");
    }

    private int optimisticRetries(SppScenario scenario) {
        return scenario.isReadonly() ? 0 : InterfaceDeclarations.optimisticRetries(domain);
    }

    /**
     * The optimistic-step rule on Spring: a serial read, calculation and versioned write (or quantum transfer) that ends at a
     * top-level transaction is replayed after that transaction rolled back with PERSISTENCE_VERSION_CONFLICT or with a
     * quantum bound rejection raised by the transfer ({@code BusinessException.isBoundRejection()}; an explicit reject
     * naming QUANTUM_BOUND_REJECTED is not replayed). The step's participants (facts, read
     * baselines, identification) return to their state at the start of the step, then the reads run again. Steps are
     * grouped and selected with the native rule ({@code TxEmit.retryable}); a step inside a caller's transaction is not
     * replayed (its rollback is not confirmed).
     */
    private void emitOptimisticSteps(StringBuilder java, SppScenario scenario, List<SppLocalVar> participants,
                                     List<IServiceBodyStatement> statements) throws CompilationException {
        int first = 0, emitted = 0;
        for (int i = 0; i < statements.size(); i++) {
            var statement = statements.get(i);
            if (com.servpp.lang.emit.native_.TxEmit.continuesStep(statement)) continue;
            var step = statements.subList(first, i + 1);
            if (statement instanceof TransactionBlock block && com.servpp.lang.emit.native_.TxEmit.retryable(scenario, step, block)) {
                if (emitted < first) emitScenarioStatements(java, scenario, statements.subList(emitted, first), false);
                var body = new StringBuilder();
                emitScenarioStatements(body, scenario, step, false);
                String checkpoint = "$retry" + queryOrdinal++;
                line(java, 2, "{");
                var names = new ArrayList<String>();
                for (var participant : participants) names.add(variable(participant.getName()));
                line(java, 3, "var " + checkpoint + " = $work.checkpoint(" + String.join(", ", names) + ");");
                line(java, 3, "for (int $attempt = 0; ; $attempt++) {");
                line(java, 4, "try {");
                java.append(body.toString().indent(6));
                line(java, 5, "break;");
                line(java, 4, "} catch (BusinessException $conflict) {");
                line(java, 5, "if (!(\"PERSISTENCE_VERSION_CONFLICT\".equals($conflict.getMessage())");
                line(java, 7, "|| $conflict.isBoundRejection())");
                line(java, 7, "|| $attempt >= " + InterfaceDeclarations.optimisticRetries(domain));
                line(java, 7, "|| org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())");
                line(java, 6, "throw $conflict;");
                line(java, 5, checkpoint + ".run();");
                line(java, 4, "}");
                line(java, 3, "}");
                line(java, 2, "}");
                emitted = i + 1;
            }
            first = i + 1;
        }
        if (emitted < statements.size()) emitScenarioStatements(java, scenario, statements.subList(emitted, statements.size()), false);
    }

    private static boolean isScenarioParticipant(SppParameter value) {
        return value.isParticipantCollection() || value.getArrayDimension() == 0
                && value.getType() instanceof SppClass model && model.getType() != null;
    }

    private String traceStart(SppService service) {
        project.useInvocationTrace();
        String kind = service instanceof SppScenario ? "SCENARIO"
                : "ATOMIC_" + service.getServiceType().name().toUpperCase(Locale.ROOT);
        String hooks = service.getTechnicalBindings().stream()
                .filter(binding -> INVOCATION_TRACE_TYPE.equals(binding.implementation().className())).map(binding ->
                "new " + project.basePackage() + ".InvocationTrace.Hook(" + quote(binding.phase()) + ", "
                        + quote(binding.implementation().configuration().getOrDefault("logger", "spp.invocations")) + ")")
                .collect(Collectors.joining(", "));
        return "$invocationTrace.begin(" + quote(domain.getName() + "." + service.getFuncName()) + ", "
                + quote(kind) + ", java.util.List.of(" + hooks + "))";
    }

    private void emitTrace(StringBuilder java, SppService service, StringBuilder body) {
        if (service.getTechnicalBindings().isEmpty() || proceeding(service)) {
            java.append(body);
            return;
        }
        line(java, 2, traceStart(service) + ".run(() -> {");
        java.append(body.toString().indent(4));
        line(java, 2, "});");
    }

    private void validateTransaction(SppScenario scenario, TransactionBlock block) throws CompilationException {
        if (!Set.of("REQUIRED", "REQUIRES_NEW", "NESTED").contains(propagation(block))
                || !Set.of("", "DB", "LOCAL").contains(Objects.toString(block.getDeclaredMode(), ""))
                && !(project.distributedClaimed() && Set.of("SAGA", "AT", "TCC", "QUANTUM").contains(block.getDeclaredMode())))
            throw unsupported("transaction mode " + block.getDeclaredMode() + " or propagation " + block.getPropagation()
                    + " on " + scenario.getFuncName());
        if (block.isSourcePlan() && propagation(block).equals("NESTED"))
            throw unsupported("NESTED propagation in an APP source transaction plan on " + scenario.getFuncName());
        var statements = serialStatements(scenario.transactionStatementsInSourceOrder(block));
        if (!"LOCAL".equals(block.getDeclaredMode()) && !project.distributedClaimed() && statements.size() > 1
                && containsStatement(statements, SpringDomainEmitter::isQuantumStatement))
            throw unsupported("combined quantum settlement outside a LOCAL source transaction on " + scenario.getFuncName());
        if (block.isParallelOrdinaryUpdates() && !"LOCAL".equals(block.getDeclaredMode()) && !project.distributedClaimed()
                && statements.size() > 1 && !independentInserts(statements))
            throw unsupported("APP parallel ordinary updates with possible dependencies on " + scenario.getFuncName());
    }

    private static String propagation(TransactionBlock block) {
        return Objects.toString(block.getPropagation(), "REQUIRED").toUpperCase(Locale.ROOT);
    }

    private boolean independentInserts(List<IServiceBodyStatement> statements) {
        var targets = new HashSet<Table>();
        for (var statement : statements) {
            if (!(statement instanceof SppServiceCall call) || call.getCallee() == null) return false;
            var service = call.getCallee();
            if (!service.isImplicitParticipantCrud() || !"insert".equals(service.getPersistenceOperation())
                    || service.hasLocalServiceBinding() || !service.getOwnedRoleWrites().isEmpty()
                    || !service.getTechnicalBindings().isEmpty() || service.getScopeItem() != null
                    && !service.getScopeItem().getBusinessNumbers().isEmpty()) return false;
            var table = tables.get(service.getImplicitCrudTarget().getName());
            if (table == null || !targets.add(table)) return false;
        }
        return true;
    }

    /**
     * The source transaction blocks of a scenario, nested ones included. With at most one, every write of the scenario
     * runs in that transaction, so a baseline remembered after a write is only checked while it still holds the row.
     */
    static int transactionCount(List<IServiceBodyStatement> statements) {
        if (statements == null) return 0;
        int count = 0;
        for (var statement : statements) {
            if (statement instanceof TransactionBlock) count++;
            if (statement instanceof ServiceBaseBody block) count += transactionCount(block.getSppServiceCallList());
            if (statement instanceof SppServiceCall call) count += transactionCount(call.getGuardStatements());
        }
        return count;
    }

    private boolean upsertWritesBackMembers(String type) {
        var table = tables.get(type);
        return table != null && writesBackMembers(table.model());
    }

    private boolean needsRevisions(List<IServiceBodyStatement> statements) {
        if (statements == null) return false;
        for (var statement : statements) {
            if (statement instanceof SppServiceCall call) {
                if (needsRevisions(call.getGuardStatements())) return true;
                var callee = call.getCallee();
                if (callee != null && (callee.hasLocalServiceBinding()
                        || needsExplicitPersistence(callee) && callee.getScopeItem().getPersistenceRules().stream()
                                .anyMatch(rule -> Set.of("update", "delete").contains(rule.operation())
                                        // an upsert of an owner with stored members writes them back,
                                        // which needs the read baselines of the members.
                                        || "upsert".equals(rule.operation()) && upsertWritesBackMembers(rule.objectType()))
                        || callee.isImplicitParticipantCrud() && callee.getServiceType() == update
                        && Set.of("update", "delete").contains(Objects.toString(callee.getPersistenceOperation(), "update")))) return true;
            } else if (statement instanceof ConditionalBlock conditional) {
                if (needsRevisions(conditional.getThenStatements()) || needsRevisions(conditional.getElseStatements()))
                    return true;
            } else if (statement instanceof TransactionFailureBlock handler) {
                if (needsRevisions(handler.getTransaction().getSppServiceCallList())
                        || needsRevisions(handler.getFailureHandler().getExecuteCallList())) return true;
            } else if (statement instanceof ServiceBaseBody block && needsRevisions(block.getSppServiceCallList())) {
                return true;
            }
        }
        return false;
    }

    private static boolean queryCalls(List<IServiceBodyStatement> statements) {
        return statements != null && !statements.isEmpty() && statements.stream().allMatch(statement ->
                statement instanceof SppServiceCall call && call.getCallee() != null
                        && call.getCallee().getServiceType() == query);
    }

    private void emitScenarioStatements(StringBuilder java, SppScenario scenario, List<IServiceBodyStatement> statements,
                                        boolean transaction) throws CompilationException {
        emitScenarioStatements(java, scenario, statements, transaction, null);
    }

    private void emitScenarioStatements(StringBuilder java, SppScenario scenario, List<IServiceBodyStatement> statements,
                                        boolean transaction, String checkExit) throws CompilationException {
        String name = scenario.getFuncName();
        boolean writable = transaction && !scenario.isReadonly();
        project.lower(domain.getName() + "." + name, () -> {
            if (!writable && statements.stream().anyMatch(SpringDomainEmitter::isQuantumStatement))
                throw unsupported("quantum settlement without a writable source transaction on " + name);
        });
        for (var statement : statements) {
            project.lower(domain.getName() + "." + name,
                    () -> emitScenarioStatement(java, scenario, statement, transaction, checkExit));
        }
    }

    private void emitScenarioStatement(StringBuilder java, SppScenario scenario, IServiceBodyStatement statement,
                                       boolean transaction, String checkExit) throws CompilationException {
        String name = scenario.getFuncName();
        boolean writable = transaction && !scenario.isReadonly();
        if (statement instanceof ExecuteBlock group && group.getScenarioType() == parallel) {
            project.lower(domain.getName() + "." + name, () -> {
                if (writable || !queryCalls(group.getSppServiceCallList()))
                    throw unsupported("parallel group outside the read-only query subset on " + name);
            });
            var queries = group.getSppServiceCallList();
            var body = new StringBuilder();
            emitScenarioStatements(body, scenario, queries, transaction);
            if (queries.size() >= 2)
                emitScenarioStage(java, scenario, queries, body, "Lookups");
            else java.append(body);
            return;
        }
        if (statement instanceof ExecuteBlock group && isSerialBlock(group)) {
            var steps = serialStatements(group.getExecuteCallList());
            if (containsStatement(steps, SpringDomainEmitter::isQuantumStatement))
                throw unsupported("quantum settlement inside a serial block with scoped checks on " + name);
            String label = "$serial" + queryOrdinal++;
            line(java, 2, label + ": {");
            var body = new StringBuilder();
            emitScenarioStatements(body, scenario, steps, transaction, label);
            java.append(body.toString().indent(4));
            line(java, 2, "}");
            return;
        }
        if (statement instanceof LoopBlock loop) {
            emitScenarioLoop(java, scenario, loop, transaction, checkExit);
            return;
        }
        if (statement instanceof ConditionalBlock conditional) {
            var expressions = new SpringExpressions(scenario, Map.of());
            line(java, 2, "if (" + expressions.condition(conditional.getCondition()) + ") {");
            emitScenarioBranch(java, scenario, conditional.getThenStatements(), transaction, checkExit);
            if (!conditional.getElseStatements().isEmpty()) {
                line(java, 2, "} else {");
                emitScenarioBranch(java, scenario, conditional.getElseStatements(), transaction, checkExit);
            }
            line(java, 2, "}");
            return;
        }
        if (statement instanceof TransactionFailureBlock handler) {
            if (transaction || scenario.isReadonly())
                throw unsupported("transaction failure handler inside another source transaction on " + name);
            emitTransactionFailureHandler(java, scenario, handler);
            return;
        }
        if (statement instanceof TransactionBlock block) {
            if (scenario.isReadonly())
                throw unsupported("source transaction in readonly scenario " + name);
            project.lower(domain.getName() + "." + name, () -> validateTransaction(scenario, block));
            String method = switch (propagation(block)) {
                case "REQUIRES_NEW" -> "requiresNew";
                case "NESTED" -> "nested";
                default -> "required";
            };
            var body = new StringBuilder();
            line(body, 2, "$transactions." + method + "(() -> {");
            if (scenarioHooks(scenario) && !method.equals("nested"))
                line(body, 3, project.basePackage() + ".ScenarioTechnicalHooks.observeCommit();");
            var transactionBody = new StringBuilder();
            var steps = serialStatements(scenario.transactionStatementsInSourceOrder(block));
            emitScenarioStatements(transactionBody, scenario, steps, true);
            var stage = new StringBuilder();
            if (steps.size() >= 5) emitScenarioStage(stage, scenario, steps, transactionBody, "Transaction");
            else stage.append(transactionBody);
            body.append(stage.toString().indent(4));
            if (!transaction && coordinated(scenario) && isWebScenario(scenario.getFuncName())) {
                // Only the last write can represent the settlement. A trailing read can still lose its reply.
                var top = serialStatements(scenarioBody(scenario.getServiceBody().getSppServiceCallList()));
                int index = top.indexOf(block);
                if (index >= 0 && (index == top.size() - 1 || queryCalls(top.subList(index + 1, top.size())))) {
                    String inputs = arguments(scenario.getServiceBody().getSppLocalVarList());
                    line(body, 3, project.basePackage() + ".ScenarioResponse.checkpoint(new " + upper(name)
                            + "Request(" + (inputs.isEmpty() ? "" : inputs + ", ") + "null));");
                }
            }
            line(body, 2, "});");
            if (transaction && !method.equals("required")) {
                line(java, 2, "try {");
                java.append(body.toString().indent(4));
                line(java, 2, "} catch (BusinessException rejected) {");
                line(java, 3, "if (!rejected.isBusinessRejection()) throw rejected;");
                line(java, 3, "$sourceRejection.set(rejected);");
                line(java, 2, "}");
            } else java.append(body);
            return;
        }
        if (!(statement instanceof SppServiceCall call))
            throw unsupported("scenario statement " + statement.getClass().getSimpleName() + " in " + name);
        if (call.getResultTarget() != null)
            throw unsupported("scenario service call with result target in " + name);
        var invocation = new StringBuilder();
        emitScenarioInvocation(invocation, scenario, call, writable, transaction);
        if (call.getGuardStatements() != null) {
            line(java, 2, "if (BusinessException.checkPassed(() -> {");
            java.append(invocation.toString().indent(4));
            line(java, 2, "})) {");
            var guard = call.getGuardStatements();
            if (guard.size() == 1 && guard.getFirst() instanceof ExecuteBlock group && isSerialBlock(group)
                    && group.getParent() == call)
                guard = group.getExecuteCallList();
            emitScenarioBranch(java, scenario, guard, transaction, checkExit);
            line(java, 2, "}");
        } else if (checkExit != null && isCheck(call) && !call.isBreaksTransaction()) {
            line(java, 2, "try {");
            java.append(invocation.toString().indent(4));
            line(java, 2, "} catch (BusinessException rejected) {");
            line(java, 3, "if (!rejected.isCheckRejection()) throw rejected;");
            line(java, 3, "$sourceRejection.set(rejected);");
            line(java, 3, "break " + checkExit + ";");
            line(java, 2, "}");
        } else java.append(invocation);
    }

    private void emitScenarioInvocation(StringBuilder java, SppScenario scenario, SppServiceCall call,
                                        boolean writable, boolean transaction) throws CompilationException {
        String name = scenario.getFuncName();
        if (call.getIdentityTarget() != null) {
            String participant = participantArgument(scenario, call.getIdentityTarget());
            rejectCheckIf(java, 2, "!$work.isIdentified(" + participant + ")", "PARTICIPANT_NOT_IDENTIFIED");
            return;
        }
        var callee = call.getCallee();
        if (callee == null || callee instanceof SppScenario) throw unsupported("unresolved atomic call in " + name);
        var atomicCall = new StringBuilder();
        if (callee.hasLocalServiceBinding()) {
            var providerCall = new StringBuilder();
            emitLocalProviderCall(providerCall, scenario, call, writable);
            if (uses(providerCall.toString(), "$providerJson"))
                emitScenarioSupport(atomicCall, scenario, providerCall, "Partners", identifier(callee.getFuncName()));
            else atomicCall.append(providerCall);
        } else if (callee.isDeclaredQuantumService()) {
            if (!call.getSharedPlayerBindings().isEmpty())
                throw unsupported("mapped quantum call arguments in " + name);
            emitScenarioTransfer(atomicCall, scenario, call);
            for (var scheduled : callee.scheduleInvocations) {
                var target = scheduled.target();
                if (target.getServiceType() != calculate || scheduled.bindings().stream().anyMatch(binding ->
                        !(binding instanceof com.servpp.lang.models.app.ServiceScheduleBindings.Trigger)))
                    throw unsupported("non-local schedule on " + callee.getFuncName());
                atomics.add(target);
                var args = new ArrayList<String>();
                args.add("$traceArgument");
                if (atomicNeedsWork(target)) args.add("$work");
                for (int index : scheduled.argumentIndices()) args.add(variable(call.getSppParameterList().get(index).getName()));
                line(atomicCall, 2, atomicCall(identifier(target.getFuncName())) + "(" + String.join(", ", args) + ");");
            }
        } else if (call.isUniqueRead() && (!call.isPrimaryKeyCovered() || !call.getUniquePredicatePaths().isEmpty())) {
            emitUniqueRead(atomicCall, scenario, call, writable);
        } else if (callee.isImplicitParticipantCrud()) {
            if (!call.getSharedPlayerBindings().isEmpty())
                throw unsupported("mapped CRUD call arguments in " + name);
            emitStorageCall(atomicCall, call, Boolean.toString(writable),
                    participantArgument(scenario, call.getSppParameterList().getFirst().getName()), revisionTracking.get(scenario));
        } else if (needsExplicitPersistence(callee)) {
            emitExplicitPersistence(atomicCall, scenario, call, writable);
        } else if (boundQueries.containsKey(callee)) {
            emitBoundQueryCall(atomicCall, scenario, call, transaction);
        } else if (isRepositoryQuery(callee)) {
            emitRepositoryQueryCall(atomicCall, call, writable, scenario);
        } else {
            if (callee.getServiceType() != calculate && callee.getServiceType() != check)
                throw unsupported("custom query or update " + callee.getFuncName());
            atomics.add(callee);
            emitCalculationCall(atomicCall, call);
        }
        var invocation = new StringBuilder();
        if (callee.hasLocalServiceBinding() || callee.getServiceType() == query
                || callee.getServiceType() == update || callee.isDeclaredQuantumService())
            emitTrace(invocation, callee, atomicCall);
        else invocation.append(atomicCall);
        if (!call.getReadKeys().isEmpty())
            invocation = bindReadKeys(scenario, call, invocation);
        if (scenario.isUsesSystemResult() && transaction) {

            var scope = callee.getScopeItem();
            String resource = scope == null ? "" : Objects.toString(scope.getResourceId(), "");
            if (resource.isEmpty() && isQuantumCall(callee)) resource = domain.getRuleBlock().getAppQuantumStores().stream()
                    .map(store -> store.getName()).findFirst().orElse("");
            line(java, 2, "BusinessException.runAtStep(" + quote(callee.getFuncName()) + ", " + quote(resource) + ", () -> {");
            java.append(invocation.toString().indent(4));
            line(java, 2, "});");
        } else java.append(invocation);
    }

    private StringBuilder bindReadKeys(SppScenario scenario, SppServiceCall call, StringBuilder invocation)
            throws CompilationException {
        var keys = call.getBoundReadKeys();
        String service = call.getCallee().getFuncName();
        if (keys.isEmpty())
            throw unsupported("unresolved scenario service call read keys on " + service);
        var java = new StringBuilder();
        line(java, 2, "{");
        for (int index = 0; index < keys.size(); index++) {
            var key = keys.get(index);
            if (key.field().getNumericAdapter() != null
                    || key.source() != null && key.source().getNumericAdapter() != null)
                throw unsupported("scenario service call read keys with a numeric adapter on " + service);
            String value;
            if (key.source() instanceof SppConstant constant && "String".equals(constant.getType().getName())) {
                value = constant.getLiteral();
            } else if (NumericBinding.isNumeric(key.field().getType().getName())) {
                value = numericReadKey(scenario, key);
            } else {
                value = key.javaValue();
                if (key.sourcePath() != null)
                    value = value.replace(key.value(), participantArgument(scenario, key.sourcePath()));
            }
            line(java, 3, javaType(key.field()) + " $readKey" + index + " = " + value + ";");
        }
        emitReadKeyAssignments(java, scenario, keys, false);
        java.append(invocation.toString().indent(4));
        emitReadKeyAssignments(java, scenario, keys, true);
        line(java, 2, "}");
        return java;
    }

    private String numericReadKey(SppScenario scenario, SppServiceCall.BoundReadKey key) throws CompilationException {
        var field = key.field();
        String logical = field.getType().getName();
        String source = key.sourcePath() == null ? null : participantArgument(scenario, key.sourcePath());
        if (source != null && logical.equals(key.source().getType().getName())
                && field.getPhysicalNumericSpecification() == null
                && key.source().getPhysicalNumericSpecification() == null)
            return source;
        String value;
        if (source == null) {
            value = "new BigDecimal(" + quote(key.numericLiteral()) + ")";
        } else value = "SppMath.decimal(" + source + ")";
        int[] dimensions = NumericBinding.dimensions(Objects.toString(field.getPhysicalNumericSpecification(), ""));
        if (dimensions != null)
            value = "SppMath.specification(" + value + ", " + dimensions[0] + ", " + dimensions[1] + ")";
        if (field.getPhysicalNumericSpecification() != null) {
            value = switch (field.getJavaType()) {
                case "short" -> "BigDecimal.valueOf(SppMath.shortExact(" + value + "))";
                case "int" -> "BigDecimal.valueOf(SppMath.intExact(" + value + "))";
                case "long" -> "BigDecimal.valueOf(SppMath.longExact(" + value + "))";
                case "double" -> "BigDecimal.valueOf(SppMath.doubleExact(" + value + "))";
                case "float" -> "new BigDecimal(Float.toString(SppMath.floatExact(" + value + ")))";
                case "BigInteger", "java.math.BigInteger" -> "new BigDecimal(" + value + ".toBigIntegerExact())";
                default -> value;
            };
        }
        value = switch (logical) {
            case "int" -> "SppMath.intExact(" + value + ")";
            case "long" -> "SppMath.longExact(" + value + ")";
            default -> value;
        };
        return source == null ? value : source + " == null ? null : " + value;
    }

    private record UniqueTerm(Column column, boolean nullableBlank) { }
    private record UniqueLookup(Table table, List<UniqueTerm> terms) { }

    private void emitUniqueRead(StringBuilder java, SppScenario scenario, SppServiceCall call, boolean writable)
            throws CompilationException {
        var service = call.getCallee();
        var model = service.getImplicitCrudTarget();
        var table = model == null ? null : tables.get(model.getName());
        if (table == null || !service.isImplicitParticipantCrud() || table.relationships() != null
                || table.performer() != null || !call.getSharedPlayerBindings().isEmpty()
                || !service.getRoleHydrations().isEmpty() || call.getSppParameterList().size() != 1
                || call.getSppParameterList().getFirst().getType() != model)
            throw unsupported("non-primary unique read without a direct local table on " + service.getFuncName());

        String path = call.getSppParameterList().getFirst().getName();
        String participant = participantArgument(scenario, path);
        var terms = new ArrayList<UniqueTerm>();
        var parameters = new ArrayList<String>();
        for (var key : call.getBoundReadKeys()) {
            if (!key.target().startsWith(path + "."))
                throw unsupported("non-primary unique read with projected operands on " + service.getFuncName());
            var column = table.column(key.target().substring(path.length() + 1));
            if (column == null || column.field().isQuantum() || column.property().contains("."))
                throw unsupported("unmapped unique read predicate " + key.target());
            String value = getter(participant, column);
            if (!key.blank() || table.keys().contains(column)) value = canonicalKey(table, column, value);
            terms.add(new UniqueTerm(column, key.blank() && !table.keys().contains(column)));
            parameters.add(value);
        }
        if (terms.isEmpty()) throw unsupported("unique read without bound predicates on " + service.getFuncName());
        var lookup = new UniqueLookup(table, List.copyOf(terms));
        var registered = production == null ? uniqueLookups : production.uniqueLookups;
        String method = registered.computeIfAbsent(lookup, unused -> "findReadKeyMatch" + registered.size());
        parameters.add(Boolean.toString(writable));
        line(java, 2, "var $uniqueRows = " + table.variable() + ".sppHeld(" + writable + ", " + table.variable() + "." + method
                + "(" + String.join(", ", parameters) + "));");
        line(java, 2, "if ($uniqueRows.size() > 1) throw new BusinessException(" + call.getUniqueCodeJava() + ");");
        line(java, 2, "if ($uniqueRows.isEmpty()) $work.forgetIdentity(" + participant + ");");
        line(java, 2, "else {");
        line(java, 3, "SppParticipants.hydrateCopy(" + participant + ", $uniqueRows.getFirst());");
        line(java, 3, "$work.identify(" + participant + ");");
        line(java, 2, "}");
        if (table.hasRevision())
            line(java, 2, "$work.remember(" + participant + ", $uniqueRows.isEmpty() ? null : $uniqueRows.getFirst());");
    }

    private void emitUniqueLookup(StringBuilder mapper, StringBuilder xml, UniqueLookup lookup, String method)
            throws CompilationException {
        var arguments = new ArrayList<String>();
        var predicates = new ArrayList<String>();
        for (var term : lookup.terms()) {
            String name = "value" + arguments.size();
            var column = term.column();
            arguments.add("@Param(" + quote(name) + ") " + javaType(column.field()) + " " + name);
            String equal = column.name() + " = " + parameter(column, name);
            predicates.add(term.nullableBlank()
                    ? "<choose><when test=\"" + name + " == null\">" + column.name()
                        + " IS NULL</when><otherwise>" + equal + "</otherwise></choose>"
                    : equal);
        }
        arguments.add("@Param(\"lockRows\") boolean lockRows");
        boolean ledger = ledgerReads(lookup.table());
        String select = ledger ? method + "Rows" : method;
        line(mapper, 1, "java.util.List<" + lookup.table().model().getName() + "> " + select
                + "(" + String.join(", ", arguments) + ");");
        if (ledger) emitLedgerSelect(mapper, lookup.table().model().getName(), method, select, arguments);
        sql(xml, "select", select, " resultMap=\"row\"", "SELECT " + (ledger
                ? String.join(", ", ledgerReadColumns(lookup.table(), "")) : "*") + " FROM " + lookup.table().name()
                + "\nWHERE " + String.join("\n  AND ", predicates)
                + "\nFETCH FIRST 2 ROWS ONLY\n<if test=\"lockRows\">FOR UPDATE</if>");
    }

    private void emitReadKeyAssignments(StringBuilder java, SppScenario scenario,
                                        List<SppServiceCall.BoundReadKey> keys, boolean afterRead)
            throws CompilationException {
        var initialized = new HashSet<String>();
        for (int index = 0; index < keys.size(); index++) {
            var key = keys.get(index);
            for (var parent : key.parents()) {
                if (initialized.add(parent.path()))
                    line(java, 3, "if (" + participantArgument(scenario, parent.path()) + " == null) "
                            + participantSetter(scenario, parent.path()) + "(new " + identifier(parent.type()) + "());");
            }
            String readKey = "$readKey" + index;
            String condition = afterRead
                    ? "if (!Objects.equals(" + participantArgument(scenario, key.target()) + ", " + readKey + ")) "
                    : "";
            line(java, 3, condition + participantSetter(scenario, key.target()) + "(" + readKey + ");");
        }
    }

    private static String participantSetter(SppService caller, String path) throws CompilationException {
        int dot = path.lastIndexOf('.');
        var target = caller.getServiceBody().getQualifieField(path);
        return participantArgument(caller, path.substring(0, dot)) + ".set" + upper(plainName(target.getName()));
    }

    private void emitScenarioStage(StringBuilder java, SppScenario scenario, List<IServiceBodyStatement> steps,
                                   StringBuilder lowered, String suffix) throws CompilationException {
        String method = steps.stream().filter(SppServiceCall.class::isInstance).map(SppServiceCall.class::cast)
                .map(SppServiceCall::getCallee).filter(Objects::nonNull).map(SppService::getFuncName)
                .findFirst().map(name -> "run" + upper(name)).orElse("execute");
        emitScenarioSupport(java, scenario, lowered, suffix, method);
    }

    private void emitScenarioSupport(StringBuilder java, SppScenario scenario, StringBuilder lowered,
                                     String suffix, String method) throws CompilationException {
        String body = lowered.toString();
        String owner = upper(scenario.getFuncName()) + suffix;
        var methods = scenarioStages.computeIfAbsent(owner, unused -> new StringBuilder());
        if (uses(methods.toString(), method)) {
            java.append(lowered);
            return;
        }
        var parameters = new LinkedHashMap<String, String>();
        for (var participant : scenario.getServiceBody().getSppLocalVarList())
            parameters.put(variable(participant.getName()), javaType(participant));
        for (var element : LOOP_VARIABLES.get().values()) parameters.put(variable(element.getName()), javaType(element));
        parameters.put("$work", "UnitOfWork");
        parameters.put("$sourceRejection", "java.util.concurrent.atomic.AtomicReference<BusinessException>");
        if (scenario.isUsesSystemResult()) parameters.put(variable("ResultInfo"), "ResultInfo");
        parameters.keySet().removeIf(parameter -> !uses(body, parameter));
        methods.append('\n');
        line(methods, 1, "void " + method + "(" + parameters.entrySet().stream()
                .map(parameter -> parameter.getValue() + " " + parameter.getKey()).collect(Collectors.joining(", ")) + ") {");
        methods.append(body);
        line(methods, 1, "}");
        line(java, 2, "$" + lower(owner) + "." + method + "(" + String.join(", ", parameters.keySet()) + ");");
    }

    private void emitTransactionFailureHandler(StringBuilder java, SppScenario scenario, TransactionFailureBlock handler)
            throws CompilationException {
        var block = handler.getTransaction();
        validateTransaction(scenario, block);
        if (!"REQUIRED".equals(propagation(block)) || handler.getContractTarget() == null)
            throw unsupported("transaction failure handler without a REQUIRED boundary and result contract on "
                    + scenario.getFuncName());
        String contract = participantArgument(scenario, handler.getContractTarget());
        String result = variable("ResultInfo");
        line(java, 2, "{");
        line(java, 3, contract + ".setResultInfo(" + result + ");");
        String participants = arguments(scenario.getServiceBody().getSppLocalVarList());
        line(java, 3, "var $checkpoint = $work.checkpoint("
                + participants + ");");
        line(java, 3, "var $outcome = new java.util.concurrent.atomic.AtomicReference<>(\"UNKNOWN\");");
        line(java, 3, "try {");
        line(java, 4, "$transactions.withOutcome($outcome::set, () -> {");
        if (scenarioHooks(scenario)) line(java, 5, project.basePackage() + ".ScenarioTechnicalHooks.observeCommit();");
        var body = new StringBuilder();
        var steps = serialStatements(scenario.transactionStatementsInSourceOrder(block));
        emitScenarioStatements(body, scenario, steps, true);
        var stage = new StringBuilder();
        if (steps.size() >= 5) emitScenarioStage(stage, scenario, steps, body, "Transaction");
        else stage.append(body);
        java.append(stage.toString().indent(12));
        line(java, 4, "});");
        // A scenario loop over too many elements refuses the whole request: the disposition never takes it over.
        boolean loops = ScenarioLoopRules.containsLoop(block.getTransactionCallList())
                || ScenarioLoopRules.containsLoop(handler.getFailureHandler().getExecuteCallList());
        String refused = "instanceof BusinessException $refused && " + quote(ScenarioLoopRules.BOUND_EXCEEDED)
                + ".equals($refused.getMessage())";
        line(java, 3, "} catch (RuntimeException $failed) {");
        if (loops) line(java, 4, "if ($failed " + refused + ") throw $refused;");
        line(java, 4, "if (\"ROLLED_BACK\".equals($outcome.get()) && BusinessException.uncertainOutcome($failed))"
                + " $outcome.set(\"UNKNOWN\");");
        line(java, 4, "var $signal = \"COMMITTED\".equals($outcome.get())"
                + " ? new org.springframework.transaction.TransactionSystemException(\"Failure after commit\", $failed) : $failed;");
        line(java, 4, "boolean $rolledBack = \"ROLLED_BACK\".equals($outcome.get());");
        line(java, 4, "try {");
        line(java, 5, "if ($rolledBack) $checkpoint.run();");
        line(java, 5, contract + ".setResultInfo(" + result + ");");
        line(java, 5, "var $details = BusinessException.failureOf($failed);");
        line(java, 5, "var $failure = new FailureInfo();");
        line(java, 5, result + ".setStatus(\"FAILED\");");
        line(java, 5, result + ".setHandled(false);");
        line(java, 5, result + ".setFailure($failure);");
        for (String field : List.of("code", "reason", "serviceName", "resourceName", "phase", "attribute",
                "actualValue", "minimum", "maximum", "causes", "suppressedCodes")) {
            line(java, 5, "$failure.set" + upper(field) + "($details." + field + "());");
        }
        line(java, 5, "$failure.setTransactionOutcome($outcome.get());");
        line(java, 5, "$failure.setRecoveryStatus($rolledBack ? \"ROLLED_BACK\" : \"RECOVERY_REQUIRED\");");
        line(java, 5, "$work.identify($failure);");
        var disposition = new StringBuilder();
        emitScenarioStatements(disposition, scenario, serialStatements(handler.getFailureHandler().getExecuteCallList()),
                false);
        java.append(disposition.toString().indent(12));
        line(java, 5, "if ($rolledBack) " + result + ".setHandled(true);");
        line(java, 4, "} catch (RuntimeException | Error $dispositionFailure) {");
        // The refusal replaces the failure only when the rollback is confirmed: an unknown or committed outcome is reported.
        if (loops) line(java, 5, "if ($rolledBack && $dispositionFailure " + refused + ") throw $refused;");
        line(java, 5, "if ($dispositionFailure != $failed) $failed.addSuppressed($dispositionFailure);");
        line(java, 5, "if (" + result + ".getFailure() != null) " + result
                + ".getFailure().setSuppressedCodes(BusinessException.failureOf($failed).suppressedCodes());");
        line(java, 5, "throw $signal;");
        line(java, 4, "}");
        line(java, 4, "if (!$rolledBack) throw $signal;");
        line(java, 3, "}");
        line(java, 2, "}");
    }

    /** The loop variables in scope while a scenario loop body is lowered, innermost last. */
    private static final ThreadLocal<LinkedHashMap<String, SppLocalVar>> LOOP_VARIABLES =
            ThreadLocal.withInitial(LinkedHashMap::new);

    /**
     * The bounded, sequential scenario loop. A collection longer than {@code max} is refused at loop entry;
     * otherwise a snapshot of the element references is taken and visited in order; the body is lowered like an if branch, so a failing check leaves the same
     * enclosing block and no further item runs.
     */
    private void emitScenarioLoop(StringBuilder java, SppScenario scenario, LoopBlock loop, boolean transaction,
                                  String checkExit) throws CompilationException {
        if (loop.getElement() == null || loop.getMaximum() < 1)
            throw unsupported("unresolved scenario loop over " + loop.getHeader() + " in " + scenario.getFuncName());
        String snapshot = "$sppLoop" + queryOrdinal++;
        String element = javaType(loop.getElement());
        line(java, 2, "{");
        emitLoopSnapshot(java, 3, participantArgument(scenario, loop.getCollectionPath()), element, snapshot,
                loop.getMaximum());
        String variable = variable(loop.getVariable());
        line(java, 3, "for (final " + element + " " + variable + " : " + snapshot + ") {");
        var frames = LOOP_VARIABLES.get();
        frames.put(loop.getVariable().toLowerCase(Locale.ROOT), loop.getElement());
        try {
            var body = new StringBuilder();
            emitScenarioBranch(body, scenario, loop.getBody(), transaction, checkExit);
            java.append(body.toString().indent(4));
        } finally {
            frames.remove(loop.getVariable().toLowerCase(Locale.ROOT));
        }
        line(java, 3, "}");
        line(java, 2, "}");
    }

    /**
     * The snapshot of a scenario loop: the element references of the collection; a collection left out of the request
     * is empty. A collection longer than the bound refuses the request before the first item; a loop never truncates.
     */
    private static void emitLoopSnapshot(StringBuilder java, int depth, String collection, String element,
                                         String snapshot, int maximum) {
        String source = snapshot + "Source", list = "java.util.List<" + element + ">";
        line(java, depth, "final " + list + " " + source + " = " + collection + ";");
        // Not a check rejection: a serial block or a guard does not absorb it, the whole request is refused.
        line(java, depth, "if (" + source + " != null && " + source + ".size() > " + maximum + ") {");
        line(java, depth + 1, "throw new BusinessException(" + quote(ScenarioLoopRules.BOUND_EXCEEDED) + ");");
        line(java, depth, "}");
        line(java, depth, "final " + list + " " + snapshot + " = " + source + " == null ? java.util.List.of() : new java.util.ArrayList<>("
                + source + ");");
    }

    private void emitScenarioBranch(StringBuilder java, SppScenario scenario, List<IServiceBodyStatement> statements,
                                    boolean transaction, String checkExit) throws CompilationException {
        var body = new StringBuilder();
        emitScenarioStatements(body, scenario, serialStatements(statements), transaction, checkExit);
        java.append(body.toString().indent(4));
    }

    private static boolean isQuantumStatement(IServiceBodyStatement statement) {
        return statement instanceof SppServiceCall call && call.getCallee() != null && isQuantumCall(call.getCallee());
    }

    private static boolean isQuantumCall(SppService callee) {
        var provider = callee.getLocalServiceProvider();
        return callee.isDeclaredQuantumService() || provider != null && provider.isDeclaredQuantumService();
    }

    private void emitLocalProviderCall(StringBuilder java, SppScenario scenario, SppServiceCall call, boolean writable)
            throws CompilationException {
        var callee = call.getCallee();
        var binding = callee.getLocalServiceBinding();
        var provider = callee.getLocalServiceProvider();
        var actuals = new ArrayList<>(call.getSppParameterList());
        var arguments = new ArrayList<String>();
        for (var actual : actuals) arguments.add(participantArgument(scenario, actual.getName()));
        var bounds = provider != null && provider.isDeclaredQuantumService()
                ? transferBounds(scenario, call, provider) : List.<TransferBounds>of();
        if (call.getSharedPlayerBindings().isEmpty()) {
            emitProviderCall(java, callee.getFuncName(), binding, provider, actuals, arguments, Boolean.toString(writable), bounds);
            return;
        }
        var adapters = call.getSharedPlayerBindings();
        var formals = callee.getServiceBody().getSppLocalVarList();
        var copies = new StringBuilder();
        var invoke = new StringBuilder();
        line(java, 2, "{");
        for (var adapted : adapters.entrySet()) {
            int index = adapted.getKey();
            var adapter = adapted.getValue();
            var formal = formals.get(index);
            String original = arguments.get(index);
            String view = "$callView" + index;
            String diagnostic = "projected APP local call on " + callee.getFuncName();
            if (formal.getArrayDimension() != 0 || adapter.projection() != null
                    || provider == null || provider.isDeclaredQuantumService() || !(formal.getType() instanceof SppClass viewType))
                throw unsupported(diagnostic);
            line(java, 3, "var " + view + " = $work.view(" + original
                    + ", " + javaType(formal) + ".class, " + javaType(formal) + "::new);");
            for (var field : adapter.fields().entrySet()) {
                var source = adapter.source().getField(field.getValue());
                var destination = viewType.getField(field.getKey());
                emitSimpleRoleFact(java, 3, original, view, source, destination, diagnostic);
                if (callee.getServiceType() != check)
                    emitSimpleRoleFact(copies, 3, view, original, destination, source, diagnostic);
            }
            emitConfirmation(java, 3, original, view);
            if (callee.getServiceType() == query) emitConfirmation(copies, 3, view, original);
            arguments.set(index, view);
            actuals.set(index, formal);
        }
        emitProviderCall(invoke, callee.getFuncName(), binding, provider, actuals, arguments, Boolean.toString(writable), bounds);
        java.append(invoke.toString().indent(4)).append(copies);
        line(java, 2, "}");
    }

    private static String participantArgument(SppService caller, String path) throws CompilationException {
        String[] parts = path.split("\\.");
        SppLocalVar element = LOOP_VARIABLES.get().get(parts[0].toLowerCase(Locale.ROOT));
        var parameter = element != null ? element : caller.getServiceBody().getSppLocalVarList().stream()
                .filter(formal -> formal.getName().equalsIgnoreCase(parts[0])).findFirst()
                .orElseThrow(() -> unsupported("unknown participant " + path + " in " + caller.getFuncName()));
        String argument = variable(parameter.getName());
        for (int index = 1; index < parts.length; index++) {
            String property = parts[index];
            if (parameter.getArrayDimension() != 0 || !(parameter.getType() instanceof SppClass owner))
                throw unsupported("non-scalar participant path " + path + " in " + caller.getFuncName());
            parameter = owner.getSppFieldList().stream().filter(field -> field.getName().equalsIgnoreCase(property))
                    .findFirst().orElseThrow(() -> unsupported("unresolved participant path " + path + " in " + caller.getFuncName()));
            argument += ".get" + upper(parameter.getName()) + "()";
        }
        return argument;
    }

    private void emitProviderCall(StringBuilder java, String caller, LocalServiceBinding binding, SppService provider,
                                  List<SppParameter> actuals, List<String> arguments, String writable,
                                  List<TransferBounds> bounds) throws CompilationException {
        String target = binding.getTarget();
        String limitation = "APP local call " + domain.getName() + "." + caller + " -> " + target;
        if (provider == null || provider.hasLocalServiceBinding())
            throw unsupported(limitation + " with an unresolved or delegated provider");
        String owner = identifier(target.substring(0, target.indexOf('.')));
        if (domain.getName().equals(owner) && Set.of(calculate, check).contains(provider.getServiceType())
                && !provider.isDeclaredQuantumService() && provider.hasBusinessImplementation()) {
            var parameters = provider.getServiceBody().getSppLocalVarList();
            if (parameters.size() != actuals.size() || IntStream.range(0, actuals.size())
                    .anyMatch(i -> !SharedPlayerBinding.exact(actuals.get(i), parameters.get(i))))
                throw unsupported(limitation + " with mismatched local arguments");
            atomics.add(provider);
            var args = new ArrayList<>(arguments);
            if (atomicNeedsWork(provider)) args.addFirst("$work");
            args.addFirst("$traceArgument");
            line(java, 2, atomicCall(identifier(provider.getFuncName())) + "(" + String.join(", ", args) + ");");
            return;
        }
        if (domain.getName().equals(owner)
                || !project.sharesApplication(domain.getName(), owner) && !project.distributedClaimed())
            throw unsupported(limitation + " without distinct domains in the same Spring application");
        var kind = provider.getServiceType();
        boolean quantum = provider.isDeclaredQuantumService();
        if ((kind == update || quantum) && !writable.equals("true"))
            throw unsupported(limitation + " without a writable source transaction");
        var formals = provider.getServiceBody().getSppLocalVarList();
        if (formals.size() != actuals.size()) throw unsupported(limitation + " with mismatched arguments");
        String service = "$local_" + owner;
        String ownerPackage = project.basePackage() + "." + owner;
        localServices.put(service, "org.springframework.beans.factory.ObjectProvider<" + ownerPackage + "." + providersClass(owner) + ">");
        var parameters = new ArrayList<String>();
        if (!quantum) parameters.add("$work");
        boolean crud = provider.isImplicitParticipantCrud() || needsExplicitPersistence(provider);
        boolean repository = isRepositoryQuery(provider);
        if (repository && provider.getScopeItem().isRepositoryReadLocked() && writable.equals("false"))
            throw unsupported(limitation + " with a locked APP query outside a writable transaction");
        if (crud || repository) {
            parameters.add(writable);
        } else if (!quantum && !Set.of(calculate, check).contains(provider.getServiceType())) {
            throw unsupported(limitation + " with a non-scalar CRUD or business provider");
        }

        line(java, 2, "{");
        var copies = new ArrayList<String>();
        var fakeArguments = new ArrayList<String>();
        for (int index = 0; index < actuals.size(); index++) {
            var actual = actuals.get(index);
            var formal = formals.get(index);
            var role = binding.getParticipantRoles().get(index);
            int dimension = actual.getArrayDimension();
            if (dimension != formal.getArrayDimension() || dimension > 1
                    || !(actual.getType() instanceof SppClass source) || !(formal.getType() instanceof SppClass destination)
                    || role != null && role.mapper() != null && (!role.mapper().isMapSame()
                            || !role.mapper().getSppFieldList().isEmpty() || role.performerView()))
                throw unsupported(limitation + " with an incompatible participant or explicit take adapter");
            String providerType = ownerPackage + "." + identifier(destination.getName());
            String argument = "$argument" + index;
            String view = "$providerArgument" + index;
            line(java, 3, "var " + argument + " = " + arguments.get(index) + ";");
            var facts = binding.getParticipantFacts().get(index);
            if (facts == null) throw unsupported(limitation + " with missing participant fact bindings");
            for (var fact : facts) {
                if (!compatibleProviderFact(source.getField(fact), destination.getField(fact), new HashSet<>()))
                    throw unsupported(limitation + " with a converted or unsupported fact " + fact);
            }
            var outputs = quantum ? facts.stream().filter(fact -> destination.getField(fact).isQuantum()).toList() : facts;
            if (dimension == 1) {
                line(java, 3, "if (" + argument + " == null) throw BusinessException.executionFailure("
                        + quote("QUANTUM_COLLECTION_REQUIRED") + ");");
                line(java, 3, "var " + view + " = new java.util.ArrayList<" + providerType + ">();");
                line(java, 3, "for (var $member : " + argument + ") {");
                emitProviderView(java, 4, "$member", "$projected", providerType, source, destination, facts, ownerPackage);
                line(java, 4, view + ".add($projected);");
                line(java, 3, "}");
                var merge = new StringBuilder();
                if (quantum || crud && kind != query) {
                    line(merge, 3, "for (int $index = 0; $index < " + view + ".size(); $index++) {");
                    String original = argument + ".get($index)";
                    String projected = view + ".get($index)";
                    emitProviderCopy(merge, 4, projected, original, destination, source, outputs, pkg);
                    if (kind == query) emitConfirmation(merge, 4, projected, original);
                    line(merge, 3, "}");
                } else {
                    var keys = binding.getParticipantIdentities().getOrDefault(index, List.of());
                    if (keys.isEmpty()) throw unsupported(limitation + " without collection identity paths on argument " + index);
                    boolean existing = binding.getExistingCollections().contains(index);
                    String paths = keys.stream().map(SpringDomainEmitter::quote).collect(Collectors.joining(", "));
                    line(merge, 3, "SppParticipants.mergeProviderCollection(" + argument + ", " + view
                            + ", java.util.List.of(" + paths + "), " + existing + ", " + identifier(source.getName())
                            + "::new, ($returned, $original) -> {");
                    emitProviderCopy(merge, 4, "$returned", "$original", destination, source, outputs, pkg);
                    if (kind == query) {
                        emitConfirmation(merge, 4, "$returned", "$original");
                        // Subsequent provider updates must use the revision read for this collection member.
                        line(merge, 4, "$work.remember($work.view($original, " + providerType
                                + ".class, () -> $returned), $work.baseline($returned));");
                    }
                    line(merge, 3, "});");
                }
                if (kind == query) emitConfirmation(merge, 3, view, argument);
                copies.add(merge.toString());
            } else {
                emitProviderView(java, 3, argument, view, providerType, source, destination, facts, ownerPackage);
                if (kind != check && !outputs.isEmpty()) {
                    var merge = new StringBuilder();
                    emitProviderCopy(merge, 3, view, argument, destination, source, outputs, pkg);
                    if (kind == query) emitConfirmation(merge, 3, view, argument);
                    copies.add(merge.toString());
                }
            }
            parameters.add(view);
            if (hasProviderFakes() && !quantum)
                fakeArguments.add("new " + project.basePackage() + ".ProviderOverrides.Argument("
                        + quote(formal.getParticipantWireName()) + ", " + view + ", " + providerType + ".class)");
        }
        for (var bound : bounds) {
            parameters.add(bound.minimum());
            parameters.add(bound.maximum());
        }
        String lookup = hasProviderFakes() && !quantum
                ? ".getIfAvailable(() -> { throw new IllegalStateException(" + quote("Unfaked cross-domain call "
                        + target + " from " + domain.getName() + ": no fake and no locally deployed provider") + "); })"
                : ".getObject()";
        String invocation = service + lookup + "." + identifier(provider.getFuncName()) + "(" + String.join(", ", parameters) + ");";
        if (hasProviderFakes() && !quantum) {
            line(java, 3, "var $override = $providerOverrides.getIfAvailable();");
            line(java, 3, "if ($override == null || !$override.invoke(" + quote(domain.getName()) + ", " + quote(target)
                    + ", $work.identities(), " + (kind == query) + ", java.util.List.of(" + String.join(", ", fakeArguments) + "))) {");
            line(java, 4, invocation);
            line(java, 3, "}");
        } else line(java, 3, invocation);
        copies.forEach(java::append);
        line(java, 2, "}");
    }

    private void emitProviderView(StringBuilder java, int depth, String participant, String view,
                                  String providerType, SppClass source, SppClass destination, List<String> facts,
                                  String ownerPackage) throws CompilationException {
        line(java, depth, "var " + view + " = $work.view(" + participant
                + ", " + providerType + ".class, " + providerType + "::new);");
        emitProviderCopy(java, depth, participant, view, source, destination, facts, ownerPackage);
        emitConfirmation(java, depth, participant, view);
    }

    private static void emitConfirmation(StringBuilder java, int depth, String source, String target) {
        line(java, depth, "$work.copyIdentification(" + source + ", " + target + ");");
    }

    private record ProviderFactTypes(SppClass from, SppClass to) { }

    private static boolean compatibleProviderFact(SppField from, SppField to, Set<ProviderFactTypes> visited)
            throws CompilationException {
        if (from == null || to == null || from.getArrayDimension() != to.getArrayDimension() || from.getArrayDimension() > 1)
            return false;
        if (from.getType() instanceof SppClass source && source.getType() != null
                && to.getType() instanceof SppClass target && target.getType() != null) {
            if (!visited.add(new ProviderFactTypes(source, target))) return true;
            if (source.getSppFieldList().size() != target.getSppFieldList().size()) return false;
            for (var field : source.getSppFieldList()) {
                if (!compatibleProviderFact(field, target.getField(field.getName()), visited)) return false;
            }
            return true;
        }
        if (from.getType() instanceof SppEnum source && to.getType() instanceof SppEnum target)
            return source.getItems().stream().map(SppEnumItem::getWireValues).collect(Collectors.toSet())
                    .equals(target.getItems().stream().map(SppEnumItem::getWireValues).collect(Collectors.toSet()));
        return from.getType().getType() == null && to.getType().getType() == null && javaType(from).equals(javaType(to));
    }

    private void emitProviderCopy(StringBuilder java, int depth, String source, String destination,
                                  SppClass from, SppClass to, List<String> facts, String targetPackage)
            throws CompilationException {
        // compatibleProviderFact already checked the scalar Java types. Copy only the
        // selected facts, then convert structured values with the provider's JSON binding.
        for (var fact : facts) {
            var field = from.getField(fact);
            if (field.getArrayDimension() == 0 && field.getType().getType() == null)
                line(java, depth, destination + ".set" + upper(fact) + "(" + getter(source, fact) + ");");
        }
        for (var fact : facts) {
            var field = to.getField(fact);
            if (field.getArrayDimension() == 0 && field.getType() instanceof SppEnum) {
                String type = targetPackage + "." + identifier(field.getType().getName());
                line(java, depth, destination + ".set" + upper(fact) + "($providerJson.convertValue("
                        + getter(source, fact) + ", " + type + ".class));");
            } else if (field.getArrayDimension() != 0 || field.getType().getType() != null) {
                line(java, depth, "SppParticipants.copyBoundFact($providerJson, " + source + ", " + destination
                        + ", " + quote(fact) + ");");
            }
        }
    }

    private void emitCrudProvider(StringBuilder java, SppService provider) throws CompilationException {
        var parameters = provider.getServiceBody().getSppLocalVarList();
        if (parameters.size() != 1 || parameters.getFirst().getArrayDimension() > 1
                || !tables.containsKey(provider.getImplicitCrudTarget().getName()))
            throw unsupported("APP local provider " + provider.getFuncName() + " with nonlocal or multidimensional CRUD");
        var call = new SppServiceCall();
        call.setCallee(provider);
        call.addParameter(parameters.getFirst());
        java.append('\n');
        if (provider.getServiceType() == update)
            line(java, 1, "@Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)");
        line(java, 1, "public void " + identifier(provider.getFuncName())
                + "(UnitOfWork $work, boolean $writable, "
                + signature(parameters) + ") {");
        var calls = new StringBuilder();
        String argument = variable(parameters.getFirst().getName());
        emitStorageCall(calls, call, provider.getServiceType() == query ? "$writable" : "true", argument);
        emitTrace(java, provider, calls);
        line(java, 1, "}");
    }

    private void emitRepositoryProvider(StringBuilder java, SppService provider) throws CompilationException {
        var parameters = provider.getServiceBody().getSppLocalVarList();
        var call = new SppServiceCall();
        call.setCallee(provider);
        for (var parameter : parameters) call.addParameter(parameter);
        java.append('\n');
        line(java, 1, "public void " + identifier(provider.getFuncName())
                + "(UnitOfWork $work, boolean $writable, "
                + signature(parameters) + ") {");
        var body = new StringBuilder();
        emitRepositoryQueryCall(body, call, false, provider);
        emitTrace(java, provider, body);
        line(java, 1, "}");
    }

    private record BoundQuery(int argument, String member, SppLocalVar target, String namespace, String mapper) { }

    private List<BoundQuery> boundQueries(SppService service) throws CompilationException {
        String name = service.getFuncName();
        var scope = service.getScopeItem();
        if (service.getServiceType() != query || service.hasBusinessImplementation() || !scope.isLocal()
                || scope.isAsync() || service.hasLocalServiceBinding() || !scope.getRepositoryHydrationRules().isEmpty()
                || !service.getRoleHydrations().isEmpty())
            throw unsupported("combined or non-local APP MyBatis query binding on " + name);

        var formals = service.getServiceBody().getSppLocalVarList();
        var queries = new ArrayList<BoundQuery>();
        for (var binding : scope.getQueryBindings()) {
            if (!"mybatis".equals(binding.provider()))
                throw unsupported("custom APP query provider " + binding.provider() + " on " + name);
            int argument = binding.argumentIndex();
            String member = binding.member();
            var formal = formals.get(argument);
            var target = member.isEmpty() ? formal : service.getServiceBody().getQualifieField(formal.getName() + "." + member);
            if (target == null || !(target.getType() instanceof SppClass model) || model.getType() == null
                    || target.getArrayDimension() != 0 && !target.isParticipantCollection())
                throw unsupported("non-participant APP MyBatis query result on " + name);
            String namespace = pkg + "." + upper(plainName(name)) + "Query" + (queries.isEmpty() ? "" : queries.size() + 1);
            var mapper = SpringQueryMapper.select(project.source(), binding.reference(), namespace,
                    pkg + "." + identifier(model.getName()), project.sqlIdentifiers());
            queries.add(new BoundQuery(argument, member, target, namespace, mapper));
        }
        return queries;
    }

    private void emitBoundQueryResources() throws IOException, CompilationException {
        if (boundQueries.isEmpty()) return;
        project.useCustomQueries();
        for (var queries : boundQueries.values()) {
            for (var query : queries) {
                String file = query.namespace().substring(query.namespace().lastIndexOf('.') + 1);
                project.resource(project.mapperDirectory(domain.getName()) + "custom/" + file + ".xml", query.mapper());
            }
        }
        var java = new StringBuilder();
        line(java, 0, "@org.springframework.context.annotation.Configuration(proxyBeanMethods = false)");
        line(java, 0, "class AppQueryConfiguration {");
        line(java, 1, "@org.springframework.context.annotation.Bean");
        line(java, 1, "org.mybatis.spring.boot.autoconfigure.ConfigurationCustomizer "
                + lower(domain.getName()) + "AppQueryTypes() {");
        line(java, 2, "return configuration -> {");
        for (var unit : new TreeMap<>(domain.getMapsOfClass()).values()) {
            if (unit instanceof SppEnum enumeration && enumeration.isReal() && customWireCodes(enumeration)) {
                String type = identifier(enumeration.getName());
                line(java, 3, "configuration.getTypeHandlerRegistry().register(" + type + ".class, "
                        + type + ".CodeHandler.class);");
            }
        }
        line(java, 2, "};");
        line(java, 1, "}");
        line(java, 0, "}");
        project.javaFile(pkg, "AppQueryConfiguration", java.toString());
    }

    private void emitBoundQueryCall(StringBuilder java, SppScenario scenario, SppServiceCall call, boolean transaction)
            throws CompilationException {
        var service = call.getCallee();
        if (!call.getSharedPlayerBindings().isEmpty())
            throw unsupported("projected APP MyBatis query arguments on " + service.getFuncName());
        var formals = service.getServiceBody().getSppLocalVarList();
        var actuals = call.getSppParameterList();
        for (var query : boundQueries.get(service)) {
            var body = new StringBuilder();
            line(body, 2, "{");
            String rootPath = actuals.get(query.argument()).getName();
            String root = participantArgument(scenario, rootPath);
            rejectPersistenceIf(body, 3, root + " == null", "PARTICIPANT_INSTANCE_REQUIRED");
            String targetPath = query.member().isEmpty() ? rootPath : rootPath + "." + query.member();
            String target = participantArgument(scenario, targetPath);
            if (!query.member().isEmpty() && query.member().contains(".")) {
                String owner = participantArgument(scenario, targetPath.substring(0, targetPath.lastIndexOf('.')));
                rejectPersistenceIf(body, 3, owner + " == null", "QUERY_PARTICIPANT_OWNER_REQUIRED");
            }
            line(body, 3, "var $parameters = new java.util.LinkedHashMap<String, Object>();");
            for (int index = 0; index < actuals.size(); index++)
                line(body, 3, "$parameters.put(" + quote(formals.get(index).getParticipantWireName()) + ", "
                        + participantArgument(scenario, actuals.get(index).getName()) + ");");
            line(body, 3, "var $rows = $querySession.<" + identifier(query.target().getType().getName())
                    + ">selectList(" + quote(query.namespace() + ".select") + ", $parameters);");
            if (query.target().isParticipantCollection()) {
                if (query.member().isEmpty()) line(body, 3, "SppCollections.hydrate(" + target + ", $rows);");
                else line(body, 3, participantSetter(scenario, targetPath) + "(SppCollections.assign("
                        + target + ", $rows));");
                line(body, 3, "$work.identify(" + root + ");");
                line(body, 3, "$work.identify(" + target + ");");
                line(body, 3, target + ".forEach($work::identify);");
            } else {
                rejectPersistenceIf(body, 3, "$rows.size() > 1", "QUERY_SCALAR_AMBIGUOUS: " + service.getFuncName());
                line(body, 3, "if (!$rows.isEmpty()) {");
                if (!query.member().isEmpty()) {
                    line(body, 4, participantSetter(scenario, targetPath) + "(SppParticipants.hydrateCopy("
                            + target + ", $rows.getFirst()));");
                } else line(body, 4, "SppParticipants.hydrateCopy(" + target + ", $rows.getFirst());");
                line(body, 4, "$work.identify(" + target + ");");
                line(body, 3, "} else $work.forgetIdentity(" + target + ");");
            }
            line(body, 2, "}");
            java.append(body);
        }
    }

    /** {@code constant} is the Java value of a named business constant the column is compared with (no argument is read), else null. */
    private record QueryInput(int argument, String property, Table owner, Column column, ForeignKey association, PathPredicate joined,
                              RepositoryHydrationRule.Op operation, boolean tuple, String constant) { }
    /** A row-cache entry may depend only on ordinary columns of this table. */
    private boolean cachedQuery(RepositoryQuery query) {
        var table = query.table();
        if (!rowCached(table) || query.inputs().stream().anyMatch(input ->
                input.association() != null || input.joined() != null || input.column().field().isQuantum())) return false;
        return !table.invocationCached() || query.inputs().size() == table.keys().size()
                && query.inputs().stream().allMatch(input -> input.operation() == RepositoryHydrationRule.Op.EQ)
                && table.keys().containsAll(query.inputs().stream().map(QueryInput::column).toList());
    }

    private String repositorySelect(RepositoryQuery query, List<String> args, String lock) {
        String mapper = query.table().variable();
        String select = mapper + ".sppHeld(" + lock + ", " + mapper + "." + query.method()
                + "(" + String.join(", ", args) + "))";
        if (!cachedQuery(query)) return select;
        var cachedArgs = new ArrayList<String>(List.of(mapper));
        cachedArgs.addAll(args.subList(0, args.size() - 1));
        String cached = readCacheInterception(pkg, query.table()) + "." + query.method() + "(" + String.join(", ", cachedArgs) + ")";
        if (mergeQuantum(query.table())) cached = mapper + ".sppHeld(false, " + cached + ")";
        if (lock.equals("false")) return cached;
        return cachedQuantum(query.table()) && lock.equals("$writable") ? "(" + lock + " ? " + select + " : " + cached + ")" : select;
    }

    private record RepositoryQuery(Table table, String method, int result, String resultMember, boolean collection,
                                   RepositoryHydrationRule rule, List<QueryInput> inputs,
                                   SppClass resultType, SharedPlayerBinding projection, boolean identityBatch) { }

    private static boolean isRepositoryQuery(SppService service) {
        if (service.getServiceType() != query || service.isImplicitParticipantCrud()
                || service.hasBusinessImplementation() || service.getScopeItem() == null)
            return false;
        var bindings = service.getScopeItem().getRepositoryHydrationRules();
        return !bindings.isEmpty() && bindings.stream().allMatch(binding -> binding.queryForm()
                || !binding.appDdlInferred()
                || Set.of("SPP_KEY_PARTICIPANT", "APP_DDL_PRIMARY_KEY", "APP_DDL_NAMED_INDEX").contains(
                        Objects.toString(binding.sourceHint(), "")));
    }

    private void emitRepositoryQueryCall(StringBuilder java, SppServiceCall call, boolean writable, SppService owner)
            throws CompilationException {
        var callee = call.getCallee();
        var scope = callee.getScopeItem();
        var queries = repositoryQueries.get(callee);
        if (queries == null) {
            queries = new ArrayList<>();
            for (var rule : scope.getRepositoryHydrationRules())
                queries.add(repositoryQuery(callee, rule, queries.size()));
            repositoryQueries.put(callee, queries);
        }
        // A local provider receives the caller's transaction mode. Direct scenario reads have a fixed lock policy.
        boolean provider = owner == callee;
        boolean locked = scope.isRepositoryReadLocked() || writable && owner.requiresLockedQuery(call);
        if (locked && !writable && !provider)
            throw unsupported("locked APP query without a writable transaction on " + callee.getFuncName());
        String lock = provider ? "$writable" : Boolean.toString(locked);
        for (var query : queries) {
            if (query.identityBatch()) emitRepositoryIdentityBatch(java, call, lock, owner, query);
            else emitRepositoryRead(java, call, lock, owner, query);
        }
    }

    private void emitRepositoryIdentityBatch(StringBuilder java, SppServiceCall call, String lock, SppService owner,
                                             RepositoryQuery query) throws CompilationException {
        var service = call.getCallee();
        if (query.projection() != null || !call.getSharedPlayerBindings().isEmpty()
                || !service.getRoleHydrations().isEmpty() || query.inputs().stream().anyMatch(input -> input.association() != null))
            throw unsupported("projected or associated identity batch in APP query " + service.getFuncName());
        String result = participantArgument(owner, call.getSppParameterList().get(query.result()).getName());
        String type = query.resultType().getName();
        line(java, 2, "{");
        rejectPersistenceIf(java, 3, result + " == null", "PARTICIPANT_INSTANCE_REQUIRED");
        line(java, 3, "var $ordered = new java.util.ArrayList<" + type + ">(" + result + ");");
        line(java, 3, "$ordered.sort(java.util.Comparator.nullsFirst(java.util.Comparator.comparing($item ->");
        var order = query.inputs().stream().map(input -> "Objects.toString("
                + canonicalKey(query.table(), input.column(), getter("$item", input.property())) + ", \"\")").toList();
        String key = order.size() == 1 ? order.getFirst() : order.stream()
                .map(value -> value + ".replace(\"%\", \"%25\").replace(\"|\", \"%7C\")")
                .collect(Collectors.joining(", ", "String.join(\"|\", ", ")"));
        line(java, 4, key + ")));");
        line(java, 3, "for (var $item : $ordered) {");
        line(java, 4, "if ($item == null) continue;");
        var args = new ArrayList<String>();
        var missing = new ArrayList<String>();
        for (var input : query.inputs()) {
            String argument = "$queryKey" + args.size();
            line(java, 4, "var " + argument + " = "
                    + canonicalKey(query.table(), input.column(), getter("$item", input.property())) + ";");
            String missingKey = argument + " == null";
            if ("String".equals(input.column().field().getType().getName()) && blankKeyPolicy(query.table(), input.column()) == null)
                missingKey += " || " + argument + ".isBlank()";
            if (!query.rule().appDdlInferred())
                rejectPersistenceIf(java, 4, missingKey, input.property() + " is required for repository query");
            missing.add(missingKey);
            args.add(argument);
        }
        args.add(lock);
        String select = repositorySelect(query, args, lock);
        line(java, 4, "var $rows = " + String.join(" || ", missing) + " ? java.util.List.<" + type + ">of() : " + select + ";");
        rejectPersistenceIf(java, 4, "$rows.size() > 1", "REPOSITORY_SCALAR_QUERY_AMBIGUOUS");
        line(java, 4, "if ($rows.isEmpty()) $work.forgetIdentity($item);");
        line(java, 4, "else {");
        line(java, 5, "SppParticipants.hydrateCopy($item, $rows.getFirst());");
        line(java, 5, "$work.identify($item);");
        line(java, 4, "}");
        if (query.table().hasRevision())
            line(java, 4, "$work.remember($item, $rows.isEmpty() ? null : $rows.getFirst());");
        line(java, 3, "}");
        line(java, 3, "if (!" + result + ".isEmpty() && " + result + ".stream().allMatch($work::isIdentified)) "
                + "$work.identify(" + result + ");");
        line(java, 3, "else $work.forgetIdentity(" + result + ");");
        line(java, 2, "}");
    }

    private void emitRepositoryRead(StringBuilder java, SppServiceCall call, String lock, SppService owner,
                                    RepositoryQuery query) throws CompilationException {
        var callee = call.getCallee();
        if (query.inputs().stream().anyMatch(input -> input.association() != null)) {
            if (lock.equals("true")) throw unsupported("locked APP query with an association on " + callee.getFuncName());
            if (lock.equals("$writable")) rejectPersistenceIf(java, 2, lock, "LOCKED_REPOSITORY_QUERY_UNSUPPORTED");
        }

        line(java, 2, "{");
        var actuals = call.getSppParameterList();
        var args = new ArrayList<String>();
        var adapters = call.getSharedPlayerBindings();
        for (var input : query.inputs()) {
            if (input.constant() != null) {
                String argument = "$queryKey" + args.size();
                line(java, 3, "var " + argument + " = " + canonicalKey(input.owner(), input.column(), input.constant()) + ";");
                args.add(argument);
                continue;
            }
            int index = input.argument();
            String root = actuals.get(index).getName();
            String argument = "$queryKey" + args.size();
            String property = queryArgumentProperty(callee, adapters.get(index), input.property());
            String value = "@value".equals(property) ? participantArgument(owner, root)
                    : nullableParticipantFact(owner, root, property);
            if (input.operation() == RepositoryHydrationRule.Op.IN) {
                String canonical = canonicalKey(input.owner(), input.column(), "$value");
                String keep = "$value != null";
                if ("String".equals(input.column().field().getType().getName())
                        && blankKeyPolicy(input.owner(), input.column()) == null) keep += " && !$value.isBlank()";
                line(java, 3, "var " + argument + " = SppCollections.iterable(" + value
                        + ").stream().map($value -> " + canonical + ").filter($value -> " + keep
                        + ").distinct().toList();");
                args.add(argument);
                continue;
            }
            line(java, 3, "var " + argument + " = " + canonicalKey(input.owner(), input.column(), value) + ";");
            String missing = argument + " == null";
            boolean explicitBlank = call.getBoundReadKeys().stream().anyMatch(key ->
                    key.blank() && key.target().equals(root + "." + property));
            if ("String".equals(input.column().field().getType().getName())
                    && blankKeyPolicy(input.owner(), input.column()) == null && !explicitBlank)
                missing += " || " + argument + ".isBlank()";
            if (!query.rule().queryForm() && !query.rule().appDdlInferred())
                rejectPersistenceIf(java, 3, missing, input.property() + " is required for repository query");
            else line(java, 3, "if (" + missing + ") " + argument + " = null;");
            args.add(argument);
        }
        args.add(lock);
        String rootPath = actuals.get(query.result()).getName();
        var adapter = adapters.get(query.result());
        boolean nested = !query.resultMember().isEmpty();
        String resultPath = nested ? rootPath + "." + queryArgumentProperty(callee, adapter, query.resultMember()) : rootPath;
        String result = participantArgument(owner, resultPath);
        if (adapter != null && !callee.getRoleHydrations().isEmpty())
            throw unsupported("performer hydration after projected APP query " + callee.getFuncName());
        if (nested) {
            String resultOwner = participantArgument(owner, resultPath.substring(0, resultPath.lastIndexOf('.')));
            rejectPersistenceIf(java, 3, resultOwner + " == null", "QUERY_PARTICIPANT_OWNER_REQUIRED");
        }
        String select = repositorySelect(query, args, lock);
        String row = "$row" + queryOrdinal++;
        line(java, 3, "var $rows = " + select + ";");
        String hydratedRows = projectQueryRows(java, query, nested ? null : adapter);
        if (query.collection()) {
            if (nested) {
                line(java, 3, participantSetter(owner, resultPath) + "(SppCollections.assign(" + result + ", " + hydratedRows + "));");
                line(java, 3, "$work.identify(" + participantArgument(owner, rootPath) + ");");
            } else line(java, 3, "SppCollections.hydrate(" + result + ", " + hydratedRows + ");");
            line(java, 3, "$work.identify(" + result + ");");
            line(java, 3, "for (int $index = 0; $index < $rows.size(); $index++) {");
            line(java, 4, "var $member = " + result + ".get($index);");
            line(java, 4, "$work.identify($member);");
            if (query.table().hasRevision())
                line(java, 4, "$work.remember($member, $rows.get($index));");
        } else {
            rejectPersistenceIf(java, 3, result + " == null", "QUERY_PARTICIPANT_INSTANCE_REQUIRED");
            rejectPersistenceIf(java, 3, "$rows.size() > 1", "REPOSITORY_SCALAR_QUERY_AMBIGUOUS");
            line(java, 3, "var " + row + " = $rows.isEmpty() ? null : $rows.getFirst();");
            line(java, 3, "if (" + row + " != null) {");
            if (!nested && adapter != null) {
                emitQueryProjection(java, 4, hydratedRows + ".getFirst()", result, query.resultType(), adapter.source(),
                        adapter.fields());
            } else line(java, 4, "SppParticipants.hydrateCopy(" + result + ", " + hydratedRows + ".getFirst());");
            line(java, 4, "$work.identify(" + result + ");");
        }
        var hydrations = new StringBuilder();
        for (var step : callee.getRoleHydrations()) {
            if (step.participantIndex() != query.result())
                throw unsupported("APP query hydration of a non-result participant on " + callee.getFuncName());
            emitRoleHydration(hydrations, callee, step, query.collection() ? "$member" : result, lock);
        }
        java.append(hydrations.toString().indent(8));
        if (query.collection()) {
            line(java, 3, "}");
        } else {
            line(java, 3, "} else $work.forgetIdentity(" + result + ");");
            if (query.table().hasRevision()) line(java, 3, "$work.remember(" + result + ", " + row + ");");
        }
        line(java, 2, "}");
    }

    private static String queryArgumentProperty(SppService service, SharedPlayerBinding adapter, String property)
            throws CompilationException {
        if (adapter == null) return property;
        String mapped = adapter.projection() == null && !property.startsWith("@")
                ? SharedPlayerBinding.sourcePath(adapter.fields(), property) : null;
        if (mapped == null)
            throw unsupported("unresolved role fact " + property + " in APP query " + service.getFuncName());
        return mapped;
    }

    private String projectQueryRows(StringBuilder java, RepositoryQuery query, SharedPlayerBinding adapter)
            throws CompilationException {
        if (adapter != null && (adapter.projection() != null || query.collection()))
            throw unsupported("computed or collection role argument in APP query " + query.method());
        if (query.projection() == null) return "$rows";
        line(java, 3, "var $projectedRows = $rows.stream().map($storedRow -> {");
        line(java, 4, "var $projectedRow = new " + query.resultType().getName() + "();");
        for (var fact : query.projection().fields().entrySet())
            emitSimpleRoleFact(java, 4, "$storedRow", "$projectedRow", query.table().model().getField(fact.getValue()),
                    query.resultType().getField(fact.getKey()), "APP query projection " + query.method());
        line(java, 4, "return $projectedRow;");
        line(java, 3, "}).toList();");
        return "$projectedRows";
    }

    private static void emitQueryProjection(StringBuilder java, int depth, String source, String target,
                                            SppClass from, SppClass to, Map<String, String> fields)
            throws CompilationException {
        for (var field : fields.entrySet())
            emitSimpleRoleFact(java, depth, source, target, from.getField(field.getKey()), to.getField(field.getValue()),
                    "APP query projection " + from.getName() + " -> " + to.getName());
    }

    private BlankPolicy blankKeyPolicy(Table table, Column column) {
        return BlankPolicy.declaredKey(domain, table.model().getName(), column.property());
    }

    private String canonicalKey(Table table, Column column, String value) {
        var policy = blankKeyPolicy(table, column);
        return policy == null ? value : "SppText.canonicalBlank(" + value + ", "
                + policy.readsNull() + ", " + policy.readsEmpty() + ", " + policy.readsSpaces() + ", "
                + policy.canonicalJava(column.field()) + ")";
    }

    private RepositoryQuery repositoryQuery(SppService service, RepositoryHydrationRule binding, int ordinal)
            throws CompilationException {
        var scope = service.getScopeItem();
        String name = service.getFuncName();
        var table = tables.get(binding.objectType());
        if (table == null || table.relationships() != null || !binding.keyRewrites().isEmpty())
            throw unsupported("non-local or intercepted APP query " + name);
        var repositories = domain.getRuleBlock().getAppRepositoryAdapters();
        if (repositories.stream().noneMatch(repository ->
                (binding.repositoryName() == null ? "true".equals(repository.getConfiguration().get("default"))
                        || repositories.size() == 1 : binding.repositoryName().equals(repository.getName()))
                        && Set.of("jdbcObjectRepository", "jdbc-object-repository").contains(repository.getAdapterName())
                        && "true".equals(repository.getConfiguration().get("appDdlTables"))))
            throw unsupported("repository adapter for APP query " + name);
        var formals = service.getServiceBody().getSppLocalVarList();
        String[] resultPath = binding.responseMethodName().split("\\.", 2);
        String member = resultPath.length == 1 ? "" : resultPath[1];
        int result = -1;
        for (int index = 0; index < formals.size(); index++)
            if (formals.get(index).getName().equals(resultPath[0])) result = index;
        var resultField = service.getServiceBody().getQualifieField(binding.responseMethodName());
        var projection = service.getRepositoryResultProjection(binding.responseMethodName());
        if (result < 0 || resultField == null || !(resultField.getType() instanceof SppClass resultType)
                || resultType != table.model() && (projection == null || projection.projection() != null)
                || resultField.getArrayDimension() != 0 && !resultField.isParticipantCollection()
                || !member.isEmpty() && !service.getRoleHydrations().isEmpty())
            throw unsupported("role or projected APP query result on " + name);
        boolean collection = resultField.isParticipantCollection();
        final int resultIndex = result;
        boolean identityBatch = collection && !binding.queryForm() && member.isEmpty() && !binding.keyTargets().isEmpty()
                && binding.keyTargets().stream().allMatch(key -> !key.isConstant() && key.argumentIndex() == resultIndex);
        if (collection && scope.isOptionalRepository() && !identityBatch)
            throw unsupported("optional collection APP query result on " + name);
        var inputs = new ArrayList<QueryInput>();
        for (var key : binding.keyTargets()) {
            var path = scope.queryPath(key);
            var owner = path == null ? table : tables.get(path.steps().getLast().table().getEntity().getName());
            var prefix = path == null ? null : predicatePrefix(table, path);
            var column = owner.column(path == null ? key.getRepositoryObjectIdPath() : path.field());
            if (key.isConstant()) {
                if (column == null || column.field().isQuantum() || key.op() == RepositoryHydrationRule.Op.IN)
                    throw unsupported("constant APP query predicate on " + name);
                inputs.add(new QueryInput(-1, key.getObjectIdPath(), owner, column, null, prefix, key.op(), key.tuple(), key.constant()));
                continue;
            }
            int index = key.argumentIndex();
            String property = key.getObjectIdPath();
            var formal = index < 0 || index >= formals.size() ? null : formals.get(index);
            var input = formal == null ? null : "@value".equals(property) ? formal
                    : service.getServiceBody().getQualifieField(formal.getName() + "." + property);
            boolean membership = key.op() == RepositoryHydrationRule.Op.IN;
            if (column == null || column.field().isQuantum() || input == null
                    || (input != formal && formal.getArrayDimension() != 0 && !identityBatch)
                    || input.getArrayDimension() != (membership ? 1 : 0)
                    || !javaType(input).equals(javaType(column.field()) + (membership ? "[]" : "")))
                throw unsupported("array, projected or compound APP query predicate on " + name);
            var association = table.foreignKeys().stream().filter(foreign -> foreign.column() == column)
                    .findFirst().orElse(null);
            if (column.property().contains(".") && (association == null || !tables.containsKey(association.targetModel())))
                throw unsupported("nested APP query path without a mapped foreign key on " + name + ": " + column.property());
            // A composite foreign key keeps its values in its own columns, so no join to the referenced table is needed.
            inputs.add(new QueryInput(index, property, owner, column, association != null && association.composite() ? null : association, prefix,
                    key.op(), key.tuple(), null));
        }
        String method = "select" + upper(plainName(name)) + (ordinal == 0 ? "" : ordinal + 1);
        return new RepositoryQuery(table, method, result, member, collection, binding, inputs, resultType, projection, identityBatch);
    }

    private record PathPredicate(String sql, String alias, int depth) { }

    /** A correlated predicate keeps both the result map and FOR UPDATE scoped to the stored participant. */
    private PathPredicate predicatePrefix(Table table, RepositoryQueryPath path) throws CompilationException {
        String source = "r";
        var sql = new StringBuilder();
        int depth = 0;
        for (var step : path.steps()) {
            var target = tables.get(step.table().getEntity().getName());
            if (target == null || !domain.getName().equals(step.domain()) || step.slot() != null)
                throw unsupported("external or independent performer query path to " + step.table().getName());
            String alias = "q" + ++depth;
            sql.append("EXISTS (SELECT 1 FROM ").append(target.name()).append(" ").append(alias).append(" WHERE ");
            var links = new ArrayList<String>();
            for (int i = 0; i < target.keys().size(); i++) {
                var key = target.keys().get(i);
                String local = step.association() == null ? step.mappedKeys().get(i)
                        : step.association() + "." + key.property();
                var column = table.column(local);
                if (column == null) throw unsupported("unmapped join key " + local + " on " + table.name());
                links.add(source + "." + column.name() + " = " + alias + "." + key.name());
            }
            sql.append(String.join(" AND ", links)).append(" AND ");
            table = target;
            source = alias;
        }
        return new PathPredicate(sql.toString(), source, depth);
    }

    private static String nullableParticipantFact(SppService owner, String root, String member) throws CompilationException {
        var parents = new ArrayList<String>();
        parents.add(participantArgument(owner, root) + " == null");
        for (int dot = member.indexOf('.'); dot >= 0; dot = member.indexOf('.', dot + 1))
            parents.add(participantArgument(owner, root + "." + member.substring(0, dot)) + " == null");
        return String.join(" || ", parents) + " ? null : " + participantArgument(owner, root + "." + member);
    }

    private void emitRepositorySelect(StringBuilder mapper, StringBuilder xml, RepositoryQuery query)
            throws CompilationException {
        var arguments = new ArrayList<String>();
        var predicates = new ArrayList<String>();
        var joins = new LinkedHashMap<ForeignKey, String>();
        var ordering = new LinkedHashMap<Column, String>();
        var tupleColumns = new ArrayList<String>();
        var tupleParameters = new ArrayList<String>();
        var tupleNames = new ArrayList<String>();
        RepositoryHydrationRule.Op tupleOperation = null;
        for (var input : query.inputs()) {
            String name = "value" + arguments.size();
            String type = javaType(input.column().field());
            if (input.operation() == RepositoryHydrationRule.Op.IN) type = "java.util.List<" + type + ">";
            arguments.add("@Param(" + quote(name) + ") " + type + " " + name);
            var joined = input.joined();
            String column = (joined == null ? "r." : joined.sql() + joined.alias() + ".") + input.column().name();
            String close = joined == null ? "" : ")".repeat(joined.depth());
            var association = input.association();
            if (association != null) {
                var target = tables.get(association.targetModel());
                var targetKey = target.column(association.targetKey());
                if (targetKey == null) throw unsupported("unmapped referenced key on " + query.method());
                if (joins.containsKey(association)) throw unsupported("repeated association predicate on " + query.method());
                String prefix = "ref" + joins.size();
                String foreignColumn = prefix + "." + targetKey.name();
                joins.put(association, "\nLEFT JOIN " + target.name() + " " + prefix + " ON " + column + " = " + foreignColumn);
                column = "COALESCE(" + foreignColumn + ", " + column + ")";
            }
            if (input.operation() == RepositoryHydrationRule.Op.IN) {
                predicates.add("<choose><when test=\"" + name + ".size() > 0\">" + column
                        + " IN <foreach collection=\"" + name + "\" item=\"member\" open=\"(\" separator=\",\" close=\")\">"
                        + parameter(input.column(), "member") + "</foreach>" + close + "</when><otherwise>1 = 0</otherwise></choose>");
                continue;
            }
            if (input.operation() != RepositoryHydrationRule.Op.EQ)
                ordering.put(input.column(), column + (query.rule().descending() ? " DESC" : ""));
            String value = parameter(input.column(), name);
            if (input.tuple()) {
                tupleColumns.add(column);
                tupleParameters.add(value);
                tupleNames.add(name);
                tupleOperation = input.operation();
            } else predicates.add(column + " " + queryOperator(input.operation()) + " " + value + close);
        }
        if (tupleOperation != null) {
            var present = tupleNames.stream().map(name -> name + " != null").toList();
            predicates.add("<choose><when test=\"" + String.join(" and ", present) + "\">"
                    + tupleRange(tupleColumns, tupleParameters, tupleOperation)
                    + "</when><otherwise>1 = 0</otherwise></choose>");
        }
        arguments.add("@Param(\"lockRows\") boolean lockRows");
        boolean ledger = ledgerReads(query.table());
        String select = ledger ? query.method() + "Rows" : query.method();
        line(mapper, 1, "java.util.List<" + query.table().model().getName() + "> " + select
                + "(" + String.join(", ", arguments) + ");");
        if (ledger) emitLedgerSelect(mapper, query.table().model().getName(), query.method(), select, arguments);
        if (cachedQuery(query)) {
            var declared = arguments.subList(0, arguments.size() - 1).stream()
                    .map(argument -> argument.replaceFirst("^@Param\\(\"[^\"]*\"\\) ", "")).toList();
            var values = IntStream.range(0, declared.size()).mapToObj(index -> "value" + index).toList();
            String model = query.table().model().getName();
            line(interception, 1, "/** Intercepts the query service {@code " + query.method() + "} at its entry and exit. */");
            line(interception, 1, "public static java.util.List<" + model + "> " + query.method() + "(" + query.table().mapper()
                    + " mapper" + (declared.isEmpty() ? "" : ", ") + String.join(", ", declared) + ") {");
            String read = cacheHelper(query.table()) + ".readList(" + quote(query.table().name()) + ", "
                    + project.basePackage() + ".SppTxRows.key(" + Stream.concat(Stream.of(quote(query.method())), values.stream())
                            .collect(Collectors.joining(", ")) + "), () -> mapper." + query.method() + "("
                    + String.join(", ", values) + (values.isEmpty() ? "" : ", ") + "false), ";
            if (query.table().hasQuantum()) read += "mapper::sppCopyOrdinary, mapper::sppRefreshQuantum)";
            else read += "mapper::sppCopy)";
            line(interception, 2, "return " + read + ";");
            line(interception, 1, "}");
        }
        String where = predicates.isEmpty() ? "" : "\nWHERE " + String.join("\n  AND ", predicates);
        query.table().keys().forEach(key -> ordering.putIfAbsent(key, "r." + key.name()));
        String order = String.join(", ", ordering.values());
        String limit = query.rule().limit() > 0 ? "\nFETCH FIRST " + query.rule().limit() + " ROWS ONLY" : "";
        String fresh = cachedQuantum(query.table()) ? FRESH_SELECT : "";
        sql(xml, "select", select, " resultMap=\"row\"" + fresh, "SELECT " + (ledger
                ? String.join(", ", ledgerReadColumns(query.table(), "r.")) : "r.*") + "\nFROM " + query.table().name() + " r"
                + String.join("", joins.values()) + where + "\nORDER BY " + order + limit
                + "\n<if test=\"lockRows\">FOR UPDATE</if>");
    }

    private static String queryOperator(RepositoryHydrationRule.Op operation) {
        return switch (operation) {
            case EQ -> "=";
            case GT -> "&gt;";
            case GE -> "&gt;=";
            case LT -> "&lt;";
            case LE -> "&lt;=";
            case IN -> throw new IllegalArgumentException("Membership uses a list of parameters");
        };
    }

    private static String tupleRange(List<String> columns, List<String> parameters, RepositoryHydrationRule.Op operation) {
        int last = columns.size() - 1;
        String condition = columns.get(last) + " " + queryOperator(operation) + " " + parameters.get(last);
        String strict = operation == RepositoryHydrationRule.Op.GE || operation == RepositoryHydrationRule.Op.GT
                ? "&gt;" : "&lt;";
        for (int index = last - 1; index >= 0; index--) {
            String column = columns.get(index);
            String value = parameters.get(index);
            condition = "(" + column + " " + strict + " " + value + " OR (" + column + " = " + value
                    + " AND " + condition + "))";
        }
        return condition;
    }

    private record RoleArgument(String source, String target, Map<String, String> fields) { }

    private void emitCalculationCall(StringBuilder java, SppServiceCall call) throws CompilationException {
        var bindings = call.getSharedPlayerBindings();
        var actuals = call.getSppParameterList();
        String method = atomicCall(identifier(call.getCallee().getFuncName()));
        if (bindings.isEmpty()) {
            String parameters = arguments(actuals);
            var arguments = new ArrayList<String>();
            arguments.add("$traceArgument");
            if (atomicNeedsWork(call.getCallee())) arguments.add("$work");
            if (!parameters.isEmpty()) arguments.add(parameters);
            line(java, 2, method + "(" + String.join(", ", arguments) + ");");
            return;
        }
        var sources = new ArrayList<String>();
        for (var actual : actuals) sources.add(variable(actual.getName()));
        emitRoleCalculation(java, method, call.getCallee(), sources, bindings, 2);
    }

    private void emitRoleCalculation(StringBuilder result, String method, SppService callee,
                                     List<String> sources, Map<Integer, SharedPlayerBinding> bindings, int depth)
            throws CompilationException {
        var java = new StringBuilder();
        // The native engine merges role arguments back after a successful invocation.
        line(java, 2, "{");
        var roles = new ArrayList<RoleArgument>();
        var arguments = new ArrayList<String>();
        arguments.add("$traceArgument");
        if (atomicNeedsWork(callee)) arguments.add("$work");
        var formals = callee.getServiceBody().getSppLocalVarList();
        boolean writes = callee.getServiceType() == calculate;
        for (int index = 0; index < sources.size(); index++) {
            String source = sources.get(index);
            var binding = bindings.get(index);
            if (binding == null) {
                arguments.add(source);
                continue;
            }
            var formal = formals.get(index);
            var type = (SppClass) formal.getType();
            if (binding.projection() != null || formal.getArrayDimension() != 0)
                throw unsupported("calculated or collection role projection on " + method);
            String target = "$role" + index;
            line(java, 3, "var " + target + " = " + source + " == null ? null : new " + javaType(formal) + "();");
            line(java, 3, "if (" + target + " != null) {");
            emitConfirmation(java, 4, source, target);
            for (var entry : binding.fields().entrySet()) {
                var to = type.getField(entry.getKey());
                var from = binding.source().getField(entry.getValue());
                if (to.isQuantum() || to.getArrayDimension() != 0 || to.getType() instanceof SppClass && to.getType().getType() != null
                        || !javaType(to).equals(javaType(from))
                        || !Objects.equals(to.getJavaType(), from.getJavaType()))
                    throw unsupported("non-scalar or converted role fact " + type.getName() + "." + to.getName());
                line(java, 4, target + ".set" + upper(entry.getKey()) + "(" + source + ".get" + upper(entry.getValue()) + "());");
            }
            line(java, 3, "}");
            if (writes) {
                for (var field : binding.fields().keySet())
                    line(java, 3, "var " + target + "_" + field + " = " + target + " == null ? null : "
                            + target + ".get" + upper(field) + "();");
            }
            arguments.add(target);
            roles.add(new RoleArgument(source, target, binding.fields()));
        }
        line(java, 3, method + "(" + String.join(", ", arguments) + ");");
        if (writes) {
            for (var role : roles) {
                if (role.fields().isEmpty()) continue;
                line(java, 3, "if (" + role.target() + " != null) {");
                for (var field : role.fields().entrySet()) {
                    String value = role.target() + ".get" + upper(field.getKey()) + "()";
                    line(java, 4, "if (!Objects.equals(" + role.target() + "_" + field.getKey() + ", " + value + ")) {");
                    line(java, 5, role.source() + ".set" + upper(field.getValue()) + "(" + value + ");");
                    line(java, 4, "}");
                }
                line(java, 3, "}");
            }
        }
        line(java, 2, "}");
        result.append(java.toString().indent(4 * (depth - 2)));
    }

    private static List<IServiceBodyStatement> serialStatements(List<IServiceBodyStatement> statements) {
        if (statements == null) return List.of();
        var flattened = new ArrayList<IServiceBodyStatement>();
        for (var statement : statements) {
            if (statement instanceof ExecuteBlock block && isSerialBlock(block)
                    && !containsStatement(block.getSppServiceCallList(), SpringDomainEmitter::isCheck))
                flattened.addAll(serialStatements(block.getSppServiceCallList()));
            else flattened.add(statement);
        }
        return flattened;
    }

    private static List<IServiceBodyStatement> scenarioBody(List<IServiceBodyStatement> statements) {
        if (statements != null && statements.size() == 1 && statements.getFirst() instanceof ExecuteBlock block
                && isSerialBlock(block)) return block.getSppServiceCallList();
        return statements;
    }

    private static boolean isSerialBlock(ExecuteBlock block) {
        return block.getClass() == ExecuteBlock.class && block.getScenarioType() == serial;
    }

    private static boolean isCheck(IServiceBodyStatement statement) {
        return statement instanceof SppServiceCall call && (call.getIdentityTarget() != null
                || call.getCallee() != null && call.getCallee().getServiceType() == check);
    }

    private static boolean containsStatement(List<IServiceBodyStatement> statements,
                                             java.util.function.Predicate<IServiceBodyStatement> matches) {
        if (statements == null) return false;
        for (var statement : statements) {
            if (matches.test(statement)) return true;
            if (statement instanceof ServiceBaseBody block && containsStatement(block.getSppServiceCallList(), matches)) return true;
        }
        return false;
    }

    private String storageClass(SppClass model) {
        var position = domain.sourceOf(model);
        String[] path = position == null ? new String[0] : position.file().split("/");
        // Domain subdirectories group related persistence models.
        if (path.length <= 2) return upper(model.getName()) + "Store";
        String directory = position.file().substring(0, position.file().lastIndexOf('/') + 1);
        long groupSize = tables.values().stream().filter(table -> {
            var location = domain.sourceOf(table.model());
            return location != null && location.file().startsWith(directory);
        }).count();
        String group = typeWords(path[path.length - 2]);
        if (groupSize > 7) {
            String file = path[path.length - 1].replaceFirst("\\.spp$", "");
            String prefix = domain.getName() + "-";
            if (file.startsWith(prefix)) file = file.substring(prefix.length());
            String name = typeWords(file);
            if (!name.isEmpty()) group = group + name;
        }
        return (group.isEmpty() ? upper(model.getName()) : group) + "Store";
    }

    private final Set<String> proceedingBeans = new LinkedHashSet<>();

    private static String proceedingBean(SppService service) {
        return upper(service.getFuncName()) + "Interception";
    }

    /** Generate exactly one continuation per bound service, including when there are several callers. */
    private void emitProceedingService(Map<String, StringBuilder> members, SppService service) throws CompilationException {
        project.proceeding = true;
        String owner = proceedingBean(service);
        proceedingBeans.add(owner);
        var binding = service.getTechnicalBindings().getFirst();
        var parameter = service.getServiceBody().getSppLocalVarList().getFirst();
        String type = javaType(parameter);
        String name = quote(domain.getName() + "." + service.getFuncName());
        var table = tables.get(parameter.getType().getName());
        if (table == null || table.hasQuantum() || table.relationships() != null)
            throw unsupported("detached insert requires an ordinary row on " + service.getFuncName());
        var methods = new StringBuilder();
        members.put(owner, methods);
        line(methods, 1, "private final com.servpp.service.technical.ProceedingService hook = new "
                + binding.implementation().className() + "();");
        line(methods, 1, "@jakarta.annotation.PostConstruct public void start() {");
        line(methods, 2, "var tx = new org.springframework.transaction.support.TransactionTemplate($transactionManager);");
        line(methods, 2, "tx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);");
        String method = identifier(service.getFuncName());
        var config = binding.implementation().configuration();
        if (!config.isEmpty()) {
            String entries = config.entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .map(e -> "java.util.Map.entry(" + quote(e.getKey()) + ", "
                            + com.servpp.lang.emit.native_.AppWiringEmit.physicalValue(e.getValue()) + ")")
                    .collect(Collectors.joining(", "));
            line(methods, 2, "hook.configure(java.util.Map.ofEntries(" + entries + "));");
        }
        line(methods, 2, "hook.bindBatch(" + name + ", " + type
                + ".class, rows -> tx.executeWithoutResult(status -> insertBatch(rows)));");
        line(methods, 1, "}");
        line(methods, 1, "@jakarta.annotation.PreDestroy public void close() { hook.close(); }");
        line(methods, 1, "public void awaitProceed() { hook.awaitIdle(); }");
        line(methods, 1, "void invoke(" + type + " $participant) {");
        rejectPersistenceIf(methods, 2, "$participant == null", "PERSISTENCE_MISSING_TARGET");
        for (var number : service.getScopeItem().getBusinessNumbers()) emitNumber(methods, table, "$participant", number);
        validateWriteKeys(methods, table, "$participant");
        line(methods, 2, "if (!hook.intercept(" + name + ", $participant)) " + method + "($participant);");
        line(methods, 1, "}");
        line(methods, 1, "private void insertBatch(java.util.List<" + type + "> rows) {");
        line(methods, 2, "if (rows.size() == 1) { " + method + "(rows.getFirst()); return; }");
        line(methods, 2, "for (var row : rows) {");
        emitCanonicalWriteKeys(methods, table, "row");
        if (table.hasRevision()) line(methods, 3, "row.setSppRevision(java.util.UUID.randomUUID().toString());");
        line(methods, 2, "}");
        line(methods, 2, "try {");
        rejectPersistenceIf(methods, 3, table.variable() + ".sppInsertBatch(rows) != rows.size()", "PERSISTENCE_INSERT_FAILED");
        line(methods, 2, "} catch (org.springframework.dao.DuplicateKeyException duplicate) {");
        line(methods, 3, "throw BusinessException.executionFailure(\"PERSISTENCE_ALREADY_EXISTS\");");
        line(methods, 2, "}");
        String keys = table.keys().stream().map(column -> getter("row", column)).collect(Collectors.joining(", "));
        line(methods, 2, "for (var row : rows) " + table.variable() + ".sppInserted(" + keys + ");");
        if (rowCached(table)) line(methods, 2, "for (var row : rows) " + readCacheInterception(pkg, table) + ".written(" + keys + ");");
        line(methods, 1, "}");
        line(methods, 1, "private void " + method + "(" + type + " $participant) {");
        emitCrudRow(methods, service, "true", table, "$participant", false, "insert");
        line(methods, 1, "}");
    }

    private static void invokeHook(StringBuilder java, SppServiceCall call, String argument) throws CompilationException {
        if (!call.getSharedPlayerBindings().isEmpty()) throw unsupported("detached insert on a projected argument");
        line(java, 2, "$" + lower(proceedingBean(call.getCallee())) + ".invoke(" + argument + ");");
    }

    private void emitStorageCall(StringBuilder java, SppServiceCall call, String writable, String argument)
            throws CompilationException {
        emitStorageCall(java, call, writable, argument, true);
    }

    private void emitStorageCall(StringBuilder java, SppServiceCall call, String writable, String argument,
                                 boolean trackRevisions) throws CompilationException {
        var service = call.getCallee();
        boolean read = service.getServiceType() == query;
        if (!read && !writable.equals("true"))
            throw unsupported("write without a source transaction in " + service.getFuncName());
        if (call.getSppParameterList().size() != 1)
            throw unsupported("CRUD without a single participant argument on " + service.getFuncName());
        if (proceeding(service)) {
            invokeHook(java, call, argument);
            return;
        }
        var parameter = call.getSppParameterList().getFirst();
        String type = javaType(parameter);
        var model = service.getImplicitCrudTarget();
        String owner = storageClass(model);
        String name = identifier(service.getFuncName());
        var table = tables.get(model.getName());
        boolean recordInsertRevision = !"insert".equals(service.getPersistenceOperation())
                || table != null && table.hasRevision() && trackRevisions;
        String identity = owner + "." + name + "(" + type + ")" + (recordInsertRevision ? "" : "#insertOnly");
        if (!storedOperations.containsKey(identity)) {
            var body = new StringBuilder();
            int ordinal = queryOrdinal;
            queryOrdinal = 0;
            String outerStore = memberStore;
            memberStore = owner;
            try {
                emitCrud(body, call, read ? "$writable" : "true", "$participant", recordInsertRevision);
            } finally {
                queryOrdinal = ordinal;
                memberStore = outerStore;
            }
            var methods = storage.computeIfAbsent(owner, unused -> new StringBuilder());
            methods.append('\n');
            boolean stateful = uses(body.toString(), "$work");
            storedOperations.put(identity, stateful);
            // An insert that records no revision and one that does can have the same signature: the one that comes
            // second takes a name of its own. A project that has no such pair keeps the plain names.
            String method = name;
            String signature = owner + "." + stateful + read + "." + type + ".";
            if (!storedSignatures.add(signature + name)) {
                method = name + (recordInsertRevision ? "WithRevision" : "Only");
                storedSignatures.add(signature + method);
            }
            storedMethods.put(identity, method);
            line(methods, 1, "/** " + description(method) + ". */");
            line(methods, 1, "void " + method + "(" + (stateful ? "UnitOfWork $work, " : "")
                    + (read ? "boolean $writable, " : "") + type + " $participant) {");
            methods.append(body);
            line(methods, 1, "}");
        }
        line(java, 2, "$" + lower(owner) + "." + storedMethods.get(identity) + "("
                + (storedOperations.get(identity) ? "$work, " : "")
                + (read ? writable + ", " : "") + argument + ");");
    }

    private void emitCrud(StringBuilder java, SppServiceCall call, String writable, String argument,
                          boolean recordInsertRevision) throws CompilationException {
        var callee = call.getCallee();
        if (call.getSppParameterList().size() != 1)
            throw unsupported("CRUD without a single participant argument on " + callee.getFuncName());
        if (!callee.getOwnedRoleWrites().isEmpty())
            throw unsupported("owned performer writes on " + callee.getFuncName());
        var participant = call.getSppParameterList().getFirst();
        javaType(participant);
        var model = callee.getImplicitCrudTarget();
        Table table = tables.get(model.getName());
        if (participant.getArrayDimension() != 0) {
            boolean query = callee.getServiceType() == com.servpp.lang.general.IConstance.ServiceType.query;
            if (!participant.isParticipantCollection() || table == null || !query && !writable.equals("true"))
                throw unsupported("collection CRUD on " + callee.getFuncName());
            line(java, 2, "for (var $member : SppCollections.iterable(" + argument + ")) {");
            var body = new StringBuilder();
            emitCrudRow(body, callee, writable, table, "$member", recordInsertRevision);
            java.append(body.toString().indent(4));
            line(java, 2, "}");
            if (query) {
                line(java, 2, "if (" + argument + " != null && !" + argument + ".isEmpty() && " + argument
                        + ".stream().allMatch($work::isIdentified)) $work.identify(" + argument + ");");
                line(java, 2, "else $work.forgetIdentity(" + argument + ");");
            }
            return;
        }
        if (table == null) {
            var player = playedRole(model);
            if (player != null) emitPlayedCrud(java, call, writable, argument, player);
            else emitLocalRoleFind(java, call, writable, model, argument);
            return;
        }
        emitCrudRow(java, callee, writable, table, argument, recordInsertRevision);
    }

    private record PersistenceWrite(int argument, Table table, String operation, boolean collection,
                                    SppService.PersistenceProjection projection) { }

    private static boolean needsExplicitPersistence(SppService service) {
        var scope = service.getScopeItem();
        return !service.isImplicitParticipantCrud() && scope != null && !scope.getPersistenceRules().isEmpty();
    }

    private List<PersistenceWrite> persistenceWrites(SppService service) throws CompilationException {
        var scope = service.getScopeItem();
        String detail = "explicit APP persistence rule on " + service.getFuncName();
        if (service.hasBusinessImplementation() || service.hasLocalServiceBinding()
                || service.getServiceType() != update || !scope.isLocal() || scope.isAsync()
                || !service.getOwnedRoleWrites().isEmpty())
            throw unsupported(detail + " with a business body, delegated storage or custom versioning");
        var formals = service.getServiceBody().getSppLocalVarList();
        var writes = new ArrayList<PersistenceWrite>();
        for (var rule : scope.getPersistenceRules()) {
            var table = tables.get(rule.objectType());
            int index = rule.argumentIndex();
            if (table == null || index < 0 || index >= formals.size())
                throw unsupported(detail + " without a local table and participant");
            var participant = formals.get(index);
            boolean collection = participant.isParticipantCollection();
            var projection = service.getPersistenceProjection(index);
            String operation = rule.operation();
            var expected = table.keys().stream().map(Column::property).collect(Collectors.toSet());
            var paths = new LinkedHashSet<String>();
            for (var key : rule.keys()) {
                if (key.argumentIndex() != index || !key.getObjectIdPath().equals(key.getRepositoryObjectIdPath())
                        || !paths.add(key.getObjectIdPath()))
                    throw unsupported(detail + " with a projected or repeated key");
            }
            if (participant.getType() != table.model()
                    && (projection == null || projection.player() != table.model() || projection.binding().projection() != null)
                    || participant.getArrayDimension() != 0 && !collection
                    || !paths.equals(expected) || !Set.of("insert", "insertIfAbsent", "update", "delete", "upsert").contains(operation)
                    || table.relationships() != null || table.performer() != null)
                throw unsupported(detail + " with a projected participant, alternate key or unsupported operation");
            if (operation.equals("delete") && table.hasQuantum() || operation.equals("update") && table.ordinary().isEmpty())
                throw unsupported(detail + " affecting a quantum-only table");
            writes.add(new PersistenceWrite(index, table, operation, collection, projection));
        }
        return writes;
    }

    private void validateWriteKeys(StringBuilder row, Table table, String target) throws CompilationException {
        for (var column : table.keys()) {
            String key = getter(target, column);
            String effective = canonicalKey(table, column, key);
            String missing = effective + " == null";
            if ("String".equals(column.field().getType().getName())
                    && blankKeyPolicy(table, column) == null) missing += " || " + key + ".isBlank()";
            rejectPersistenceIf(row, 2, missing, "PERSISTENCE_MISSING_KEY");
        }
    }

    private void emitPersistenceProvider(StringBuilder java, SppService provider) throws CompilationException {
        var parameters = provider.getServiceBody().getSppLocalVarList();
        var call = new SppServiceCall();
        call.setCallee(provider);
        parameters.forEach(call::addParameter);
        line(java, 1, "@Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)");
        line(java, 1, "public void " + identifier(provider.getFuncName())
                + "(UnitOfWork $work, boolean $writable, " + signature(parameters) + ") {");
        var body = new StringBuilder();
        emitExplicitPersistence(body, provider, call, true);
        emitTrace(java, provider, body);
        line(java, 1, "}");
    }

    private void emitExplicitPersistence(StringBuilder java, SppService scenario, SppServiceCall call, boolean writable)
            throws CompilationException {
        var callee = call.getCallee();
        var writes = persistenceWrites.get(callee);
        if (writes == null)
            throw unsupported("unresolved explicit APP persistence on " + callee.getFuncName());
        if (!writable)
            throw unsupported("explicit APP persistence without a writable transaction on " + callee.getFuncName());
        if (proceeding(callee)) {
            invokeHook(java, call, participantArgument(scenario, call.getSppParameterList().getFirst().getName()));
            return;
        }
        var body = new StringBuilder();
        for (var write : writes) {
            var actual = call.getSppParameterList().get(write.argument());
            String argument = participantArgument(scenario, actual.getName());
            rejectPersistenceIf(body, 2, argument + " == null", "PERSISTENCE_MISSING_TARGET");
            var row = new StringBuilder();
            String source = write.collection() ? "$member" : argument;
            if (write.collection())
                rejectPersistenceIf(row, 2, source + " == null", "PERSISTENCE_MISSING_TARGET");
            var adapter = call.getSharedPlayerBindings().get(write.argument());
            String target = write.projection() == null && adapter == null ? source
                    : emitPersistenceProjection(row, callee, write, adapter, (SppClass) actual.getType(), source);
            if ("insert".equals(write.operation())) {
                for (var number : callee.getScopeItem().getBusinessNumbers()) {
                    if (number.target().argumentIndex() != write.argument()) continue;
                    if (!source.equals(target)) throw unsupported("projected APP business number on " + callee.getFuncName());
                    emitNumber(row, write.table(), target, number);
                }
            }
            validateWriteKeys(row, write.table(), target);
            if (Set.of("upsert", "insertIfAbsent").contains(write.operation())) {
                emitAlternateInsert(row, write, target);
            } else {
                emitCrudRow(row, callee, "true", write.table(), target, revisionTracking.getOrDefault(scenario, true), write.operation());
            }
            if (!target.equals(source)) {
                if ("delete".equals(write.operation())) {
                    line(row, 2, "$work.forgetBaseline(" + source + ");");
                    line(row, 2, "$work.forgetIdentity(" + source + ");");
                } else {
                    for (var column : write.table().keys()) {
                        if (!column.property().contains(".") && blankKeyPolicy(write.table(), column) != null) {
                            String path = persistedParticipantPath(write, adapter, column.property());
                            emitSimpleRoleFact(row, 2, target, source, column.field(),
                                    ((SppClass) actual.getType()).getField(path), "projected APP persistence key");
                        }
                    }
                    if (write.table().hasRevision() && !Set.of("upsert", "insertIfAbsent").contains(write.operation()))
                        line(row, 2, "$work.remember(" + source + ", $work.baseline(" + target + "));");
                }
                line(row, 2, "$work.forgetBaseline(" + target + ");");
            }
            if (write.collection()) {
                line(body, 2, "for (var $member : " + argument + ") {");
                body.append(row.toString().indent(4));
                line(body, 2, "}");
            } else if (!target.equals(source)) {
                line(body, 2, "{");
                body.append(row.toString().indent(4));
                line(body, 2, "}");
            } else body.append(row);
        }
        // Each call with a role adapter may supply a different actual participant type.
        String method = identifier(callee.getFuncName());
        if (!call.getSharedPlayerBindings().isEmpty())
            method += "From" + call.getSppParameterList().stream().map(actual -> upper(actual.getType().getName()))
                    .collect(Collectors.joining());
        if (scenario instanceof SppScenario entry) emitScenarioSupport(java, entry, body, "Writes", method);
        else java.append(body);
    }

    private String emitPersistenceProjection(StringBuilder java, SppService service, PersistenceWrite write,
                                             SharedPlayerBinding adapter, SppClass sourceType, String source)
            throws CompilationException {
        var projection = write.projection();
        var table = write.table();
        String operation = write.operation();
        String diagnostic = "projected APP persistence on " + service.getFuncName();
        if (adapter != null && adapter.projection() != null
                || projection != null && projection.requiresPerformer() && sourceType != table.model())
            throw unsupported(diagnostic + " without a resolved player");
        var fields = new LinkedHashMap<String, String>();
        if (projection == null) fields.putAll(adapter.fields());
        else {
            for (String target : projection.binding().fields().keySet()) {
                String path = persistedParticipantPath(write, adapter, target);
                if (path != null) fields.put(target, path);
            }
        }
        for (var column : table.keys()) {
            String path = SharedPlayerBinding.sourcePath(fields, column.property());
            if (path == null || sourceType.getField(path.split("\\.", 2)[0]) == null)
                throw unsupported(diagnostic + " without a mapped primary key " + column.property());
        }
        String target = "$writeRow";
        boolean update = "update".equals(operation);
        if (update) {
            line(java, 2, "var $writeBaseline = $work.baseline(" + source + ");");
            rejectPersistenceIf(java, 2, "!($writeBaseline instanceof " + table.model().getName() + ")",
                    "PERSISTENCE_READ_REVISION_REQUIRED");
            line(java, 2, "var " + target + " = SppParticipants.hydrateCopy(null, (" + table.model().getName()
                    + ") $writeBaseline);");
            line(java, 2, "$work.remember(" + target + ", $writeBaseline);");
        } else {
            line(java, 2, "var " + target + " = new " + table.model().getName() + "();");
            if ("delete".equals(operation))
                line(java, 2, "$work.remember(" + target + ", $work.baseline(" + source + "));");
        }
        for (var field : fields.entrySet()) {
            var to = table.model().getField(field.getKey());
            var from = sourceType.getField(field.getValue());
            if (to == null || from == null) throw unsupported(diagnostic + " with an unresolved fact " + field.getKey());
            if (to.isQuantum() || "delete".equals(operation) && table.keys().stream()
                    .noneMatch(key -> key.property().equals(to.getName()) || key.property().startsWith(to.getName() + ".")))
                continue;
            emitSimpleRoleFact(java, 2, source, target, from, to, diagnostic);
        }
        return target;
    }

    private static String persistedParticipantPath(PersistenceWrite write, SharedPlayerBinding adapter, String property) {
        var projection = write.projection();
        String formalPath = projection == null ? property : SharedPlayerBinding.sourcePath(projection.binding().fields(), property);
        return adapter == null || formalPath == null ? formalPath : SharedPlayerBinding.sourcePath(adapter.fields(), formalPath);
    }

    private void emitAlternateInsert(StringBuilder java, PersistenceWrite write, String argument) throws CompilationException {
        var table = write.table();
        emitCanonicalWriteKeys(java, table, argument);
        String mapper = table.variable();
        if (table.hasRevision())
            line(java, 2, argument + ".setSppRevision(java.util.UUID.randomUUID().toString());");
        String key = table.keys().stream().map(column -> getter(argument, column)).collect(Collectors.joining(", "));
        if ("insertIfAbsent".equals(write.operation())) {
            // A hit stores nothing: the members the request supplied follow only a row this call inserted,
            // and outside the try, so a duplicate member key is not taken for the owner's duplicate.
            boolean members = insertsMembers(table.model());
            String inserted = "$inserted" + queryOrdinal++;
            if (members) line(java, 2, "boolean " + inserted + " = false;");
            line(java, 2, "try {");
            line(java, 3, "$transactions.nested(() -> {");
            rejectPersistenceIf(java, 4, mapper + insertMethod(table) + "(" + argument + ") != 1", "PERSISTENCE_INSERT_FAILED");
            line(java, 3, "});");
            if (!capturesInsert(table)) line(java, 3, mapper + ".sppInserted(" + key + ");");
            insertedExit(java, 3, table, key);
            // Only our successful insert establishes a new baseline. On a duplicate keep the earlier read.
            if (table.hasRevision()) rememberWritten(java, 3, mapper, argument, key);
            if (members) line(java, 3, inserted + " = true;");
            line(java, 2, "} catch (org.springframework.dao.DuplicateKeyException existing) {");
            line(java, 3, "// The savepoint has already recovered the enclosing transaction.");
            line(java, 2, "}");
            if (members) {
                line(java, 2, "if (" + inserted + ") {");
                emitMemberInserts(java, 3, table.model(), argument, key, "$work");
                line(java, 2, "}");
            }
            return;
        }
        // Use the same member view and owner key as insert, including composite foreign keys.
        // A hit writes back only changed members loaded by this call.
        boolean members = insertsMembers(table.model());
        line(java, 2, "if (" + mapper + ".sppCurrent(" + key + ") == null) {");
        emitInsertRow(java, 3, table, mapper, argument);
        if (!capturesInsert(table)) line(java, 3, mapper + ".sppInserted(" + key + ");");
        insertedExit(java, 3, table, key);
        if (members) {
            emitMemberInserts(java, 3, table.model(), argument, key, "$work");
            line(java, 2, "} else {");
            if (!table.ordinary().isEmpty()) {
                rejectPersistenceIf(java, 3, mapper + ".update(" + argument + ") != 1", "PERSISTENCE_NOT_FOUND");
                line(java, 3, mapper + ".sppWritten(" + key + ");");
                writtenExit(java, 3, this, table, key);
            }
            // The members the request carries are accepted, not written: only the changed members this call loaded.
            var writeBack = new StringBuilder();
            emitMemberWriteBack(writeBack, table.model(), argument);
            java.append(writeBack.toString().indent(4));
            line(java, 2, "}");
            return;
        }
        if (!table.ordinary().isEmpty()) {
            line(java, 2, "} else {");
            rejectPersistenceIf(java, 3, mapper + ".update(" + argument + ") != 1", "PERSISTENCE_NOT_FOUND");
            line(java, 3, mapper + ".sppWritten(" + key + ");");
            writtenExit(java, 3, this, table, key);
        }
        line(java, 2, "}");
        // an upsert that hits the stored owner stores its changed existing members like the built-in
        // update. Outside the if/else on purpose: an owner without ordinary columns has no else branch. Where the owner
        // was inserted no member has a baseline change, so nothing is written.
        emitMemberWriteBack(java, table.model(), argument);
    }

    private void emitCanonicalWriteKeys(StringBuilder java, Table table, String participant) {
        for (var column : table.keys()) {
            if (blankKeyPolicy(table, column) != null && !column.property().contains(".")) {
                line(java, 2, participant + ".set" + upper(column.property()) + "("
                        + canonicalKey(table, column, getter(participant, column)) + ");");
            }
        }
    }

    private String insertMethod(Table table) {
        return capturesInsert(table) ? ".sppInsert" : ".insert";
    }

    private void emitInsertRow(StringBuilder java, int depth, Table table, String mapper, String argument) {
        line(java, depth, "try {");
        rejectPersistenceIf(java, depth + 1, mapper + insertMethod(table) + "(" + argument + ") != 1", "PERSISTENCE_INSERT_FAILED");
        line(java, depth, "} catch (org.springframework.dao.DuplicateKeyException duplicate) {");
        line(java, depth + 1, "throw BusinessException.executionFailure(\"PERSISTENCE_ALREADY_EXISTS\");");
        line(java, depth, "}");
    }

    private void emitNumber(StringBuilder java, Table table, String argument,
                            com.servpp.lang.models.app.ScopeItem.BusinessNumber number) throws CompilationException {
        var column = table.column(number.target().getObjectIdPath());
        if (column == null || !"String".equals(javaType(column.field())) || column.property().contains("."))
            throw unsupported("unmapped APP business number " + number.target().objectPath());
        line(java, 2, argument + ".set" + upper(column.property()) + "(NumberService.assign("
                + getter(argument, column) + ", " + quote(number.prefix()) + "));");
    }

    private void emitCrudRow(StringBuilder java, SppService callee, String writable, Table table, String argument,
                             boolean recordInsertRevision) throws CompilationException {
        emitCrudRow(java, callee, writable, table, argument, recordInsertRevision,
                Objects.toString(callee.getPersistenceOperation(), "update"));
    }

    private void emitCrudRow(StringBuilder java, SppService callee, String writable, Table table, String argument,
                             boolean recordInsertRevision, String operation) throws CompilationException {
        boolean read = callee.getServiceType() == query;
        if (!read) emitCanonicalWriteKeys(java, table, argument);
        String key = table.keys().stream().map(column -> {
            String value = getter(argument, column);
            return read ? canonicalKey(table, column, value) : value;
        }).collect(Collectors.joining(", "));
        String mapper = table.variable();
        if (read) {
            String row = emitFind(java, table, argument, key, writable, null);
            for (var step : callee.getRoleHydrations()) emitRoleHydration(java, callee, step, argument, writable);
            if (table.hasRevision()) line(java, 2, "$work.remember(" + argument + ", " + row + ");");
            return;
        }
        if (!writable.equals("true") || !Set.of("insert", "update", "delete").contains(operation))
            throw unsupported("write without a source transaction in " + callee.getFuncName());
        String edits = "update".equals(operation) && callee.isImplicitParticipantCrud()
                ? emitResidentEdits(java, table.model(), argument) : null;
        if ("update".equals(operation) && table.ordinary().isEmpty()) {
            // An owner whose only stored facts beside its key are member collections: its update writes back the
            // changed members and issues no owner UPDATE (native accepts the same S++, S13).
            if (table.relationships() != null || table.performer() != null || edits == null && !writesBackMembers(table.model()))
                throw unsupported("update with no ordinary fields in " + callee.getFuncName());
            emitMemberWriteBack(java, table.model(), argument);
            return;
        }
        if ("delete".equals(operation) && table.hasQuantum())
            throw unsupported("deletion of a row containing quantum balances on " + callee.getFuncName());
        if ("insert".equals(operation) && callee.isImplicitParticipantCrud() && callee.getScopeItem() != null && !proceeding(callee))
            for (var number : callee.getScopeItem().getBusinessNumbers()) emitNumber(java, table, argument, number);
        if ("delete".equals(operation) && table.hasRevision()) {
            line(java, 2, "if ($work.baseline(" + argument + ") != null) {");
            var check = new StringBuilder();
            emitOptimisticCheck(check, table, argument, key);
            java.append(check.toString().indent(4));
            line(java, 2, "}");
        }
        // Only an actual book edit can replace the ordinary update. Keep the normal path for a plain
        // update (including its revision check), and for a change to both kinds of storage.
        boolean guard = edits != null && table.relationships() == null;
        if (guard) {
            String before = "$ownerBefore" + queryOrdinal++;
            var changed = new ArrayList<String>();
            for (var column : table.keys())
                changed.add("!Objects.equals(" + getter(before, column) + ", " + getter(argument, column) + ")");
            changed.addAll(ordinaryChanged(table, before, argument));
            line(java, 2, "if (!" + edits + " || !($work.resolvedBaseline(" + argument + ") instanceof "
                    + table.model().getName() + " " + before + ") || " + String.join(" || ", changed) + ") {");
        }
        if ("update".equals(operation)) {
            // The locked revision check also compares every ordinary field against the query baseline.
            String current = emitOptimisticCheck(java, table, argument, key);
            if (callee.getScopeItem() != null) for (var version : callee.getScopeItem().getPersistenceVersions()) {
                if (!version.proposed().getObjectType().equals(table.model().getName())) continue;
                var column = table.column(version.proposed().getObjectIdPath());
                if (column == null || !table.ordinary().contains(column))
                    throw unsupported("version outside ordinary columns on " + callee.getFuncName());
                if (version.advanceVersion())
                    line(java, 2, argument + ".set" + upper(column.property()) + "(Math.incrementExact("
                            + getter(current, column) + "));");
            }
        }
        if (table.relationships() != null) {
            if ("insert".equals(operation)) {
                line(java, 2, "if (" + key + " == null) " + argument
                        + ".setSppStorageIdentity(java.util.UUID.randomUUID().toString());");
            } else {
                rejectPersistenceIf(java, 2, key + " == null", "PERSISTENCE_READ_IDENTITY_REQUIRED");
                line(java, 2, mapper + ".deletePerformers(" + key + ");");
            }
        }
        if (table.performer() != null && !"insert".equals(operation))
            throw unsupported("ordinary write of an inline APP performer on " + callee.getFuncName());
        if (table.hasRevision() && !"delete".equals(operation))
            line(java, 2, argument + ".setSppRevision(java.util.UUID.randomUUID().toString());");
        if ("insert".equals(operation)) {
            emitInsertRow(java, 2, table, mapper, argument);
            if (!capturesInsert(table)) line(java, 2, mapper + ".sppInserted(" + key + ");");
            insertedExit(java, 2, table, key);
            if (table.relationships() != null) emitPerformerLinks(java, table, argument, key);
            if (table.hasRevision() && recordInsertRevision) rememberWritten(java, 2, mapper, argument, key);
            // The insert-only form records no baseline and has no unit of work (its signature stays without one): its
            // views keep no baselines either.
            emitMemberInserts(java, 2, table.model(), argument, key, table.hasRevision() && recordInsertRevision ? "$work" : "null");
        } else {
            rejectPersistenceIf(java, 2, mapper + "." + operation + "("
                    + ("delete".equals(operation) ? key : argument) + ") != 1", "PERSISTENCE_NOT_FOUND");
            if ("delete".equals(operation)) {
                line(java, 2, mapper + ".sppDeleted(" + key + ");");
                writtenExit(java, 2, this, table, key);
                line(java, 2, "$work.forgetBaseline(" + argument + ");");
                line(java, 2, "$work.forgetIdentity(" + argument + ");");
            } else {
                line(java, 2, mapper + ".sppWritten(" + key + ");");
                writtenExit(java, 2, this, table, key);
                if (table.relationships() != null) emitPerformerLinks(java, table, argument, key);
                rememberWritten(java, 2, mapper, argument, key);
                if (guard) line(java, 2, "}");
                emitMemberWriteBack(java, table.model(), argument);
            }
        }
    }

    /**
     * The read baseline after a write: the image of the written row, read now or, in a scenario with one source
     * transaction, only if a later write of the participant checks it (SppTxRows.Deferred).
     */
    private static void rememberWritten(StringBuilder java, int depth, String mapper, String argument, String key) {
        line(java, depth, "if ($work.tracksRevisions()) $work.remember(" + argument + ", " + mapper
                + ".sppWrittenBaseline($work.defersWriteBaselines(), " + argument + ".getSppRevision(), " + key + "));");
    }

    private void emitPerformerLinks(StringBuilder java, Table table, String argument, String roleKey) {
        for (var link : table.relationships().links()) {
            String key = getter(argument, link.property() + "." + link.key());
            line(java, 2, "if (" + key + " != null) {");
            String image = "$providerJson.createObjectNode().put(" + quote(link.key()) + ", " + key + ").toString()";
            rejectPersistenceIf(java, 3, table.variable() + ".insertPerformer(" + roleKey + ", "
                    + quote(link.slot()) + ", " + image + ") != 1", "ROLE_RELATIONSHIP_WRITE_FAILED");
            line(java, 2, "}");
        }
    }

    private static Map<String, String> performerFields(SppRoleMapper mapper, SppClass performer) {
        var fields = new LinkedHashMap<String, String>();
        for (var field : mapper.getRole().getSppFieldList()) {
            String name = field.getName();
            var mapping = mapper.getField(name);
            if (mapping instanceof SppRoleField mapped && performer.getField(mapped.getEntityName()) != null) {
                fields.put(name, mapped.getEntityName());
            } else if ((mapper.isMapSame() || mapper.isTakeAll()) && performer.getField(name) != null) {
                fields.put(name, name);
            }
        }
        return fields;
    }

    private void emitRoleHydration(StringBuilder java, SppService service, SppService.RoleHydration step,
                                   String role, String writable) throws CompilationException {
        if (service.isQueryFromPerformers())
            throw unsupported("role query without a local persistence row on " + service.getFuncName());
        String target = step.binding().getTarget();
        String[] parts = target.split("\\.", 2);
        var owner = parts.length == 2 ? domain.getProject().getDomain(parts[0]) : null;
        var provider = owner == null ? null : owner.getMapsOfClass().values().stream()
                .filter(SppService.class::isInstance).map(SppService.class::cast)
                .filter(candidate -> parts[1].equals(candidate.getFuncName())).findFirst().orElse(null);
        var roleType = step.mapper().getRole();
        var performerType = step.performer();
        var nested = roleType.getSppFieldList().stream()
                .filter(field -> field.getType() == performerType && field.getArrayDimension() == 0).toList();
        String diagnostic = "provider hydration " + target + " after lookup " + service.getFuncName();
        if (provider == null || !provider.isImplicitParticipantCrud() || nested.size() > 1
                || step.mapper().getEntities().size() != 1 && nested.isEmpty()
                || roleType.getSppFieldList().stream().anyMatch(field -> step.mapper().hasExpression(field.getName())))
            throw unsupported(diagnostic);
        boolean local = domain.getName().equals(parts[0]);
        if (local && (provider.hasLocalServiceBinding()
                || provider.getServiceBody().getSppLocalVarList().getFirst().getType() != performerType))
            throw unsupported(diagnostic + " with an incompatible local performer type");

        var fields = performerFields(step.mapper(), performerType);
        if (nested.isEmpty() && fields.isEmpty()) throw unsupported(diagnostic + " without mapped fields");
        line(java, 2, "if ($work.isIdentified(" + role + ")) {");
        String performer = "$performer" + queryOrdinal++;
        if (nested.isEmpty()) {
            line(java, 3, "var " + performer + " = new " + identifier(performerType.getName()) + "();");
        } else {
            line(java, 3, "var " + performer + " = " + getter(role, nested.getFirst().getName()) + ";");
            line(java, 3, "if (" + performer + " != null) {");
        }

        var body = new StringBuilder();
        for (var field : fields.entrySet()) {
            var from = roleType.getField(field.getKey());
            var to = performerType.getField(field.getValue());
            if (from.isSnapshotStorageFact() || !nested.isEmpty() && from.isPerformerRelation()) continue;
            emitSimpleRoleFact(body, 2, role, performer, from, to, diagnostic);
        }
        if (local) {
            var lookup = new SppServiceCall();
            lookup.setCallee(provider);
            lookup.addParameter(provider.getServiceBody().getSppLocalVarList().getFirst());
            var invocation = new StringBuilder();
            emitStorageCall(invocation, lookup, writable, performer);
            emitTrace(body, provider, invocation);
        } else {
            emitProviderCall(body, service.getFuncName(), step.binding(), provider,
                    List.of(new SppParameter(performerType, performer)), List.of(performer), writable, List.of());
        }
        var copiedFacts = new StringBuilder();
        for (var field : fields.entrySet()) {
            var to = roleType.getField(field.getKey());
            var from = performerType.getField(field.getValue());
            if (to.isSnapshotStorageFact() || !nested.isEmpty() && to.isPerformerRelation()) continue;
            emitSimpleRoleFact(copiedFacts, 3, performer, role, from, to, diagnostic);
        }
        if (copiedFacts.isEmpty()) {
            line(body, 2, "if (!$work.isIdentified(" + performer + ")) {");
        } else {
            line(body, 2, "if ($work.isIdentified(" + performer + ")) {");
            body.append(copiedFacts);
            line(body, 2, "} else {");
        }
        line(body, 3, "$work.forgetIdentity(" + role + ");");
        line(body, 2, "}");
        java.append(body.toString().indent(nested.isEmpty() ? 4 : 8));
        if (!nested.isEmpty()) line(java, 3, "}");
        line(java, 2, "}");
    }

    private static void emitSimpleRoleFact(StringBuilder java, int depth, String source, String target,
                                           SppField from, SppField to, String diagnostic) throws CompilationException {
        if (from.isQuantum() || to.isQuantum() || from.getArrayDimension() != 0 || to.getArrayDimension() != 0
                || !javaType(from).equals(javaType(to))
                || from.getType().getType() != null && from.getType() != to.getType())
            throw unsupported(diagnostic + " with a converted fact " + from.getName() + " -> " + to.getName());
        line(java, depth, target + ".set" + upper(to.getName()) + "(" + getter(source, from.getName()) + ");");
    }

    private String emitOptimisticCheck(StringBuilder java, Table table, String argument, String key) {
        return emitOptimisticCheck(java, table, argument, key, table.variable(), table.model().getName(),
                table.keys().stream().map(column -> getter(argument, column)).toList());
    }

    private String emitOptimisticCheck(StringBuilder java, Table table, String argument, String key,
                                       String mapper, String type, List<String> keys) {
        String expected = "$expected" + queryOrdinal;
        String current = "$current" + queryOrdinal++;
        line(java, 2, "var " + expected + "Baseline = $work.resolvedBaseline(" + argument + ");");
        line(java, 2, project.basePackage() + ".SppTxRows.rejectGone(" + expected + "Baseline" + (keys.isEmpty() ? "" : ", ")
                + String.join(", ", keys) + ");");
        line(java, 2, "var " + expected + " = (" + type + ") " + expected + "Baseline;");
        String sameKey = IntStream.range(0, keys.size()).mapToObj(index ->
                "Objects.equals(" + getter(expected, table.keys().get(index)) + ", " + keys.get(index) + ")")
                .collect(Collectors.joining(" && "));
        rejectPersistenceIf(java, 2, expected + " == null || !(" + sameKey + ")", "PERSISTENCE_READ_REVISION_REQUIRED");
        line(java, 2, "var " + current + " = " + mapper + ".sppCurrent(" + key + ");");
        rejectPersistenceIf(java, 2, current + " == null", "PERSISTENCE_NOT_FOUND");
        var stale = new ArrayList<String>();
        stale.add("!Objects.equals(" + expected + ".getSppRevision(), " + current + ".getSppRevision())");
        stale.addAll(ordinaryChanged(table, expected, current));
        rejectPersistenceIf(java, 2, String.join(" ||\n        ", stale), "PERSISTENCE_VERSION_CONFLICT");
        return current;
    }

    /** One condition per ordinary column: its value differs between the two images (the optimistic check, member write-back). */
    private List<String> ordinaryChanged(Table table, String left, String right) {
        var changed = new ArrayList<String>();
        for (var column : table.ordinary()) {
            if (snapshotColumn(column)) {
                changed.add("!$providerJson.valueToTree(" + getter(left, column) + ").equals($providerJson.valueToTree("
                        + getter(right, column) + "))");
            } else {
                changed.add("!Objects.equals(" + getter(left, column) + ", " + getter(right, column) + ")");
            }
        }
        return changed;
    }

    private void rejectPersistenceIf(StringBuilder java, int depth, String condition, String code) {
        line(java, depth, "if (" + condition + ") {");
        line(java, depth + 1, "throw BusinessException.executionFailure(" + quote(code) + ");");
        line(java, depth, "}");
    }

    private record PlayerTable(SpringDomainEmitter owner, Table table, RolePlay play) {
        String type() { return owner.pkg + "." + table.model().getName(); }

        String roleKey(Column key) throws CompilationException {
            var matches = play.fields().entrySet().stream().filter(e -> key.property().equals(e.getValue()))
                    .map(Map.Entry::getKey).toList();
            if (matches.size() != 1) throw unsupported("missing or ambiguous key " + key.property() + " on " + play.role());
            return matches.getFirst();
        }
    }

    private PlayerTable playerTable(RolePlay play) {
        var owner = project.providerDomain(play.providerDomain());
        if (owner == null || !play.codeTables().isEmpty()
                || owner.domain != domain && !project.sharesApplication(domain.getName(), play.providerDomain())) return null;
        var table = owner.tables.get(play.providerType());
        return table == null ? null : new PlayerTable(owner, table, play);
    }

    private PlayerTable playedRole(SppClass role) throws CompilationException {
        var plays = domain.getRuleBlock().getRolePlays().stream().filter(p -> p.role().equals(role.getName())).toList();
        if (plays.size() > 1) throw unsupported("ambiguous player for " + role.getName());
        return plays.isEmpty() ? null : playerTable(plays.getFirst());
    }

    private String playerMapper(PlayerTable player) {
        return mapperFor(player.owner(), player.table());
    }

    private String mapperFor(SpringDomainEmitter owner, Table table) {
        if (owner.domain == domain) return table.variable();
        String name = "$mapper_" + owner.domain.getName() + "_" + table.variable();
        localServices.put(name, owner.pkg + "." + table.mapper());
        return name;
    }

    private void emitPlayedCrud(StringBuilder java, SppServiceCall call, String writable, String argument,
                                PlayerTable player) throws CompilationException {
        var service = call.getCallee();
        var table = player.table();
        var play = player.play();
        String mapper = playerMapper(player);
        var keys = new ArrayList<String>();
        for (var key : table.keys())
            keys.add(player.owner().canonicalKey(table, key, getter(argument, player.roleKey(key))));
        String key = String.join(", ", keys);
        if (service.getServiceType() == query) {
            line(java, 2, "var $row = " + writable + " ? " + mapper + ".sppFresh(" + key
                    + ") : " + player.owner().cachedFind(table, mapper, key) + ";");
            if (hasProviderFakes() && player.owner().domain != domain) {
                String target = play.providerDomain() + ".find" + play.providerType();
                line(java, 2, "boolean $overridden = false;");
                line(java, 2, "var $override = $providerOverrides.getIfAvailable();");
                line(java, 2, "if ($override != null) {");
                // The fake gets its own copy (arrays included): $row may be the shared cached object.
                line(java, 3, "var $view = $row == null ? new " + player.type() + "() : " + mapper + ".sppCopy($row);");
                for (int i = 0; i < keys.size(); i++)
                    line(java, 3, "if ($row == null) $view.set" + upper(table.keys().get(i).property()) + "(" + keys.get(i) + ");");
                line(java, 3, "if ($override.invoke(" + quote(domain.getName()) + ", " + quote(target)
                        + ", $work.identities(), true, java.util.List.of(new " + project.basePackage()
                        + ".ProviderOverrides.Argument(" + quote(call.getSppParameterList().getFirst().getParticipantWireName())
                        + ", $view, " + player.type() + ".class)))) { $row = $view; $overridden = true; }");
                line(java, 2, "}");
            }
            line(java, 2, "if ($row != null) {");
            var role = (SppClass) domain.getSppClass(play.role());
            emitPlayerFacts(java, 3, "$row", table.model(), argument, role, play.fields(), player.owner(), key);
            line(java, 3, "$work.identify(" + argument + ");");
            line(java, 2, "} else $work.forgetIdentity(" + argument + ");");
            if (table.hasRevision()) line(java, 2, "$work.remember(" + argument + ", $row);");
            emitMembers(java, role, argument, key);
            return;
        }
        if (!"update".equals(service.getPersistenceOperation()) || !writable.equals("true")
                || table.performer() != null || table.relationships() != null)
            throw unsupported("played role write on " + service.getFuncName());
        var patch = new LinkedHashMap<String, String>();
        play.fields().forEach((role, fact) -> {
            if (table.writablePlayedFact(fact)) patch.put(fact, role);
        });
        if (patch.isEmpty()) throw unsupported("played role update without ordinary facts on " + play.role());
        String current = emitOptimisticCheck(java, table, argument, key, mapper, player.type(), keys);
        // The locked image may be shared with other baselines: patch a copy.
        String row = current + "Patch";
        line(java, 2, "var " + row + " = " + mapper + ".sppCopy(" + current + ");");
        emitPlayerFacts(java, 2, argument, (SppClass) domain.getSppClass(play.role()), row, table.model(), patch,
                player.owner(), null);
        line(java, 2, row + ".setSppRevision(java.util.UUID.randomUUID().toString());");
        rejectPersistenceIf(java, 2, mapper + ".update(" + row + ") != 1", "PERSISTENCE_NOT_FOUND");
        line(java, 2, mapper + ".sppWritten(" + key + ");");
        writtenExit(java, 2, player.owner(), table, key);
        line(java, 2, "$work.remember(" + argument + ", " + row + ");");
    }

    /**
     * Copies played facts between a player row and a role participant. {@code sameDomain}: the role and the player are
     * in one domain, so a model or enum fact names one generated Java class on both sides. A fact of the same Java class
     * that is not an immutable value (a model, an array, a list) is deep copied, never shared: on the read side the
     * source may be the shared cached row, on the write-back side the target is a patch of the locked image.
     * Read side: {@code hydrateCopy(role value, row value)}, as in emitFind; write-back: {@code hydrateCopy(null, value)}.
     * On the read side a cross-domain model, list or enum fact (two classes of one name) is converted by the provider
     * JSON binding into the role's class ({@link #sameNamedModel}), so the role accepts and rejects what native does.
     * Converted facts (enum from String, numeric adapters) keep the bean projection; write-back never crosses domains.
     */
    private void emitPlayerFacts(StringBuilder java, int depth, String source, SppClass from, String target, SppClass to,
                                 Map<String, String> mapping, SpringDomainEmitter provider, String ownerKey) throws CompilationException {
        boolean sameDomain = provider.domain == domain;
        boolean writeBack = ownerKey == null;
        var conversions = new LinkedHashMap<String, String>();
        for (var entry : mapping.entrySet()) {
            var origin = from.getField(entry.getValue());
            var fact = to.getField(entry.getKey());
            if (!writeBack && origin != null && fact != null && origin.memberStorage() != null) {
                // The mapper row has no members. Use the player's storage even when the role renames the collection.
                String view = memberView(provider, origin, ownerKey);
                if (sameDomain) {
                    line(java, depth, target + ".set" + upper(fact.getName()) + "(" + view + ");");
                } else {
                    // The provider row may be cached. Convert the loaded collection through the usual domain binding.
                    String copy = "$player" + upper(fact.getName());
                    line(java, depth, "var " + copy + " = " + source + ".sppShallowCopy();");
                    // An override already supplied the provider facts, including its collection.
                    String load = hasProviderFakes() ? "if (!$overridden) " : "";
                    line(java, depth, load + copy + ".set" + upper(origin.getName()) + "(" + view + ");");
                    line(java, depth, "SppParticipants.copyBoundFact($providerJson, " + copy + ", " + target + ", "
                            + quote(fact.getName()) + ", " + quote(origin.getName()) + ");");
                }
            } else if (origin != null && fact != null && origin.getType().getType() == null && fact.getType().getType() == null
                    && origin.getArrayDimension() == 0 && javaType(origin).equals(javaType(fact))) {
                line(java, depth, target + ".set" + upper(fact.getName()) + "(" + getter(source, origin.getName()) + ");");
            } else if (origin != null && fact != null && sameJavaClass(origin, fact, sameDomain)) {
                String value = getter(source, origin.getName());
                if (origin.getArrayDimension() != 0 || !(origin.getType() instanceof SppEnum))
                    value = "SppParticipants.hydrateCopy(" + (writeBack ? "null" : getter(target, fact.getName())) + ", " + value + ")";
                line(java, depth, target + ".set" + upper(fact.getName()) + "(" + value + ");");
            } else if (!writeBack && origin != null && fact != null && sameNamedModel(origin, fact, sameDomain)) {
                // as native LocalDomainServices.copyFacts and emitProviderCopy, through the provider JSON binding.
                if (fact.getArrayDimension() == 0 && fact.getType() instanceof SppEnum)
                    line(java, depth, target + ".set" + upper(fact.getName()) + "($providerJson.convertValue("
                            + getter(source, origin.getName()) + ", " + pkg + "." + identifier(fact.getType().getName()) + ".class));");
                else line(java, depth, "SppParticipants.copyBoundFact($providerJson, " + source + ", " + target + ", "
                        + quote(fact.getName()) + ", " + quote(origin.getName()) + ");");
            } else conversions.put(entry.getKey(), entry.getValue());
        }
        if (!conversions.isEmpty())
            line(java, depth, "SppParticipants.projectInto(" + source + ", " + target + ", " + fieldMap(conversions) + ");");
    }

    /** A built-in type, or one model/enum class of the role domain, with the same array dimension on both sides. */
    private static boolean sameJavaClass(SppField origin, SppField fact, boolean sameDomain) {
        if (origin.getArrayDimension() != fact.getArrayDimension()
                || origin.getNumericAdapter() != null || fact.getNumericAdapter() != null) return false;
        if (origin.getType().getType() == null && fact.getType().getType() == null)
            return origin.getType().getName().equals(fact.getType().getName());
        return sameDomain && origin.getType() == fact.getType();
    }

    /**
     * A cross-domain model or enum fact read into the role's own type of the same name, with the same array dimension:
     * two Java classes, so it is converted by the provider JSON binding (decided here, at compile time).
     */
    static boolean sameNamedModel(SppField origin, SppField fact, boolean sameDomain) {
        if (sameDomain || origin.getArrayDimension() != fact.getArrayDimension()
                || origin.getNumericAdapter() != null || fact.getNumericAdapter() != null) return false;
        if (origin.getType() instanceof SppEnum && fact.getType() instanceof SppEnum
                || origin.getType() instanceof SppClass from && from.getType() != null
                && fact.getType() instanceof SppClass to && to.getType() != null)
            return origin.getType().getName().equals(fact.getType().getName());
        return false;
    }

    static String fieldMap(Map<String, String> mapping) {
        return mapping.entrySet().stream().map(e -> "java.util.Map.entry(" + quote(e.getKey()) + ", " + quote(e.getValue()) + ")")
                .collect(Collectors.joining(", ", "java.util.Map.ofEntries(", ")"));
    }

    private void emitLocalRoleFind(StringBuilder java, SppServiceCall call, String writable, SppClass role,
                                   String argument) throws CompilationException {
        var callee = call.getCallee();
        var scope = callee.getScopeItem();
        if (callee.getServiceType() != query || scope == null || scope.getRepositoryHydrationRules().size() != 1)
            throw unsupported("CRUD without a local scalar table on " + callee.getFuncName());
        var rule = scope.getRepositoryHydrationRules().getFirst();
        var player = SharedPlayerBinding.player(domain, role);
        var table = tables.get(player.getName());
        var mapping = SharedPlayerBinding.resolve(domain, player, role);
        if (player == role || table == null || table.model() != player || table.keys().size() != 1
                || mapping == null || mapping.projection() != null
                || !rule.appDdlInferred() || !rule.keyRewrites().isEmpty() || rule.keyTargets().size() != 1
                || !player.getName().equals(rule.objectType())
                || !table.key().property().equals(rule.firstKey().getRepositoryObjectIdPath())
                || !table.key().property().equals(rule.firstKey().getObjectIdPath())
                || mapping.fields().entrySet().stream().anyMatch(field -> !field.getKey().equals(field.getValue())))
            throw unsupported("non-scalar or explicitly projected role lookup on " + callee.getFuncName());
        String row = emitFind(java, table, argument, canonicalKey(table, table.key(), getter(argument, table.key())), writable,
                mapping.fields());
        if (table.hasRevision()) line(java, 2, "$work.remember(" + argument + ", " + row + ");");
    }

    private String emitFind(StringBuilder java, Table table, String argument, String key, String writable,
                            Map<String, String> mappedFields) {
        String row = "$row" + queryOrdinal++;
        line(java, 2, "var " + row + " = " + writable + " ? " + table.variable() + ".sppFresh(" + key
                + ") : " + cachedFind(table, table.variable(), key) + ";");
        line(java, 2, "if (" + row + " != null) {");
        if (mappedFields == null) {
            line(java, 3, "SppParticipants.hydrateCopy(" + argument + ", " + row + ");");
        } else {
            mappedFields.forEach((target, source) -> line(java, 3, argument + ".set" + upper(target)
                    + "(SppParticipants.hydrateCopy(" + getter(argument, target) + ", "
                    + getter(row, source) + "));"));
        }
        line(java, 3, "$work.identify(" + argument + ");");
        line(java, 2, "} else {");
        line(java, 3, "$work.forgetIdentity(" + argument + ");");
        line(java, 2, "}");
        emitMembers(java, table.model(), argument, key);
        return row;
    }

    /**
     * The key the members of {@code owner} are stored under, from its row key {@code key}: the key itself, or for an owner
     * whose primary key is a foreign key to a key of several facts (its row key lists them, in key order) their composite
     * object id, the encoding the other targets store and the transfer journal names such a row with; null when a part is
     * missing, so the owner gets no member view.
     */
    private String memberOwnerKey(SppClass owner, String key) {
        var table = tables.get(owner.getName());
        if (table == null || table.keys().size() == 1 || owner.getSppFieldList().stream().allMatch(field -> field.memberStorage() == null))
            return key;
        project.useScalarSettlement();
        return project.basePackage() + ".SppScalarSettlement.compositeKey(" + key + ")";
    }

    private void emitMembers(StringBuilder java, SppClass owner, String argument, String rowKey) {
        String key = memberOwnerKey(owner, rowKey);
        for (var field : owner.getSppFieldList()) {
            if (field.memberStorage() == null) continue;
            line(java, 2, "if (" + key + " != null) " + argument + ".set" + upper(field.getName())
                    + "(" + memberView(this, field, key) + ");");
        }
    }

    private String memberView(SpringDomainEmitter provider, SppField field, String key) {
        var layout = field.memberStorage();
        var member = provider.tables.get(layout.element().getName());
        var binding = provider.domain.boundCollection(field);
        if (binding != null && project.residentBoundCollections(provider.domain)) {
            // Resident: the bound class holds the owner's members in this process; no member or links SQL.
            localServices.put("$books", project.basePackage() + ".SppBooks");
            String book = project.residentBook(lower(typeWords(layout.links().toLowerCase(Locale.ROOT))), layout.links(),
                    provider.pkg + "." + member.model().getName(), provider.residentBook(member, layout, field, binding.descriptor()),
                    provider.residentBeans(member));
            return "$books." + book + ".members(" + key + ")";
        }
        return membersView(provider, field, layout, member, binding, key, "$work");
    }

    /**
     * The member key column of a member table: its key, or, for an owner-scoped table (keyed by its owner column and
     * the member key), the second key column.
     */
    private static Column memberKey(Table member) {
        return member.column(OWNER_PROPERTY) != null ? member.keys().get(1) : member.key();
    }

    /** The stored view of one member collection of the owner whose key is {@code key}: {@code new SppMembers<>(...)}. */
    private String membersView(SpringDomainEmitter provider, SppField field, MemberStorage layout, Table member,
                               com.servpp.lang.models.app.RuleBlock.CollectionBinding binding, String key, String work) {
        String mapper = mapperFor(provider, member);
        String memberType = (provider == this ? "" : provider.pkg + ".") + member.model().getName();
        var links = Stream.concat(provider.tables.values().stream().flatMap(t -> t.model().getSppFieldList().stream())
                .map(SppField::memberStorage), MemberStorage.played(provider.domain).stream()).filter(other -> other != null && other.element() == layout.element())
                .map(other -> quote(other.links())).collect(Collectors.joining(", "));
        // An owner-scoped member row is keyed by its owner column and the member key; the view passes both, encoded.
        boolean scoped = member.column(OWNER_PROPERTY) != null;
        Column memberKey = memberKey(member);
        String keyText = scoped ? "SppMembers.keyOf($id)" : "$id";
        String id = switch (memberKey.type()) {
            case "BIGINT" -> "Long.valueOf(" + keyText + ")";
            case "INTEGER" -> "Integer.valueOf(" + keyText + ")";
            default -> keyText;
        };
        if (scoped) id = "SppMembers.scopeOf($id), " + id;
        String materialize = "java.util.function.UnaryOperator.identity()";
        if (binding != null) {
            project.useBoundMembers();
            materialize = "$items -> { var $bound = spp.lib.CollectionBinding.of(" + quote(binding.descriptor())
                    + ").<" + memberType + ">create(); for (var $item : $items) $bound.insertOrdered($item, "
                    + "$v -> " + getter("$v", layout.order()) + ", " + field.isArrayUnique() + "); return $bound; }";
        }
        // The member-row writes are write exits of the member table's read-cache interception (read-cache interception, part a).
        String evict = rowCached(member) ? " " + readCacheInterception(provider.pkg, member) + ".written(" + getter("$m", member.key()) + ");" : "";
        String insertEvict = !provider.capturesInsert(member) || member.sharedCached() ? evict : "";
        // With an external quantum store the member row's positions are allocated by the store's insert hook, as
        // for every quantum-owning row; the collection itself stays in these tables unless it is
        // resident (above).
        String insert = mapper + ".insert($m)";
        if (!insertEvict.isEmpty()) insert = "{ " + insert + ";" + insertEvict + " }";
        String delete = mapper + ".delete(" + (scoped ? getter("$m", OWNER_PROPERTY) + ", " : "") + getter("$m", memberKey) + ")";
        if (!evict.isEmpty()) delete = "{ " + delete + ";" + evict + " }";
        String placed = scoped ? ", $m -> $m.getSppOwner(), ($m, $o) -> $m.setSppOwner($o)" : "";
        if (memberStore != null) {
            // Built once per store on first use (its lambdas reach the mapper through the store), bound per read.
            String shape = "sppMembers" + typeWords(layout.links().toLowerCase(Locale.ROOT)) + member.model().getName();
            if (memberShapes.add(memberStore + "." + shape)) {
                String type = "SppMembers.Shape<" + memberType + ">";
                var fields = storage.computeIfAbsent(memberStore, unused -> new StringBuilder());
                fields.append('\n');
                line(fields, 1, "private " + type + " " + shape + ";");
                fields.append('\n');
                line(fields, 1, "private " + type + " " + shape + "() {");
                line(fields, 2, "var $shape = " + shape + ";");
                line(fields, 2, "if ($shape == null) " + shape + " = $shape = new SppMembers.Shape<>(" + quote(layout.links())
                        + ", java.util.List.of(" + links + "), $m -> " + getter("$m", memberKey) + ", $m -> "
                        + getter("$m", layout.order()) + ", $id -> " + mapper + ".findById(" + id + "), $m -> " + insert
                        + ", $m -> " + delete + ", " + materialize + ", " + memberImage(member, memberType) + placed + ");");
                line(fields, 2, "return $shape;");
                line(fields, 1, "}");
            }
            return "new SppMembers<" + memberType + ">($jdbc, " + shape + "(), " + key + ", " + work + ")";
        }
        return "new SppMembers<" + memberType + ">($jdbc, " + quote(layout.links())
                + ", " + key + ", java.util.List.of(" + links + "), $m -> " + getter("$m", memberKey)
                + ", $m -> " + getter("$m", layout.order()) + ", $id -> " + mapper + ".findById(" + id + "), "
                + "$m -> " + insert + ", $m -> " + delete + ", "
                + materialize + ", " + memberImage(member, memberType) + ", " + work + placed + ")";
    }

    /**
     * The built-in insert of an owner also stores the members its request supplied inside the owner's stored collections,
     * in the same transaction, through the path of {@code +=} ({@code SppMembers.change}: same order key, same
     * baseline; none is numbered, as {@code number(...)} is only accepted on a {@code +=} service); the owner's collection becomes the stored view, as after a read. A resident bound collection
     * holds its members in this process and has no member SQL: unchanged.
     */
    private void emitMemberInserts(StringBuilder java, int depth, SppClass owner, String argument, String rowKey, String work) {
        if (!insertsMembers(owner)) return;
        String key = memberOwnerKey(owner, rowKey);
        for (var field : owner.getSppFieldList()) {
            var layout = field.memberStorage();
            if (layout == null) continue;
            var member = tables.get(layout.element().getName());
            var binding = domain.boundCollection(field);
            if (member == null || binding != null && project.residentBoundCollections(domain)) continue;
            line(java, depth, "if (" + key + " != null) " + argument + ".set" + upper(field.getName()) + "(SppMembers.insertSupplied("
                    + getter(argument, field.getName()) + ", " + membersView(this, field, layout, member, binding, key, work) + "));");
        }
    }

    private boolean insertsMembers(SppClass owner) {
        return owner.getSppFieldList().stream().anyMatch(field -> field.memberStorage() != null
                && tables.get(field.memberStorage().element().getName()) != null);
    }

    /**
     * The baseline image of a member row: the generated deep copy, independent of the member
     * instance, with the stored revision (an insert stores a missing revision as '0').
     */
    private static String memberImage(Table member, String type) {
        return "$m -> { var $image = (" + type + ") $m.sppCopyInto(null, new java.util.IdentityHashMap<>());"
                + (member.hasRevision() ? " $image.setSppRevision(java.util.Objects.requireNonNullElse($m.getSppRevision(), \"0\"));" : "")
                + " return $image; }";
    }

    /** Stage every loaded resident edit now, including edits in a second collection of the same owner.
     * The book compares its immutable read image with the scenario copy using only ordinary facts.
     * A position ordinal belongs to the placement and cannot change through an ordinary update. */
    private String emitResidentEdits(StringBuilder java, SppClass owner, String argument) {
        if (!project.residentBoundCollections(domain)) return null;
        String edits = null;
        for (var field : owner.getSppFieldList()) {
            var layout = field.memberStorage();
            if (layout == null || domain.boundCollection(field) == null) continue;
            var member = tables.get(layout.element().getName());
            if (member == null) continue;
            if (edits == null) {
                edits = "$bookEdited" + queryOrdinal++;
                line(java, 2, "boolean " + edits + " = false;");
            }
            line(java, 2, edits + " |= SppMembers.writeBackResident(" + getter(argument, field.getName())
                    + ", ($original, $edited) -> {");
            for (var column : member.columns()) {
                if (!column.field().isQuantum()) continue;
                String ordinal = ".getSppQ" + upper(column.property()) + "()";
                rejectPersistenceIf(java, 3, "!Objects.equals($original" + ordinal + ", $edited" + ordinal + ")",
                        "PERSISTENCE_VERSION_CONFLICT");
            }
            var changed = ordinaryChanged(member, "$original", "$edited");
            line(java, 3, "return " + (changed.isEmpty() ? "false" : String.join(" || ", changed)) + ";");
            line(java, 2, "});");
        }
        return edits;
    }

    /** The member table of a stored collection field whose changed members the owner's update writes back, else null. */
    private Table writtenBackMembers(SppField field) {
        var layout = field.memberStorage();
        if (layout == null) return null;
        var member = tables.get(layout.element().getName());
        if (member == null || member.ordinary().isEmpty() || !member.hasRevision()) return null;
        var binding = domain.boundCollection(field);
        return binding != null && project.residentBoundCollections(domain) ? null : member;
    }

    private boolean writesBackMembers(SppClass owner) {
        return owner.getSppFieldList().stream().anyMatch(field -> writtenBackMembers(field) != null);
    }

    /**
     * after the built-in update of {@code owner}'s row, each changed existing member of its
     * stored collections is written (book ch.15: the update saves the complete facts). Per member: the baseline
     * comparison over the ordinary columns (none changed: no statement), the optimistic check of an ordinary update
     * against that baseline, the update of the ordinary columns and revision (quantum columns are never in it), the
     * read-cache write exit by key and the written baseline. Resident collections use the book instead of this SQL path.
     */
    private void emitMemberWriteBack(StringBuilder java, SppClass owner, String argument) throws CompilationException {
        for (var field : owner.getSppFieldList()) {
            var member = writtenBackMembers(field);
            if (member == null) continue;
            String value = "$member" + queryOrdinal++;
            String image = value + "Image";
            String type = member.model().getName();
            String mapper = member.variable();
            // Every key column (an owner-scoped member row is keyed by SPP_OWNER and its key).
            var keys = member.keys().stream().map(column -> getter(value, column)).toList();
            String key = String.join(", ", keys);
            line(java, 2, "SppMembers.writeBack(" + getter(argument, field.getName()) + ", " + value + " -> {");
            // A member without a baseline in this invocation (not read through a collection): the row as stored now.
            line(java, 3, "if ($work.baseline(" + value + ") == null) $work.remember(" + value + ", " + mapper + ".sppCurrent(" + key + "));");
            line(java, 3, "var " + image + " = (" + type + ") $work.resolvedBaseline(" + value + ");");
            line(java, 3, "if (" + image + " != null && !(" + String.join(" || ", ordinaryChanged(member, image, value)) + ")) return false;");
            var check = new StringBuilder();
            emitOptimisticCheck(check, member, value, key, mapper, type, keys);
            java.append(check.toString().indent(2));
            line(java, 3, value + ".setSppRevision(java.util.UUID.randomUUID().toString());");
            rejectPersistenceIf(java, 3, mapper + ".update(" + value + ") != 1", "PERSISTENCE_NOT_FOUND");
            line(java, 3, mapper + ".sppWritten(" + key + ");");
            writtenExit(java, 3, this, member, key);
            rememberWritten(java, 3, mapper, value, key);
            line(java, 3, "return true;");
            line(java, 2, "});");
        }
    }

    /**
     * The construction of a resident book (generated SppBooks): member key and order, unique, deep copy, the reset of
     * its quantum fields (the book keeps no value), the allocation of its positions when it is placed and the
     * read of its quantum values by ordinal when a scenario reads it (as a database read does).
     */
    private String residentBook(Table member, MemberStorage layout, SppField field, String descriptor) {
        String type = pkg + "." + member.model().getName();
        var quantum = member.columns().stream().filter(column -> column.field().isQuantum()).toList();
        var strip = new StringBuilder();
        var open = new StringBuilder();
        // A position is identified as on the database path: by the array instance and the member key of the row.
        boolean scoped = member.column(OWNER_PROPERTY) != null;
        String identity = scoped
                ? project.basePackage() + ".SppScalarSettlement.compositeKey(" + getter("m", member.column(OWNER_PROPERTY).property())
                        + ", " + getter("m", memberKey(member).property()) + ")"
                : getter("m", memberKey(member).property());
        for (var column : quantum) {
            String property = upper(column.property());
            strip.append(" m.set").append(property).append("(d.get").append(property).append("());");
            String ordinal = "SppQ" + property; // as ordinals(table) named it for the member table
            open.append(" m.set").append(ordinal).append("(SppMembers.open(")
                    .append(quote(member.model().getName() + "." + column.property())).append(", ")
                    .append(identity).append(", m.get").append(ordinal).append("()));");
        }
        boolean hydrate = !quantum.isEmpty() && project.quantumReadEntry(domain) != null;
        return "new SppMembers.Book<>(books, " + quote(layout.links()) + ", " + quote(descriptor) + ", " + type + ".class, "
                + "m -> " + getter("m", memberKey(member).property()) + ", m -> " + getter("m", layout.order()) + ", "
                + field.isArrayUnique() + ", m -> SppParticipants.hydrateCopy(null, m), "
                + (quantum.isEmpty() ? "m -> { }" : "m -> { var d = new " + type + "();" + strip + " }") + ", "
                + (quantum.isEmpty() ? "m -> { }" : "m -> {" + open + " }") + ", "
                + (hydrate ? "m -> " + member.variable() + ".sppQuantum(m)" : "m -> m") + ", "
                + (scoped ? "(m, o) -> m.set" + upper(member.column(OWNER_PROPERTY).property()) + "(o)" : "null") + ")";
    }

    /**
     * Whether the rows of {@code table} are members of a resident book: an array of this domain holding them is
     * bound to a collection class. Their positions are then located from the member itself, which carries its
     * ordinals, never from a row of the table.
     */
    private boolean residentMember(Table table) {
        if (!project.residentBoundCollections(domain)) return false;
        return Stream.concat(tables.values().stream().flatMap(owner -> owner.model().getSppFieldList().stream())
                        .map(SppField::memberStorage), MemberStorage.played(domain).stream())
                .anyMatch(layout -> layout != null && layout.element() == table.model()
                        && domain.boundCollection(layout.array()) != null);
    }

    private Map<String, String> residentBeans(Table member) {
        boolean hydrate = member.hasQuantum() && project.quantumReadEntry(domain) != null;
        return hydrate ? Map.of(member.variable(), pkg + "." + member.mapper()) : Map.of();
    }

    private record Endpoint(Table table, Column column, SppParameter argument, List<String> keyProperties, String balanceProperty,
                            String mapper, String modelType, SpringDomainEmitter owner, String receiver) {
        String key() {
            return keyProperties.stream().map(property -> getter(receiver, property)).collect(Collectors.joining(", "));
        }

        String rowIdentity() {
            return keyProperties.size() > 1
                    ? owner.project.basePackage() + ".SppScalarSettlement.compositeKey(" + key() + ")"
                    : key();
        }

        String attribute() { return table.model().getName() + "." + column.property(); }
    }

    private Endpoint endpoint(SppServiceCall call, Reference reference) throws CompilationException {
        var formals = call.getCallee().getServiceBody().getSppLocalVarList();
        String[] path = reference.getValue().split("\\.");
        if (path.length == 2) {
            for (int index = 0; index < formals.size(); index++) {
                if (!formals.get(index).getName().equals(path[0])) continue;
                var argument = call.getSppParameterList().get(index);
                if (!(argument.getType() instanceof SppClass type) || argument.getArrayDimension() != 0) break;
                var table = tables.get(type.getName());
                String balanceProperty = path[1];
                if (table == null) {
                    var played = playedRole(type);
                    if (played != null) {
                        table = played.table();
                        var column = table.column(played.play().fields().get(balanceProperty));
                        if (table.keys().isEmpty() || column == null || !quantumColumn(column)) break;
                        var keys = new ArrayList<String>();
                        for (var key : table.keys()) keys.add(played.roleKey(key));
                        return new Endpoint(table, column, argument, keys, balanceProperty,
                                playerMapper(played), played.type(), played.owner(), variable(argument.getName()));
                    }
                    var player = SharedPlayerBinding.player(domain, type);
                    table = tables.get(player.getName());
                    if (table == null || table.model() != player || table.keys().isEmpty()) break;
                    var binding = SharedPlayerBinding.resolve(domain, player, type);
                    if (binding == null || binding.projection() != null) break;
                    String playerBalance = binding.fields().get(balanceProperty);
                    var keys = new ArrayList<String>();
                    for (var key : table.keys()) {
                        var mapped = binding.fields().entrySet().stream()
                                .filter(e -> e.getValue().equals(key.property())).map(Map.Entry::getKey).toList();
                        if (mapped.size() != 1) break;
                        keys.add(mapped.getFirst());
                    }
                    var column = playerBalance == null ? null : table.column(playerBalance);
                    if (keys.size() == table.keys().size() && column != null && quantumColumn(column))
                        return new Endpoint(table, column, argument, keys, balanceProperty,
                                table.variable(), table.model().getName(), this, variable(argument.getName()));
                    break;
                }
                var column = table.column(balanceProperty);
                if (!table.keys().isEmpty() && column != null && quantumColumn(column))
                    return new Endpoint(table, column, argument, table.keys().stream().map(Column::property).toList(), balanceProperty,
                            table.variable(), table.model().getName(), this, variable(argument.getName()));
            }
        }
        throw unsupported("quantum endpoint without a fixed-scale decimal column at " + reference.getValue());
    }

    private static boolean quantumColumn(Column column) {
        return column.field().isQuantum() && (column.type().startsWith("DECIMAL(")
                || Set.of("INTEGER", "BIGINT").contains(column.type()));
    }

    private static QuantumTransferStatement transferStatement(SppService service) throws CompilationException {
        var body = service.getDeclaredJavaStatements();
        if (body == null || body.size() != 1 || !(body.getFirst() instanceof QuantumTransferStatement transfer))
            throw unsupported("quantum update other than a single two-leg transfer in " + service.getFuncName());
        return transfer;
    }

    /**
     * The statements a unit plan runs, as the scalar settlement lowers them: transfers, if/else and blocks, and a
     * trailing each over a collection participant. Picks, locals, assignments and quantum constraints need stored rows
     * or member storage: such an update has no unit dispatch on this target.
     */
    private boolean unitPlanStatements(SppService service, List<? extends IJavaStatement> statements, boolean looped,
                                       boolean top) {
        for (int index = 0; index < statements.size(); index++) {
            var statement = statements.get(index);
            if (statement instanceof QuantumTransferStatement) continue;
            if (statement instanceof CalculationRule rule) {
                if (!unitPlanStatements(service, rule.getWhenTrue(), looped, false)
                        || !unitPlanStatements(service, rule.getWhenFalse(), looped, false)) return false;
            } else if (statement instanceof CalculationControl block && block.kind == CalculationControl.Kind.BLOCK
                    && block.appendTarget == null) {
                if (!unitPlanStatements(service, block.body, looped, false)) return false;
            } else if (statement instanceof CalculationControl loop && loop.kind == CalculationControl.Kind.EACH && !looped
                    && index == statements.size() - 1 && top
                    && loop.condition instanceof Reference reference
                    && SpringTestEmitter.unitCollection(service, reference.getValue())
                    && tables.get(loop.local.getType().getName()) instanceof Table table && !table.keys().isEmpty()
                    && table.model() == loop.local.getType() && !memberLoop(service, loop)) {
                if (!unitPlanStatements(service, loop.body, true, false)) return false;
            } else return false;
        }
        return true;
    }

    /** Atomic tests observe the proposed transfer before settlement, without requiring stored rows. */
    private void emitUnitTransfer(StringBuilder java, SppService provider) throws CompilationException {
        var parameters = provider.getServiceBody().getSppLocalVarList();
        var call = new SppServiceCall();
        call.setCallee(provider);
        parameters.forEach(call::addParameter);
        if (!singleTransfer(provider)) {
            emitUnitPlan(java, provider, call);
            return;
        }
        var transfer = transferStatement(provider);
        var from = endpoint(call, transfer.source());
        var to = endpoint(call, transfer.destination());
        var positions = new TreeMap<String, SpringTestEmitter.UnitPosition>(String.CASE_INSENSITIVE_ORDER);
        positions.put(transfer.source().getValue(), new SpringTestEmitter.UnitPosition(from.attribute(), from.keyProperties()));
        positions.put(transfer.destination().getValue(), new SpringTestEmitter.UnitPosition(to.attribute(), to.keyProperties()));
        unitPlans.put(provider.getFuncName(), positions);
        String amount = new SpringExpressions(provider, Map.of()).decimal(transfer.amount());
        line(java, 1, "record Move(String from, String fromKey, String to, String toKey, BigDecimal amount) { }");
        line(java, 1, "static Move " + identifier(provider.getFuncName()) + "(" + signature(parameters) + ") {");
        line(java, 2, "BigDecimal amount = " + amount + ";");
        line(java, 2, "if (amount.signum() < 0) throw new " + project.basePackage()
                + ".BusinessException(\"QUANTUM_TRANSFER_INVALID_AMOUNT\");");
        emitUnitChecks(java, provider, positions, 2);
        line(java, 2, "return new Move(" + quote(from.attribute()) + ", String.valueOf(" + from.rowIdentity() + "), "
                + quote(to.attribute()) + ", String.valueOf(" + to.rowIdentity() + "), amount);");
        line(java, 1, "}");
        emitUnitNet(java);
    }

    /**
     * The unit plan of a quantum update other than one transfer: runs the body on the given participants and lists the
     * legs it moves, in order. A negative amount rejects the update (a missing one is zero), as on native. Native
     * journals one net movement per position, every position of the update's legs once any leg moves (an untaken
     * branch's at zero): {@code moved} checks an expected transfer against those net movements, and {@code net} gives
     * the movement of one participant balance.
     */
    private void emitUnitPlan(StringBuilder java, SppService provider, SppServiceCall call) throws CompilationException {
        var parameters = provider.getServiceBody().getSppLocalVarList();
        var expressions = new SpringExpressions(provider, Map.of());
        var attributes = new TreeMap<String, SpringTestEmitter.UnitPosition>(String.CASE_INSENSITIVE_ORDER);
        var registered = new LinkedHashMap<String, String>();
        var stages = new StringBuilder();
        emitUnitStages(stages, 2, call, provider.getDeclaredJavaStatements(), expressions, new HashMap<>(), attributes,
                registered);
        line(java, 1, "record Move(String from, String fromKey, String to, String toKey, BigDecimal amount) { }");
        line(java, 1, "static java.util.List<Move> " + identifier(provider.getFuncName()) + "(" + signature(parameters) + ") {");
        line(java, 2, "var $moves = new java.util.ArrayList<Move>();");
        java.append(stages);
        if (!registered.isEmpty()) {
            line(java, 2, "if (!$moves.isEmpty()) {");
            emitUnitChecks(java, provider, attributes, 3);
            for (var position : registered.values()) line(java, 3, position);
            line(java, 2, "}");
        }
        line(java, 2, "return $moves;");
        line(java, 1, "}");
        line(java, 1, "static boolean moved(java.util.List<Move> moves, String from, String fromKey, String to, String toKey,"
                + " BigDecimal amount) {");
        line(java, 2, "var debit = position(moves, from, fromKey);");
        line(java, 2, "var credit = position(moves, to, toKey);");
        line(java, 2, "return debit != null && credit != null && debit.compareTo(amount.negate()) == 0"
                + " && credit.compareTo(amount) == 0;");
        line(java, 1, "}");
        emitUnitNet(java);
        unitPlans.put(provider.getFuncName(), attributes);
    }

    /** A unit command starts with an empty store. Check each participant once, before any test assertion. */
    private void emitUnitChecks(StringBuilder java, SppService service, Map<String, SpringTestEmitter.UnitPosition> positions,
                                int depth) throws CompilationException {
        line(java, depth, "var $owners = new java.util.HashSet<java.util.List<String>>();");
        for (var entry : positions.entrySet()) {
            String path = entry.getKey();
            int dot = path.lastIndexOf('.');
            String participant = path.substring(0, dot);
            String property = path.substring(dot + 1);
            String[] parts = participant.split("\\.");
            String receiver = variable(parts[0]);
            boolean collection = SpringTestEmitter.unitCollection(service, participant);
            if (collection) {
                if (parts.length == 2) receiver = getter(receiver, parts[1]);
                line(java, depth, "for (var $member : SppCollections.iterable(" + receiver + ")) {");
                receiver = "$member";
            }
            var position = entry.getValue();
            String target = receiver;
            String keys = position.keys().stream().map(key -> getter(target, key)).collect(Collectors.joining(", "));
            if (position.keys().size() > 1)
                keys = project.basePackage() + ".SppScalarSettlement.compositeKey(" + keys + ")";
            line(java, depth + (collection ? 1 : 0), "checkOpening($owners, " + quote(position.attribute())
                    + ", String.valueOf(" + keys + "), " + getter(receiver, property) + ");");
            if (collection) line(java, depth, "}");
        }
    }

    private static void emitUnitNet(StringBuilder java) {
        line(java, 1, "private static void checkOpening(java.util.Set<java.util.List<String>> owners, String attribute,"
                + " String key, Object given) {");
        line(java, 2, "if (!owners.add(java.util.List.of(attribute, key)))");
        line(java, 3, "throw new AssertionError(\"ambiguous unit balance \" + attribute + \"[\" + key + \"]\");");
        line(java, 2, "if (given != null && new BigDecimal(given.toString()).signum() != 0)");
        line(java, 3, "throw new AssertionError(\"quantum conservation violated at \" + attribute + \"[\" + key + \"]: opening value \" + given);");
        line(java, 1, "}");
        line(java, 1, "static BigDecimal net(java.util.List<Move> moves, String attribute, String key) {");
        line(java, 2, "if (moves == null || moves.isEmpty()) return BigDecimal.ZERO;");
        line(java, 2, "var net = position(moves, attribute, key);");
        line(java, 2, "if (net == null || key == null || key.isBlank() || key.equals(\"null\"))");
        line(java, 3, "throw new AssertionError(\"Cannot determine unit balance ownership for \" + attribute + \"[\" + key + \"]\");");
        line(java, 2, "return net;");
        line(java, 1, "}");
        line(java, 1, "private static BigDecimal position(java.util.List<Move> moves, String attribute, String key) {");
        line(java, 2, "BigDecimal net = null;");
        line(java, 2, "for (var move : moves) {");
        line(java, 3, "if (move.to().equals(attribute) && move.toKey().equals(key))");
        line(java, 4, "net = (net == null ? BigDecimal.ZERO : net).add(move.amount());");
        line(java, 3, "if (move.from().equals(attribute) && move.fromKey().equals(key))");
        line(java, 4, "net = (net == null ? BigDecimal.ZERO : net).subtract(move.amount());");
        line(java, 2, "}");
        line(java, 2, "return net;");
        line(java, 1, "}");
    }

    /** Register the positions of untaken legs only when the update issued a command. */
    private void emitUnitStages(StringBuilder java, int depth, SppServiceCall call, List<? extends IJavaStatement> statements,
                                SpringExpressions expressions, Map<String, PickedMember> picks,
                                Map<String, SpringTestEmitter.UnitPosition> attributes, Map<String, String> registered)
            throws CompilationException {
        var provider = call.getCallee();
        for (var statement : statements) {
            if (statement instanceof QuantumTransferStatement transfer) {
                var source = scalarPosition(call, transfer.source(), new HashMap<>(), picks);
                var destination = scalarPosition(call, transfer.destination(), new HashMap<>(), picks);
                if (source.scale() != destination.scale())
                    throw unsupported("multi-leg transfer across different balance scales in " + provider.getFuncName());
                var from = source.endpoint();
                var to = destination.endpoint();
                String legs = quote(from.attribute()) + ", String.valueOf(" + from.rowIdentity() + "), "
                        + quote(to.attribute()) + ", String.valueOf(" + to.rowIdentity() + "), ";
                line(java, depth, "{");
                line(java, depth + 1, "BigDecimal $amount = " + expressions.decimal(transfer.amount()) + ";");
                line(java, depth + 1, "if ($amount.signum() < 0) throw new " + project.basePackage()
                        + ".BusinessException(\"QUANTUM_TRANSFER_INVALID_AMOUNT\");");
                line(java, depth + 1, "$moves.add(new Move(" + legs + "$amount));");
                line(java, depth, "}");
                for (var side : List.of(Map.entry(transfer.source(), from), Map.entry(transfer.destination(), to))) {
                    String path = side.getKey().getValue();
                    var endpoint = side.getValue();
                    attributes.put(path, new SpringTestEmitter.UnitPosition(endpoint.attribute(), endpoint.keyProperties()));
                }
                registered.putIfAbsent(legs, "$moves.add(new Move(" + legs + "BigDecimal.ZERO));");
            } else if (statement instanceof CalculationRule rule) {
                line(java, depth, "if (" + expressions.condition(rule.getCondition()) + ") {");
                emitUnitStages(java, depth + 1, call, rule.getWhenTrue(), expressions, picks, attributes, registered);
                if (!rule.getWhenFalse().isEmpty()) {
                    line(java, depth, "} else {");
                    emitUnitStages(java, depth + 1, call, rule.getWhenFalse(), expressions, picks, attributes, registered);
                }
                line(java, depth, "}");
            } else if (statement instanceof CalculationControl block && block.kind == CalculationControl.Kind.BLOCK) {
                emitUnitStages(java, depth, call, block.body, expressions, picks, attributes, registered);
            } else if (statement instanceof CalculationControl loop && loop.kind == CalculationControl.Kind.EACH
                    && loop.condition instanceof Reference reference) {
                String path = reference.getValue();
                var argument = provider.getLocalVar(path.split("\\.")[0]);
                String receiver = "$local_" + plainName(loop.local.getName());
                var members = new LinkedHashMap<>(picks);
                members.put(loop.local.getName(), settlementMember(provider, loop.local, argument, receiver));
                line(java, depth, "for (var " + receiver + " : SppCollections.iterable(" + expressions.value(loop.condition) + ")) {");
                var loopLegs = new LinkedHashMap<String, String>();
                var loopPositions = new LinkedHashMap<String, SpringTestEmitter.UnitPosition>();
                emitUnitStages(java, depth + 1, call, loop.body, expressions, members, loopPositions, loopLegs);
                loopPositions.forEach((name, position) -> attributes.put(name.startsWith(loop.local.getName() + ".")
                        ? path + name.substring(name.indexOf('.')) : name, position));
                line(java, depth, "}");
                String loopCode = "for (var " + receiver + " : SppCollections.iterable(" + expressions.value(loop.condition)
                        + ")) { " + String.join(" ", loopLegs.values()) + " }";
                registered.put(path, loopCode);
            } else {
                throw unsupported("unit plan statement " + statement.getClass().getSimpleName() + " in " + provider.getFuncName());
            }
        }
    }

    private void emitTransferProvider(StringBuilder java, SppService provider) throws CompilationException {
        var parameters = provider.getServiceBody().getSppLocalVarList();
        var call = new SppServiceCall();
        call.setCallee(provider);
        for (var parameter : parameters) call.addParameter(parameter);
        var body = new StringBuilder();
        var bounds = List.of(new TransferBounds("$sourceMinimum", "$sourceMaximum"),
                new TransferBounds("$destinationMinimum", "$destinationMaximum"));
        var collection = collectionTransfer(provider);
        if (collection == null) emitTransfer(body, call, bounds);
        else emitCollectionTransfer(body, provider, collection, bounds);
        java.append('\n');
        line(java, 1, "@Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)");
        line(java, 1, "public void " + identifier(provider.getFuncName()) + "(" + signature(parameters)
                + ", BigDecimal $sourceMinimum, BigDecimal $sourceMaximum, "
                + "BigDecimal $destinationMinimum, BigDecimal $destinationMaximum) {");
        emitTrace(java, provider, body);
        line(java, 1, "}");
    }

    private record CollectionTransfer(SppParameter argument, CalculationControl loop,
                                      QuantumTransferStatement transfer, String source, String destination) { }

    private static CollectionTransfer collectionTransfer(SppService provider) throws CompilationException {
        var formals = provider.getServiceBody().getSppLocalVarList();
        if (formals.stream().noneMatch(formal -> formal.getArrayDimension() != 0)) return null;
        var body = provider.getDeclaredJavaStatements();
        if (body == null || body.size() != 1 || !(body.getFirst() instanceof CalculationControl loop)
                || loop.kind != CalculationControl.Kind.EACH || !(loop.condition instanceof Reference collection)
                || formals.stream().filter(formal -> formal.getArrayDimension() != 0).count() != 1)
            throw unsupported("collection quantum update outside a single row-member loop in " + provider.getFuncName());
        var argument = formals.stream().filter(formal -> formal.getArrayDimension() == 1
                && formal.getName().equals(collection.getValue()) && formal.getType() == loop.local.getType())
                .findFirst().orElseThrow(() -> unsupported("collection quantum update without a direct member collection in "
                        + provider.getFuncName()));
        var transfers = new ArrayList<QuantumTransferStatement>();
        collectCollectionTransfers(loop.body, transfers, provider);
        if (transfers.size() != 1)
            throw unsupported("collection quantum update without one transfer statement in " + provider.getFuncName());
        var transfer = transfers.getFirst();
        String prefix = loop.local.getName() + ".";
        String source = transfer.source().getValue();
        String destination = transfer.destination().getValue();
        if (!source.startsWith(prefix) || !destination.startsWith(prefix))
            throw unsupported("collection quantum transfer across different members in " + provider.getFuncName());
        return new CollectionTransfer(argument, loop, transfer, source.substring(prefix.length()),
                destination.substring(prefix.length()));
    }

    private static void collectCollectionTransfers(List<IJavaStatement> statements, List<QuantumTransferStatement> transfers,
                                                   SppService provider) throws CompilationException {
        for (var statement : statements) {
            if (statement instanceof QuantumTransferStatement transfer) {
                transfers.add(transfer);
            } else if (statement instanceof CalculationRule rule) {
                collectCollectionTransfers(rule.getWhenTrue(), transfers, provider);
                collectCollectionTransfers(rule.getWhenFalse(), transfers, provider);
            } else if (statement instanceof CalculationControl control
                    && (control.kind == CalculationControl.Kind.BLOCK && control.appendTarget == null
                    || control.kind == CalculationControl.Kind.EACH && control.local.getType() == control.condition.getReturnType())) {
                collectCollectionTransfers(control.body, transfers, provider);
            } else {
                String kind = statement instanceof CalculationControl control ? control.kind.name()
                        : statement.getClass().getSimpleName();
                throw unsupported("collection quantum statement " + kind
                        + " in " + provider.getFuncName());
            }
        }
    }

    private void emitCollectionTransfer(StringBuilder java, SppService provider, CollectionTransfer plan,
                                        List<TransferBounds> bounds) throws CompilationException {
        var table = tables.get(plan.argument().getType().getName());
        var source = table == null ? null : table.column(plan.source());
        var destination = table == null ? null : table.column(plan.destination());
        if (source == null || destination == null || source == destination || table.keys().size() != 1
                || !"String".equals(javaType(table.key().field())) || !quantumColumn(source)
                || !quantumColumn(destination) || !"INTEGER".equals(source.type()) || !"INTEGER".equals(destination.type()))
            throw unsupported("collection quantum transfer without two integer balances on a single string-keyed table in "
                    + provider.getFuncName());
        String members = variable(plan.argument().getName());
        String member = "$local_" + plainName(plan.loop().local.getName());
        String key = getter(member, table.key());
        var expressions = SpringExpressions.collectionSettlement(provider);
        project.useCollectionSettlement();
        line(java, 2, "var $settlement = new " + project.basePackage() + ".SppCollectionSettlement<>("
                + (mergeQuantum(table) ? "" : "$jdbc, ")
                + table.variable() + "::sppFresh, " + table.model().getName() + "::get" + upper(plan.source())
                + ", " + table.model().getName() + "::get" + upper(plan.destination()) + ");");
        line(java, 2, "if (" + members + " == null) throw BusinessException.executionFailure("
                + quote("QUANTUM_COLLECTION_REQUIRED") + ");");
        line(java, 2, "for (var " + member + " : " + members + ") {");
        line(java, 3, "if (" + member + " == null) throw BusinessException.executionFailure("
                + quote("QUANTUM_PARTICIPANT_REQUIRED") + ");");
        line(java, 3, "$settlement.include(" + key + ");");
        line(java, 2, "}");
        line(java, 2, "$settlement.lock();");
        if (hasProviderFakes()) {
            line(java, 2, "var $override = $providerOverrides.getIfAvailable();");
            line(java, 2, "var $legs = $override == null ? null : $override.transfers("
                    + quote(domain.getName() + "." + provider.getFuncName()) + ");");
            line(java, 2, "if ($legs != null) {");
            line(java, 3, "for (var $leg : $legs) {");
            line(java, 4, "int $index = $leg.member(" + quote(plan.argument().getParticipantWireName()) + ", "
                    + quote(plan.source()) + ", " + quote(plan.destination()) + ");");
            line(java, 4, "var " + member + " = " + members + ".get($index);");
            line(java, 4, "$settlement.stage(" + key + ", $leg.amount());");
            line(java, 3, "}");
            line(java, 2, "} else {");
        }
        int depth = hasProviderFakes() ? 3 : 2;
        line(java, depth, "for (var " + member + " : " + members + ") {");
        emitCollectionStages(java, depth + 1, plan.loop().body, expressions, key);
        line(java, depth, "}");
        if (hasProviderFakes()) line(java, 2, "}");
        String apply;
        if (mergeQuantum(table)) {
            apply = "(id, amount) -> { " + table.variable() + ".sppMove(id, " + balanceKey(source)
                    + ", amount.negate()); " + table.variable() + ".sppMove(id, " + balanceKey(destination) + ", amount); }";
        } else {
            apply = quote("UPDATE " + table.name() + " SET " + source.name() + " = ?, " + destination.name() + " = ? WHERE "
                    + table.key().name() + " = ?"
                    + collectionGuard("CAST(" + source.name() + " AS BIGINT) - ?")
                    + collectionGuard("CAST(" + destination.name() + " AS BIGINT) + ?"));
        }
        line(java, 2, "$settlement.apply(" + apply + ", " + bounds.getFirst().minimum() + ", "
                + bounds.getFirst().maximum() + ", " + bounds.getLast().minimum() + ", " + bounds.getLast().maximum() + ", "
                + quote(domain.getName() + "." + table.model().getName() + "." + plan.source()) + ", "
                + quote(domain.getName() + "." + table.model().getName() + "." + plan.destination()) + ");");
        transferSources.add(table);
        project.useTransferJournal();
        line(java, 2, "$settlement.journal((id, amount) -> " + table.variable() + ".recordTransfer("
                + quote(table.model().getName() + "." + plan.source()) + ", id, "
                + quote(table.model().getName() + "." + plan.destination()) + ", id, amount));");
        line(java, 2, "for (var " + member + " : " + members + ") {");
        if (!mergeQuantum(table)) {
            line(java, 3, table.variable() + ".sppMoved(1, " + key + ", " + quote(source.name()) + ", $settlement.amount(" + key + ").negate());");
            line(java, 3, table.variable() + ".sppMoved(1, " + key + ", " + quote(destination.name()) + ", $settlement.amount(" + key + "));");
        }
        line(java, 3, "var $row = $settlement.result(" + key + ");");
        line(java, 3, member + ".set" + upper(plan.source()) + "($row.source());");
        line(java, 3, member + ".set" + upper(plan.destination()) + "($row.destination());");
        line(java, 2, "}");
    }

    private static String collectionGuard(String balance) {
        return " AND (CAST(? AS DECIMAL(38,12)) IS NULL OR " + balance + " >= ?)"
                + " AND (CAST(? AS DECIMAL(38,12)) IS NULL OR " + balance + " <= ?)";
    }

    private void emitCollectionStages(StringBuilder java, int depth, List<IJavaStatement> statements,
                                      SpringExpressions expressions, String key) throws CompilationException {
        for (var statement : statements) {
            if (statement instanceof QuantumTransferStatement transfer) {
                line(java, depth, "$settlement.stage(" + key + ", " + expressions.decimal(transfer.amount()) + ");");
            } else if (statement instanceof CalculationRule rule) {
                line(java, depth, "if (" + expressions.condition(rule.getCondition()) + ") {");
                emitCollectionStages(java, depth + 1, rule.getWhenTrue(), expressions, key);
                if (!rule.getWhenFalse().isEmpty()) {
                    line(java, depth, "} else {");
                    emitCollectionStages(java, depth + 1, rule.getWhenFalse(), expressions, key);
                }
                line(java, depth, "}");
            } else if (statement instanceof CalculationControl control) {
                String header = control.kind == CalculationControl.Kind.BLOCK ? "{" :
                        "for (var $local_" + plainName(control.local.getName()) + " : SppCollections.iterable("
                                + expressions.value(control.condition) + ")) {";
                line(java, depth, header);
                emitCollectionStages(java, depth + 1, control.body, expressions, key);
                line(java, depth, "}");
            }
        }
    }

    private void hostSettlement(StringBuilder transfer, SppService service) {
        var group = domain.getRuleBlock().getPushGroups().stream()
                .filter(g -> g.services().contains(service.getFuncName())).findFirst();
        if (group.isPresent() && project.hostedSettlementEntry(domain) != null) {
            transfer.insert(0, "        " + project.basePackage() + "." + project.hostedSettlementEntry(domain)
                    + "(" + quote(group.get().name()) + ", () -> {\n");
            line(transfer, 2, "});");
        }
    }

    private void emitScenarioTransfer(StringBuilder java, SppScenario scenario, SppServiceCall call)
            throws CompilationException {
        var transfer = new StringBuilder();
        emitTransfer(transfer, scenario, call);
        var participants = new ArrayList<SppParameter>();
        for (var participant : scenario.getServiceBody().getSppLocalVarList())
            if (uses(transfer.toString(), variable(participant.getName()))) participants.add(participant);
        hostSettlement(transfer, call.getCallee());
        String owner = upper(scenario.getFuncName()) + "Settlement";
        String method = identifier(call.getCallee().getFuncName());
        var methods = settlements.computeIfAbsent(owner, unused -> new StringBuilder());
        if (uses(methods.toString(), method)) {
            // Another call site may have different bounds even when it uses the same source service.
            java.append(transfer);
            return;
        }
        methods.append('\n');
        line(methods, 1, "/** " + description(method) + ". */");
        String parameters = signature(participants);
        String arguments = arguments(participants);
        if (transfer.indexOf("$work.") >= 0) {
            // Lock functions with an external quantum store reuse the rows the scenario read.
            parameters += (parameters.isEmpty() ? "" : ", ") + project.basePackage() + ".UnitOfWork $work";
            arguments += (arguments.isEmpty() ? "" : ", ") + "$work";
        }
        line(methods, 1, "void " + method + "(" + parameters + ") {");
        methods.append(transfer);
        line(methods, 1, "}");
        line(java, 2, "$" + lower(owner) + "." + method + "(" + arguments + ");");
    }

    private void emitTransfer(StringBuilder java, SppScenario scenario, SppServiceCall call) throws CompilationException {
        var statements = call.getCallee().getDeclaredJavaStatements();
        if (statements != null && statements.size() == 1 && statements.getFirst() instanceof QuantumTransferStatement
                && !project.externalQuantumStore(domain)) {
            emitTransfer(java, call, transferBounds(scenario, call, call.getCallee()));
            return;
        }
        if (statements != null && statements.isEmpty() && !call.getCallee().scheduleInvocations.isEmpty()) return;
        if (statements == null || statements.isEmpty())
            throw unsupported("non-scalar multi-leg quantum update in " + call.getCallee().getFuncName());
        if (statements.size() == 1 && statements.getFirst() instanceof CalculationControl loop
                && loop.kind == CalculationControl.Kind.EACH && !memberLoop(call.getCallee(), loop)) {
            emitLoopSettlement(java, scenario, call, loop);
            return;
        }
        emitScalarSettlement(java, scenario, call, statements);
    }

    private record ScalarPosition(String variable, Endpoint endpoint, int scale) { }
    private record PickedMember(Table table, SppParameter collection, String receiver) { }

    private void emitLoopSettlement(StringBuilder java, SppScenario scenario, SppServiceCall call,
                                    CalculationControl loop) throws CompilationException {
        var atomic = call.getCallee();
        var aliases = new LinkedHashMap<String, String>();
        var collections = new LinkedHashMap<String, SppParameter>();
        var formals = atomic.getServiceBody().getSppLocalVarList();
        line(java, 2, "{");
        for (int index = 0; index < formals.size(); index++) {
            var formal = formals.get(index);
            var actual = call.getSppParameterList().get(index);
            String name = actual.getName();
            if (name.contains(".")) {
                name = "$settlementArgument" + index;
                line(java, 3, "var " + name + " = " + participantArgument(scenario, actual.getName()) + ";");
            }
            aliases.put(formal.getName(), name);
            if (formal.isParticipantCollection()) collections.put(formal.getName(), actual);
        }
        var expressions = SpringExpressions.collectionSettlement(atomic, aliases);
        var picks = new LinkedHashMap<String, PickedMember>();
        String member = "$local_" + plainName(loop.local.getName());
        String type = project.basePackage() + ".SppScalarSettlement";
        line(java, 3, "var $settlement = new " + type + (independentGroup(call) ? "(true);" : "();"));
        line(java, 3, "for (var " + member + " : SppCollections.iterable(" + expressions.value(loop.condition) + ")) {");
        if (loop.condition instanceof Reference reference && collections.containsKey(reference.getValue())) {
            picks.put(loop.local.getName(), settlementMember(atomic, loop.local, collections.get(reference.getValue()), member));
        }
        var body = loop.body;
        if (body.size() == 1 && body.getFirst() instanceof CalculationControl block
                && block.kind == CalculationControl.Kind.BLOCK && block.appendTarget == null) {
            body = block.body;
        }
        int start = 0;
        while (start < body.size() && body.get(start) instanceof CalculationControl pick
                && pick.kind == CalculationControl.Kind.PICK && pick.pickMode == CalculationControl.PickMode.ONE
                && pick.condition instanceof Reference reference && collections.containsKey(reference.getValue())) {
            emitCalculationPick(java, 4, atomic, expressions, pick);
            String receiver = "$picked" + start++;
            line(java, 4, "var " + receiver + " = $local_" + plainName(pick.local.getName()) + ";");
            picks.put(pick.local.getName(), settlementMember(atomic, pick.local, collections.get(reference.getValue()), receiver));
        }
        var transfers = body.subList(start, body.size());
        if (transfers.isEmpty())
            throw unsupported("collection quantum loop without direct transfer legs in " + atomic.getFuncName());
        var positions = new LinkedHashMap<String, ScalarPosition>();
        var staging = new StringBuilder();
        emitScalarStages(staging, 4, call, transfers, expressions, positions, picks);
        var bounds = new LinkedHashMap<String, QuantumCallBound>();
        for (var bound : call.getQuantumBounds())
            if (bounds.putIfAbsent(bound.path, bound) != null)
                throw unsupported("repeated transfer bound in " + scenario.getFuncName());
        var remaining = new HashSet<>(bounds.keySet());
        var scenarioExpressions = SpringExpressions.collectionSettlement(scenario);
        for (var position : positions.values()) {
            var endpoint = position.endpoint();
            String path = endpoint.argument().getName() + "." + endpoint.balanceProperty();
            var bound = bounds.get(path);
            remaining.remove(path);
            String minimum = bound == null ? "null" : scenarioExpressions.memberBound(bound.minimum, endpoint.receiver());
            String maximum = bound == null ? "null" : scenarioExpressions.memberBound(bound.maximum, endpoint.receiver());
            emitSettlementPosition(java, 4, type, position, minimum, maximum, true,
                    endpoint.receiver().equals(member) && endpoint.keyProperties().contains(OWNER_PROPERTY)
                            ? expressions.placement(transfers, loop.local.getName()) : null);
        }
        if (!remaining.isEmpty()) throw unsupported("bound on a fact outside the transfer in " + scenario.getFuncName());
        java.append(staging);
        line(java, 3, "}");
        line(java, 3, "$settlement.lock();");
        line(java, 3, "$settlement.apply();");
        line(java, 2, "}");
        project.useScalarSettlement();
        project.useTransferJournal();
    }

    private PickedMember settlementMember(SppService atomic, SppLocalVar member, SppParameter collection, String receiver)
            throws CompilationException {
        var table = tables.get(member.getType().getName());
        if (table == null || table.keys().isEmpty() || table.model() != member.getType())
            throw unsupported("unbound settlement member on " + atomic.getFuncName());
        return new PickedMember(table, collection, receiver);
    }

    // Without a second participant the store's single atomic command is the commit. A scheduled
    // calculation or a member mutation can itself write links, even without an explicit CRUD call.
    private boolean independentGroup(SppServiceCall call) {
        return project.independentGroups(domain) && call.getParent() instanceof TransactionBlock block
                && block.getTransactionCallList().size() == 1 && call.getGuardStatements() == null
                && call.getCallee().scheduleInvocations.isEmpty() && MemberStorage.mutations(call.getCallee(), false).isEmpty();
    }

    // A plan can supply ordinary facts without owning a single position. Its body
    // identifies the actual participants, possibly in different lexical branches.
    private boolean memberLoop(SppService atomic, CalculationControl loop) {
        return atomic.hasMemberEndpoints() || !tables.containsKey(loop.local.getType().getName())
                && !MemberStorage.mutations(atomic, false).isEmpty();
    }

    private void emitScalarSettlement(StringBuilder java, SppScenario scenario, SppServiceCall call,
                                      List<IJavaStatement> statements) throws CompilationException {
        var atomic = call.getCallee();
        // check(...) reads the values after the transfers; it runs once, before the bounds of the net result.
        var constraints = statements.stream().filter(statement -> statement instanceof RequireStatement require
                && require.isQuantumConstraint()).map(RequireStatement.class::cast).toList();
        if (!constraints.isEmpty()) statements = statements.stream().filter(statement -> !constraints.contains(statement)).toList();
        var aliases = new LinkedHashMap<String, String>();
        var formals = atomic.getServiceBody().getSppLocalVarList();
        for (int index = 0; index < formals.size(); index++)
            aliases.put(formals.get(index).getName(), call.getSppParameterList().get(index).getName());
        var expressions = new SpringExpressions(atomic, aliases);
        var bounds = new LinkedHashMap<String, QuantumCallBound>();
        for (var bound : call.getQuantumBounds()) {
            if (bound.perMemberMinimum || bound.perMemberMaximum || bounds.putIfAbsent(bound.path, bound) != null)
                throw unsupported("collection or repeated transfer bound in " + scenario.getFuncName());
        }
        var positions = new LinkedHashMap<String, ScalarPosition>();
        var staging = new StringBuilder();
        String type = project.basePackage() + ".SppScalarSettlement";
        line(java, 2, "{");
        line(java, 3, "var $settlement = new " + type + (independentGroup(call) ? "(true);" : "();"));
        var picks = new LinkedHashMap<String, PickedMember>();
        int start = 0;
        // Materialise the member before registering positions. Its identity is assigned at the insertion.
        if (atomic.hasMemberEndpoints()) {
            while (start < statements.size()) {
                var statement = statements.get(start);
                if (statement instanceof CalculationControl local && local.kind == CalculationControl.Kind.LOCAL) {
                    emitCalculationControl(java, 3, atomic, expressions, local);
                    var path = atomic.memberPath(local.local.getName());
                    if (path != null) {
                        var argument = call.getSppParameterList().get(formals.indexOf(atomic.getLocalVar(path.split("\\.")[0])));
                        var table = tables.get(local.local.getType().getName());
                        if (table == null) throw unsupported("unstored endpoint " + path);
                        picks.put(local.local.getName(), new PickedMember(table, argument, "$local_" + plainName(local.local.getName())));
                    }
                } else if (statement instanceof AssignExpression assignment) {
                    line(java, 3, expressions.assignment(assignment));
                } else break;
                start++;
            }
        }
        while (start < statements.size() && statements.get(start) instanceof CalculationControl pick
                && pick.kind == CalculationControl.Kind.PICK && pick.pickMode == CalculationControl.PickMode.ONE
                && pick.condition instanceof Reference collection && pick.local.getType() instanceof SppClass model) {
            var table = tables.get(model.getName());
            var source = call.getSppParameterList().stream().filter(arg -> arg.getName().equals(aliases.get(collection.getValue())))
                    .findFirst().orElse(null);
            if (table == null || table.keys().size() != 1 || source == null)
                throw unsupported("unbound settlement pick on " + atomic.getFuncName());
            emitCalculationPick(java, 3, atomic, expressions, pick);
            String receiver = "$picked" + start++;
            line(java, 3, "var " + receiver + " = $local_" + plainName(pick.local.getName()) + ";");
            picks.put(pick.local.getName(), new PickedMember(table, source, receiver));
        }
        // A trailing each and the preceding scalar legs share one net settlement. Register
        // all rows before locking, then evaluate the staged bodies against the locked image.
        CalculationControl loopStatement = !statements.isEmpty() && statements.getLast() instanceof CalculationControl loop
                && loop.kind == CalculationControl.Kind.EACH ? loop : null;
        var scalar = statements.subList(start, statements.size() - (loopStatement == null ? 0 : 1));
        var plan = loopStatement != null && memberLoop(atomic, loopStatement) ? loopStatement : null;
        var each = plan == null ? loopStatement : null;
        emitScalarStages(staging, 3, call, scalar, expressions, positions, picks);
        var perRow = new StringBuilder();
        var eachPicks = new LinkedHashMap<>(picks);
        if (each != null) {
            if (!(each.condition instanceof Reference ref) || atomic.getLocalVar(ref.getValue()) == null)
                throw unsupported("non-participant settlement loop in " + atomic.getFuncName());
            var argument = call.getSppParameterList().get(formals.indexOf(atomic.getLocalVar(ref.getValue())));
            String receiver = "$local_" + plainName(each.local.getName());
            eachPicks.put(each.local.getName(), settlementMember(atomic, each.local, argument, receiver));
            emitScalarStages(perRow, 5, call, each.body, expressions, positions, eachPicks);
        }
        var scenarioExpressions = new SpringExpressions(scenario, Map.of());
        for (var position : positions.values()) {
            var endpoint = position.endpoint();
            if (each != null && endpoint.receiver().equals(eachPicks.get(each.local.getName()).receiver())) continue;
            var bound = bounds.get(memberBoundPath(atomic, endpoint));
            var minimum = scenarioExpressions.bound(bound == null ? null : bound.minimum);
            var maximum = scenarioExpressions.bound(bound == null ? null : bound.maximum);
            emitSettlementPosition(java, 3, type, position, minimum, maximum, false);
        }
        if (each != null) {
            var receiver = eachPicks.get(each.local.getName()).receiver();
            line(java, 3, "var $steps = new java.util.ArrayList<Runnable>();");
            line(java, 3, "for (var " + receiver + " : SppCollections.iterable(" + expressions.value(each.condition) + ")) {");
            String placement = expressions.placement(each.body, each.local.getName());
            for (var position : positions.values()) {
                var endpoint = position.endpoint();
                if (!endpoint.receiver().equals(receiver)) continue;
                var bound = bounds.get(memberBoundPath(atomic, endpoint));
                emitSettlementPosition(java, 4, type, position,
                        scenarioExpressions.bound(bound == null ? null : bound.minimum),
                        scenarioExpressions.bound(bound == null ? null : bound.maximum), true, placement);
            }
            emitScalarUses(java, 4, call, each.body, expressions, positions, eachPicks);
            line(java, 4, "$steps.add(() -> {");
            java.append(perRow);
            line(java, 4, "});");
            line(java, 3, "}");
            line(staging, 3, "$steps.forEach(Runnable::run);");
        }
        if (plan != null) {
            String receiver = "$local_" + plainName(plan.local.getName());
            if (plan.condition instanceof Reference ref && tables.containsKey(plan.local.getType().getName())
                    && atomic.getLocalVar(ref.getValue()) != null) {
                var argument = call.getSppParameterList().get(formals.indexOf(atomic.getLocalVar(ref.getValue())));
                eachPicks.put(plan.local.getName(), settlementMember(atomic, plan.local, argument, receiver));
            }
            var loop = new MemberStages(scenarioExpressions, bounds, new HashSet<>(), plan.body);
            var body = new StringBuilder();
            emitScalarStages(body, 4, call, plan.body, SpringExpressions.collectionSettlement(atomic, aliases),
                    positions, eachPicks, loop);
            bounds.keySet().removeAll(loop.used());
            line(java, 3, "var $steps = new java.util.ArrayList<Runnable>();");
            line(java, 3, "var $removals = new java.util.ArrayList<Runnable>();");
            line(java, 3, "for (var " + receiver + " : SppCollections.iterable(" + expressions.value(plan.condition) + ")) {");
            java.append(body);
            line(java, 3, "}");
            line(staging, 3, "$steps.forEach(Runnable::run);");
        }
        for (var position : positions.values()) {
            var endpoint = position.endpoint();
            bounds.remove(memberBoundPath(atomic, endpoint));
        }
        if (!bounds.isEmpty()) throw unsupported("bound on a fact outside the transfer in " + scenario.getFuncName());
        emitScalarUses(java, 3, call, scalar, expressions, positions, picks);
        line(java, 3, "$settlement.lock();");
        java.append(staging);
        if (constraints.isEmpty()) line(java, 3, "$settlement.apply();");
        else {
            line(java, 3, "$settlement.apply(() -> {");
            for (var constraint : constraints)
                line(java, 4, "if (!(" + expressions.condition(constraint.getCondition())
                        + ")) throw new BusinessException(\"QUANTUM_CONSTRAINT_REJECTED\");");
            line(java, 3, "});");
        }
        if (plan != null) line(java, 3, "$removals.forEach(Runnable::run);");
        line(java, 2, "}");
        project.useScalarSettlement();
        project.useTransferJournal();
    }

    /** {@code body}: the loop body, where a member registered before it is appended finds the array it goes to. */
    private record MemberStages(SpringExpressions scenario, Map<String, QuantumCallBound> bounds, Set<String> used,
                                List<? extends IJavaStatement> body) { }

    private int memberBindings;

    /** Register positions after lookup or insertion in the branch that uses them. Collect
     * the legs in source order, sharing the scalar prefix's ordered lock and net apply. */
    private void emitMemberTransfer(StringBuilder java, int depth, SppServiceCall call, QuantumTransferStatement transfer,
                                    SpringExpressions expressions, Map<String, ScalarPosition> outer,
                                    Map<String, PickedMember> picks, MemberStages loop) throws CompilationException {
        var atomic = call.getCallee();
        var formals = atomic.getServiceBody().getSppLocalVarList();
        var positions = new LinkedHashMap<>(outer);
        var members = new LinkedHashMap<>(picks);
        var bindings = new HashMap<String, String>();
        line(java, depth, "{");
        for (var ref : List.of(transfer.source(), transfer.destination())) {
            var prior = positions.get(ref.getValue());
            if (prior != null) {
                if (outer.containsKey(ref.getValue())) line(java, depth + 1, "$settlement.use(" + prior.variable() + ");");
                continue;
            }
            var path = atomic.memberPath(ref);
            if (path != null && ref instanceof CalculationReference local) {
                var owner = atomic.getLocalVar(path.substring(0, path.indexOf('.')));
                var argument = call.getSppParameterList().get(formals.indexOf(owner));
                String name = local.root.getName();
                // The legs run later in lambdas, which need a variable that never changes: bind the row as it is now.
                var bound = bindings.get(name);
                if (bound == null) {
                    bound = "$member" + (memberBindings++);
                    bindings.put(name, bound);
                    line(java, depth + 1, "final var " + bound + " = $local_" + plainName(name) + ";");
                }
                members.put(name, settlementMember(atomic, local.root, argument, bound));
            }
            var position = scalarPosition(call, ref, positions, members);
            var endpoint = position.endpoint();
            String boundPath = memberBoundPath(path, endpoint);
            loop.used().add(boundPath);
            var bound = loop.bounds().get(boundPath);
            String root = ref.getValue().split("\\.")[0];
            emitSettlementPosition(java, depth + 1, project.basePackage() + ".SppScalarSettlement", position,
                    bound == null ? "null" : loop.scenario().memberBound(bound.minimum, endpoint.receiver()),
                    bound == null ? "null" : loop.scenario().memberBound(bound.maximum, endpoint.receiver()), true,
                    endpoint.keyProperties().contains(OWNER_PROPERTY) ? expressions.placement(loop.body(), root) : null);
        }
        line(java, depth + 1, "var $transferAmount = " + expressions.decimal(transfer.amount()) + ";");
        line(java, depth + 1, "$steps.add(() -> {");
        emitScalarTransfer(java, depth + 2, call, transfer, positions, members, "$transferAmount");
        line(java, depth + 1, "});");
        line(java, depth, "}");
    }

    private static String memberBoundPath(SppService service, Endpoint endpoint) {
        String path = endpoint.receiver().startsWith("$local_") ? service.memberPath(endpoint.receiver().substring(7)) : null;
        return memberBoundPath(path, endpoint);
    }

    private static String memberBoundPath(String path, Endpoint endpoint) {
        return endpoint.argument().getName() + (path == null ? "" : path.substring(path.indexOf('.')))
                + "." + endpoint.balanceProperty();
    }

    private void emitSettlementPosition(StringBuilder java, int depth, String type, ScalarPosition position,
                                        String minimum, String maximum, boolean loop) throws CompilationException {
        emitSettlementPosition(java, depth, type, position, minimum, maximum, loop, null);
    }

    /**
     * {@code placement}: the owner-scoped array the loop body appends the member to; registered before that append, the
     * member is identified by that array while it is in none yet.
     */
    private void emitSettlementPosition(StringBuilder java, int depth, String type, ScalarPosition position,
                                        String minimum, String maximum, boolean loop, String placement) throws CompilationException {
        var endpoint = position.endpoint();
        String rowIdentity = endpoint.rowIdentity();
        String owner = getter(endpoint.receiver(), OWNER_PROPERTY);
        if (placement != null && endpoint.keyProperties().contains(OWNER_PROPERTY))
            rowIdentity = rowIdentity.replace(owner, "SppMembers.placedOr(" + owner + ", " + placement + ")");
        boolean integer = Set.of("INTEGER", "BIGINT").contains(endpoint.column().type());
        String hydrate = integer ? (endpoint.column().type().equals("INTEGER")
                ? "SppMath.intExact($value)" : "SppMath.longExact($value)") : "$value";
        String register = loop ? "includeMember(" + endpoint.receiver() + ", " : "include(";
        line(java, depth, "var " + position.variable() + " = $settlement." + register + quote(endpoint.table().name())
                + ", " + (endpoint.receiver().startsWith("$local_") && !loop ? endpoint.receiver() + " == null ? null : " : "")
                + rowIdentity + ", " + quote(endpoint.attribute()) + ", " + position.scale()
                + ", new " + type + ".Bounds(" + minimum + ", " + maximum + ", " + capacity(endpoint.column()) + "),");
        line(java, depth + 1, "() -> {");
        if (project.externalQuantumStore(domain)) {
            // An external quantum store holds the balance and orders the movements: the row only has to exist, so it
            // is read without a lock and not registered in SppTxRows.
            // The row carries the space ordinal of the position; a collection member is a row like any other.
            String property = ordinalProperty(endpoint.column());
            String source = "$row";
            if (endpoint.owner().residentMember(endpoint.table())) {
                // A member of a resident book: the member the scenario holds came from the book or was placed
                // in it by this transaction, and carries the ordinals of its positions; there is no row.
                source = endpoint.receiver();
            } else if (endpoint.owner().ledgerReads(endpoint.table())) {
                // The row the scenario read before the transaction (its baseline) carries the ordinals; it is used
                // only while no transaction of the scenario has written a row (F3: an earlier one may have deleted
                // it). Otherwise the cache of the table or one select.
                var table = endpoint.table();
                var same = new ArrayList<String>();
                for (int index = 0; index < table.keys().size(); index++)
                    same.add("java.util.Objects.equals(" + getter("$seen", table.keys().get(index)) + ", "
                            + getter(endpoint.receiver(), endpoint.keyProperties().get(index)) + ")");
                line(java, depth + 2, "var $row = " + type + ".unwritten($work) && $work.isIdentified(" + endpoint.receiver()
                        + ") && $work.baseline(" + endpoint.receiver() + ") instanceof " + endpoint.owner().pkg + "."
                        + table.model().getName() + " $seen && " + String.join(" && ", same) + " ? $seen : "
                        + (endpoint.owner().rowCached(table) ? readCacheInterception(endpoint.owner().pkg, table) + ".locate("
                        + endpoint.mapper() + ", " + endpoint.key() + ")" : endpoint.mapper() + ".sppLocate(" + endpoint.key() + ")") + ";");
            } else line(java, depth + 2, "var $row = " + endpoint.mapper() + ".findById(" + endpoint.key() + ");");
            line(java, depth + 2, "return " + source + " == null ? null : " + type + ".position(" + source + ".get"
                    + upper(property) + "());");
        } else {
            lockBalance(java, depth + 2, endpoint, "$row", true);
            line(java, depth + 2, "return $row == null ? null : " + lockedBalance(endpoint, "$row") + ";");
        }
        line(java, depth + 1, "},");
        if (mergeQuantum(endpoint.table())) {
            // SppScalarSettlement.apply has checked every net position, including the invocation bounds.
            for (String delta : List.of("$amount.negate()", "$amount"))
                line(java, depth + 1, "($amount, $bounds) -> " + endpoint.mapper() + ".sppMove(" + endpoint.key()
                        + ", " + balanceKey(endpoint.column()) + ", " + delta + "),");
        } else for (boolean debit : List.of(true, false))
            line(java, depth + 1, "($amount, $bounds) -> " + endpoint.mapper() + ".sppMoved(" + endpoint.mapper() + "."
                    + movement(endpoint.column(), debit) + "(" + endpoint.key() + ", $amount, $bounds.minimum(), $bounds.maximum()), "
                    + endpoint.key() + ", " + quote(endpoint.column().name()) + ", " + (debit ? "$amount.negate()" : "$amount") + "),");
        line(java, depth + 1, "$value -> " + setter(endpoint, hydrate).replaceFirst(";$", "") + ");");
    }

    private void emitScalarTransfer(StringBuilder java, int depth, SppServiceCall call, QuantumTransferStatement transfer,
                                    Map<String, ScalarPosition> positions, Map<String, PickedMember> picks, String amount)
            throws CompilationException {
        var source = scalarPosition(call, transfer.source(), positions, picks);
        var destination = scalarPosition(call, transfer.destination(), positions, picks);
        if (source.scale() != destination.scale())
            throw unsupported("multi-leg transfer across different balance scales in " + call.getCallee().getFuncName());
        var from = source.endpoint();
        var to = destination.endpoint();
        from.owner().transferSources.add(from.table());
        line(java, depth, "$settlement.stage(" + source.variable() + ", " + destination.variable() + ", "
                + amount + ", $amount ->");
        line(java, depth + 1, from.mapper() + ".recordTransfer(" + quote(from.attribute()) + ", "
                + from.rowIdentity() + ".toString(), " + quote(to.attribute()) + ", " + to.rowIdentity()
                + ".toString(), $amount.toPlainString()));");
    }

    private void emitScalarStages(StringBuilder java, int depth, SppServiceCall call, List<IJavaStatement> statements,
                                  SpringExpressions expressions, Map<String, ScalarPosition> positions, Map<String, PickedMember> picks)
            throws CompilationException {
        emitScalarStages(java, depth, call, statements, expressions, positions, picks, null);
    }

    private void emitScalarStages(StringBuilder java, int depth, SppServiceCall call, List<IJavaStatement> statements,
                                  SpringExpressions expressions, Map<String, ScalarPosition> positions,
                                  Map<String, PickedMember> picks, MemberStages loop) throws CompilationException {
        for (var statement : statements) {
            if (statement instanceof QuantumTransferStatement transfer && loop != null) {
                emitMemberTransfer(java, depth, call, transfer, expressions, positions, picks, loop);
            } else if (statement instanceof QuantumTransferStatement transfer) {
                emitScalarTransfer(java, depth, call, transfer, positions, picks, expressions.decimal(transfer.amount()));
            } else if (statement instanceof CalculationRule rule) {
                line(java, depth, "if (" + expressions.condition(rule.getCondition()) + ") {");
                emitScalarStages(java, depth + 1, call, rule.getWhenTrue(), expressions, positions, picks, loop);
                if (!rule.getWhenFalse().isEmpty()) {
                    line(java, depth, "} else {");
                    emitScalarStages(java, depth + 1, call, rule.getWhenFalse(), expressions, positions, picks, loop);
                }
                line(java, depth, "}");
            } else if (statement instanceof CalculationControl control && control.kind == CalculationControl.Kind.LOCAL
                    && (loop != null || !MemberStorage.mutations(call.getCallee(), false).isEmpty())) {
                emitCalculationControl(java, depth, call.getCallee(), expressions, control);
            } else if (statement instanceof AssignExpression assignment
                    && (loop != null || !MemberStorage.mutations(call.getCallee(), false).isEmpty())) {
                // The legs and removals of the loop capture the member row in lambdas, which need a variable that never changes.
                String change = expressions.assignment(assignment);
                // The zero-balance check of -= must see the group's final balances.
                boolean remove = loop != null && assignment.getOperation() instanceof IAssignOperation op
                        && "-".equals(op.getAssocOperation()) && assignment.getLeft() instanceof CalculationReference ref
                        && ref.field instanceof SppField field && field.memberStorage() != null;
                if (remove) {
                    // The removal runs after the settlement: it keeps the rows the locals held at this statement.
                    var captured = new LinkedHashMap<String, String>();
                    var matcher = Pattern.compile("\\$local_[A-Za-z0-9_]+(?![A-Za-z0-9_$])").matcher(change);
                    while (matcher.find()) captured.putIfAbsent(matcher.group(), "$kept" + (memberBindings++));
                    line(java, depth, "{");
                    for (var entry : captured.entrySet()) {
                        line(java, depth + 1, "final var " + entry.getValue() + " = " + entry.getKey() + ";");
                        change = change.replaceAll(Pattern.quote(entry.getKey()) + "(?![A-Za-z0-9_$])",
                                Matcher.quoteReplacement(entry.getValue()));
                    }
                    line(java, depth + 1, "$removals.add(() -> { " + change + " });");
                    line(java, depth, "}");
                } else line(java, depth, change);
            } else if (statement instanceof CalculationControl control
                    && control.kind == CalculationControl.Kind.BLOCK) {
                emitScalarStages(java, depth, call, control.body, expressions, positions, picks, loop);
            } else {
                throw unsupported("the statement " + statement.getClass().getSimpleName() + " in quantum update "
                        + call.getCallee().getFuncName()
                        + " (this target lowers only transfer, if, each, pick and block statements in a quantum update; use the native target for this program, see docs/design/emit-typescript-nest.md, section Community key and storage shapes)");
            }
        }
    }

    /**
     * Before the lock, marks the positions of the transfers that will execute, mirroring the guards of the update, so
     * a skipped transfer neither needs the identity of its players nor locks their rows. A guard that reads a balance
     * can only be decided after the lock; its branches are marked as far as their players are identified.
     */
    private void emitScalarUses(StringBuilder java, int depth, SppServiceCall call, List<IJavaStatement> statements,
                                SpringExpressions expressions, Map<String, ScalarPosition> positions,
                                Map<String, PickedMember> picks) throws CompilationException {
        emitScalarUses(java, depth, call, statements, expressions, positions, picks, false);
    }

    private void emitScalarUses(StringBuilder java, int depth, SppServiceCall call, List<IJavaStatement> statements,
                                SpringExpressions expressions, Map<String, ScalarPosition> positions,
                                Map<String, PickedMember> picks, boolean tentative) throws CompilationException {
        for (var statement : statements) {
            if (statement instanceof QuantumTransferStatement transfer) {
                line(java, depth, "$settlement." + (tentative ? "useIfIdentified(" : "use(")
                        + scalarPosition(call, transfer.source(), positions, picks).variable() + ", "
                        + scalarPosition(call, transfer.destination(), positions, picks).variable() + ");");
            } else if (statement instanceof CalculationRule rule) {
                if (tentative || readsQuantum(call.getCallee(), rule.getCondition())) {
                    emitScalarUses(java, depth, call, rule.getWhenTrue(), expressions, positions, picks, true);
                    emitScalarUses(java, depth, call, rule.getWhenFalse(), expressions, positions, picks, true);
                } else {
                    line(java, depth, "if (" + expressions.condition(rule.getCondition()) + ") {");
                    emitScalarUses(java, depth + 1, call, rule.getWhenTrue(), expressions, positions, picks, false);
                    if (!rule.getWhenFalse().isEmpty()) {
                        line(java, depth, "} else {");
                        emitScalarUses(java, depth + 1, call, rule.getWhenFalse(), expressions, positions, picks, false);
                    }
                    line(java, depth, "}");
                }
            } else if (statement instanceof CalculationControl control && control.kind == CalculationControl.Kind.BLOCK) {
                emitScalarUses(java, depth, call, control.body, expressions, positions, picks, tentative);
            }
        }
    }

    /** True when a guard may read a quantum fact, which holds its value only after the rows are locked. */
    static boolean readsQuantum(SppService atomic, IExpression condition) {
        // The rendered expression reads facts as accessors (gate.getLevel()) or as plain paths (gate.level).
        var matcher = Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)\\s*\\.\\s*(?:get)?([A-Za-z_][A-Za-z0-9_]*)")
                .matcher(String.valueOf(condition.getExpr()));
        while (matcher.find()) {
            for (var formal : atomic.getServiceBody().getSppLocalVarList()) {
                if (!formal.getName().equals(matcher.group(1)) || !(formal.getType() instanceof SppClass model)) continue;
                String name = matcher.group(2);
                String lower = Character.toLowerCase(name.charAt(0)) + name.substring(1);
                for (String candidate : List.of(name, lower)) {
                    var field = model.getField(candidate);
                    if (field != null && field.isQuantum()) return true;
                }
            }
        }
        return false;
    }

    private ScalarPosition scalarPosition(SppServiceCall call, Reference reference,
                                          Map<String, ScalarPosition> positions, Map<String, PickedMember> picks) throws CompilationException {
        var prior = positions.get(reference.getValue());
        if (prior != null) return prior;
        String[] path = reference.getValue().split("\\.");
        var pick = picks.get(path[0]);
        Endpoint endpoint;
        if (pick == null) endpoint = endpoint(call, reference);
        else {
            var column = path.length == 2 ? pick.table().column(path[1]) : null;
            if (column == null || !quantumColumn(column)) throw unsupported("picked balance " + reference.getValue());
            var table = pick.table();
            endpoint = new Endpoint(table, column, pick.collection(), table.keys().stream().map(Column::property).toList(), path[1],
                    table.variable(), table.model().getName(), this, pick.receiver());
        }
        String sqlType = endpoint.column().type();
        int scale = Set.of("INTEGER", "BIGINT").contains(sqlType) ? 0
                : Integer.parseInt(sqlType.substring(sqlType.lastIndexOf(',') + 1, sqlType.length() - 1).trim());
        var position = new ScalarPosition("$position" + positions.size(), endpoint, scale);
        positions.put(reference.getValue(), position);
        return position;
    }

    private void emitTransfer(StringBuilder java, SppServiceCall call, List<TransferBounds> bounds)
            throws CompilationException {
        var atomic = call.getCallee();
        var transfer = transferStatement(atomic);
        Endpoint source = endpoint(call, transfer.source());
        Endpoint destination = endpoint(call, transfer.destination());
        if (source.keyProperties().size() > 1 || destination.keyProperties().size() > 1) project.useScalarSettlement();
        boolean sameType = source.column().type().equals(destination.column().type());
        if (!sameType && !(source.column().type().startsWith("DECIMAL(") && destination.column().type().startsWith("DECIMAL(")
                && source.column().type().substring(source.column().type().lastIndexOf(','))
                .equals(destination.column().type().substring(destination.column().type().lastIndexOf(',')))))
            throw unsupported("transfer across different balance scales or numeric kinds in " + atomic.getFuncName());
        var aliases = new LinkedHashMap<String, String>();
        var formals = atomic.getServiceBody().getSppLocalVarList();
        for (int index = 0; index < formals.size(); index++)
            aliases.put(formals.get(index).getName(), call.getSppParameterList().get(index).getName());
        var expressions = new SpringExpressions(atomic, aliases);
        String amount = expressions.decimal(transfer.amount());
        boolean integral = Set.of("INTEGER", "BIGINT").contains(source.column().type());
        var dimensions = NumericBinding.dimensions(source.column().field().getDeclaredNumericSpecification());
        boolean jdbcQuantum = domain.getRuleBlock().getAppQuantumStoreAdapters().stream()
                .anyMatch(adapter -> Set.of("jdbcQuantum", "jdbc-quantum").contains(adapter.getAdapterName()));
        int scale = integral ? 0 : dimensions == null ? -1 : dimensions[1];
        if (scale < 0 || jdbcQuantum && scale > 12)
            throw unsupported("transfer column outside local JDBC quantum store scale in " + atomic.getFuncName());
        int tableOrder = source.table().name().compareTo(destination.table().name());
        if (tableOrder == 0) {
            String keyType = source.keyProperties().size() > 1 ? "String" : javaType(source.table().key().field());
            line(java, 2, "int $rowOrder = java.util.Comparator.nullsFirst(java.util.Comparator.<" + keyType
                    + ">naturalOrder()).compare(" + source.rowIdentity() + ", " + destination.rowIdentity() + ");");
            String model = source.modelType();
            line(java, 2, model + " $sourceRow;");
            line(java, 2, model + " $destinationRow;");
            line(java, 2, "if ($rowOrder <= 0) {");
            lockBalance(java, 3, source, "$sourceRow", false);
            lockBalance(java, 3, destination, "$destinationRow", false);
            line(java, 2, "} else {");
            lockBalance(java, 3, destination, "$destinationRow", false);
            lockBalance(java, 3, source, "$sourceRow", false);
            line(java, 2, "}");
        } else if (tableOrder < 0) {
            lockBalance(java, 2, source, "$sourceRow", true);
            lockBalance(java, 2, destination, "$destinationRow", true);
        } else {
            lockBalance(java, 2, destination, "$destinationRow", true);
            lockBalance(java, 2, source, "$sourceRow", true);
        }
        hydrateBalance(java, source, "$sourceRow", jdbcQuantum && !integral);
        hydrateBalance(java, destination, "$destinationRow", jdbcQuantum && !integral);
        if (hasProviderFakes() && isProvider(atomic)) {
            String target = domain.getName() + "." + atomic.getFuncName();
            String from = source.argument().getParticipantWireName() + "." + source.balanceProperty();
            String to = destination.argument().getParticipantWireName() + "." + destination.balanceProperty();
            line(java, 2, "var $override = $providerOverrides.getIfAvailable();");
            line(java, 2, "var $legs = $override == null ? null : $override.transfers(" + quote(target) + ");");
            line(java, 2, "if ($legs != null && $legs.isEmpty()) return;");
            line(java, 2, "if ($legs != null && ($legs.size() != 1 || !$legs.getFirst().from().equals(" + quote(from)
                    + ") || !$legs.getFirst().to().equals(" + quote(to)
                    + "))) throw new IllegalArgumentException(" + quote("Invalid fake transfer for " + target) + ");");
            amount = "$legs == null ? " + amount + " : $legs.getFirst().amount()";
        }
        line(java, 2, "var $stagedAmount = " + amount + ";");
        rejectIf(java, 2, "$stagedAmount == null || $stagedAmount.signum() < 0", "QUANTUM_TRANSFER_INVALID_AMOUNT");
        if (tableOrder == 0 && source.column() == destination.column()) {
            if (atomic.usesBoundTransferEndpoints() || atomic.usesQuantumParticipantGraph())
                throw unsupported("aggregated transfer to a possibly identical endpoint in " + atomic.getFuncName());
            line(java, 2, "if ($rowOrder == 0) {");
            line(java, 3, "throw BusinessException.executionFailure("
                    + quote("QUANTUM_SELF_TRANSFER: both endpoints resolve to the same quantum position") + ");");
            line(java, 2, "}");
        }
        line(java, 2, "var $transferAmount = $stagedAmount.setScale(" + scale + ", RoundingMode.UNNECESSARY);");
        String sourceBalance = updatedBalance(source, "$sourceRow", "subtract", integral);
        String destinationBalance = updatedBalance(destination, "$destinationRow", "add", integral);
        // Both from the locked balances, before the movements add to them.
        line(java, 2, "var $newSourceBalance = " + sourceBalance + ";");
        line(java, 2, "var $newDestinationBalance = " + destinationBalance + ";");
        sourceBalance = "$newSourceBalance";
        destinationBalance = "$newDestinationBalance";
        emitMovement(java, source, bounds.getFirst(), true);
        emitMovement(java, destination, bounds.getLast(), false);
        source.owner().transferSources.add(source.table());
        project.useTransferJournal();
        line(java, 2, "if ($transferAmount.signum() != 0) {");
        line(java, 3, source.mapper() + ".recordTransfer(" + quote(source.attribute()) + ", " + source.rowIdentity() + ".toString(),");
        line(java, 4, quote(destination.attribute()) + ", " + destination.rowIdentity() + ".toString(), $transferAmount.toPlainString());");
        line(java, 2, "}");
        line(java, 2, setter(source, sourceBalance));
        line(java, 2, setter(destination, destinationBalance));
    }

    private String updatedBalance(Endpoint endpoint, String row, String operation, boolean integral) {
        String balance = lockedBalance(endpoint, row);
        String moved = balance + "." + operation + "($transferAmount)";
        // A balance beyond its declared precision or int/long range is the caller's amount rejection (400).
        if (!integral) return "SppMath.specification(" + moved + ", " + dimensions(endpoint.column()) + ")";
        return (endpoint.column().type().equals("INTEGER") ? "SppMath.intExact(" : "SppMath.longExact(") + moved + ")";
    }

    /** The declared precision and scale of a DECIMAL(p,s) column, as call arguments. */
    private static String dimensions(Column column) {
        String type = column.type();
        return type.substring(type.indexOf('(') + 1, type.length() - 1);
    }

    /** A function from a proposed balance to itself that throws the amount rejection beyond the declared capacity. */
    private static String capacity(Column column) {
        return switch (column.type()) {
            case "INTEGER" -> "$v -> BigDecimal.valueOf(SppMath.intExact($v))";
            case "BIGINT" -> "$v -> BigDecimal.valueOf(SppMath.longExact($v))";
            default -> "$v -> SppMath.specification($v, " + dimensions(column) + ")";
        };
    }

    private static void lockBalance(StringBuilder java, int depth, Endpoint endpoint, String row, boolean declare)
            throws CompilationException {
        // Locks the row once per transaction; a row already locked by it is not read again.
        line(java, depth, (declare ? "var " : "") + row + " = " + endpoint.mapper() + ".sppLock(" + endpoint.key() + ");");
    }

    /** The balance of a row locked with {@link #lockBalance}, as a BigDecimal: its image plus the movements since. */
    private String lockedBalance(Endpoint endpoint, String row) {
        String value = getter(row, endpoint.column());
        boolean integer = Set.of("INTEGER", "BIGINT").contains(endpoint.column().type());
        String column = mergeQuantum(endpoint.table()) ? balanceKey(endpoint.column()) : quote(endpoint.column().name());
        return endpoint.mapper() + ".sppBalance(" + endpoint.key() + ", " + column + ", "
                + (integer ? "BigDecimal.valueOf(" + value + ")" : value) + ")";
    }

    private void hydrateBalance(StringBuilder java, Endpoint endpoint, String row, boolean jdbcQuantum) throws CompilationException {
        rejectIf(java, 2, row + " == null", "PERSISTENCE_NOT_FOUND");
        // The native JDBC quantum store exposes its DECIMAL(38,12) read image on rejection.
        String balance = lockedBalance(endpoint, row);
        if (Set.of("INTEGER", "BIGINT").contains(endpoint.column().type()))
            balance += endpoint.column().type().equals("INTEGER") ? ".intValueExact()" : ".longValueExact()";
        line(java, 2, setter(endpoint, jdbcQuantum ? balance + ".setScale(12, RoundingMode.UNNECESSARY)" : balance));
    }

    private static String setter(Endpoint endpoint, String value) throws CompilationException {
        return endpoint.receiver() + ".set" + upper(endpoint.balanceProperty()) + "(" + value + ");";
    }

    private record TransferBounds(String minimum, String maximum) { }

    private static List<TransferBounds> transferBounds(SppScenario scenario, SppServiceCall call, SppService provider)
            throws CompilationException {
        var collection = collectionTransfer(provider);
        var transfer = collection == null ? transferStatement(provider) : collection.transfer();
        var parameters = provider.getServiceBody().getSppLocalVarList();
        var bounds = new LinkedHashMap<String, QuantumCallBound>();
        for (var bound : call.getQuantumBounds()) {
            if (bound.perMemberMinimum || bound.perMemberMaximum || bounds.putIfAbsent(bound.path, bound) != null)
                throw unsupported("collection or repeated transfer bound in " + scenario.getFuncName());
        }
        var expressions = new SpringExpressions(scenario, Map.of());
        var result = new ArrayList<TransferBounds>();
        for (var endpoint : List.of(transfer.source(), transfer.destination())) {
            String endpointPath = endpoint.getValue();
            if (collection != null) endpointPath = collection.argument().getName()
                    + endpointPath.substring(endpointPath.indexOf('.'));
            String[] path = endpointPath.split("\\.", 2);
            int argument = 0;
            while (argument < parameters.size() && !parameters.get(argument).getName().equals(path[0])) argument++;
            if (path.length != 2 || argument >= parameters.size())
                throw unsupported("transfer endpoint " + endpoint.getValue() + " in " + provider.getFuncName());
            var bound = bounds.remove(call.getSppParameterList().get(argument).getName() + "." + path[1]);
            result.add(new TransferBounds(expressions.bound(bound == null ? null : bound.minimum),
                    expressions.bound(bound == null ? null : bound.maximum)));
        }
        if (!bounds.isEmpty()) throw unsupported("bound on a fact outside the transfer in " + scenario.getFuncName());
        return result;
    }

    private void emitMovement(StringBuilder java, Endpoint endpoint, TransferBounds bounds, boolean debit)
            throws CompilationException {
        if (mergeQuantum(endpoint.table())) {
            String proposed = debit ? "$newSourceBalance" : "$newDestinationBalance";
            if (Set.of("INTEGER", "BIGINT").contains(endpoint.column().type()))
                proposed = "BigDecimal.valueOf(" + proposed + ")";
            line(java, 2, "if (!" + project.basePackage() + ".SppTxRows.within(" + proposed + ", "
                    + bounds.minimum() + ", " + bounds.maximum() + ")) throw BusinessException.boundRejected();");
            line(java, 2, endpoint.mapper() + ".sppMove(" + endpoint.key() + ", " + balanceKey(endpoint.column())
                    + ", " + (debit ? "$transferAmount.negate()" : "$transferAmount") + ");");
            return;
        }
        line(java, 2, "if (" + endpoint.mapper() + ".sppMoved(" + endpoint.mapper() + "." + movement(endpoint.column(), debit)
                + "(" + endpoint.key() + ", $transferAmount, " + bounds.minimum() + ", " + bounds.maximum() + "), "
                + endpoint.key() + ", " + quote(endpoint.column().name()) + ", "
                + (debit ? "$transferAmount.negate()" : "$transferAmount") + ") != 1) {");
        line(java, 3, "throw BusinessException.boundRejected();");
        line(java, 2, "}");
    }

    private void emitAtomic(StringBuilder java, SppService atomic) throws IOException, CompilationException {
        String emitted = atomicBody(atomic);
        var parameters = new ArrayList<String>();
        if (atomicNeedsWork(atomic)) parameters.add("UnitOfWork $work");
        String businessParameters = signature(atomic.getServiceBody().getSppLocalVarList());
        if (!businessParameters.isEmpty()) parameters.add(businessParameters);
        java.append('\n');
        line(java, 1, "/** " + sourceDoc(atomic, atomic.getFuncName()) + " */");
        line(java, 1, "public void " + identifier(atomic.getFuncName())
                + "(" + String.join(", ", parameters) + ") {");
        var body = new StringBuilder(emitted);
        hostSettlement(body, atomic);
        emitTrace(java, atomic, body);
        line(java, 1, "}");
    }

    private boolean atomicNeedsWork(SppService atomic) throws CompilationException {
        return isProvider(atomic) || loweringRules.contains(atomic) || uses(atomicBody(atomic), "$work");
    }

    private String atomicBody(SppService atomic) throws CompilationException {
        String emitted = atomicBodies.get(atomic);
        if (emitted != null) return emitted;
        var statements = atomic.getDeclaredJavaStatements();
        if (statements == null || statements.isEmpty()) throw unsupported("external or empty atomic " + atomic.getFuncName());
        var body = new StringBuilder();
        int ordinal = queryOrdinal;
        queryOrdinal = 0;
        loweringRules.add(atomic);
        try {
            emitAtomicStatements(body, 2, atomic, new SpringExpressions(atomic, Map.of()), statements);
        } finally {
            loweringRules.remove(atomic);
            queryOrdinal = ordinal;
        }
        emitted = body.toString();
        atomicBodies.put(atomic, emitted);
        return emitted;
    }

    private void emitAtomicStatements(StringBuilder java, int depth, SppService atomic, SpringExpressions expressions,
                                      List<IJavaStatement> body) throws CompilationException {
        for (var statement : body) {
            project.lower(domain.getName() + "." + atomic.getFuncName(),
                    () -> emitAtomicStatement(java, depth, atomic, expressions, statement));
        }
    }

    private void emitAtomicStatement(StringBuilder java, int depth, SppService atomic,
                                     SpringExpressions expressions, IJavaStatement statement) throws CompilationException {
        if (statement instanceof RequireStatement require && atomic.getServiceType() == check) {
            if (require.isQuantumConstraint())
                throw unsupported("quantum rejection code in " + atomic.getFuncName());
            var code = require.getRejectionCode();
            String value;
            if (code instanceof EnumValue member) value = quote(member.getValue());
            else if (code instanceof Literal literal && literal.getValue().startsWith("\""))
                value = expressions.value(literal);
            else if (code != null && code.getReturnType() instanceof SppEnum enumeration)
                value = "java.util.Optional.ofNullable(" + expressions.value(code) + ").map($code -> $code"
                        + (customWireCodes(enumeration) ? ".code()" : ".name()") + ").orElse(\"REJECTION_CODE_REQUIRED\")";
            else throw unsupported("unresolved rejection code in " + atomic.getFuncName());
            line(java, depth, "if (!(" + expressions.condition(require.getCondition()) + "))"
                    + " throw BusinessException.checkRejection(" + value + ");");
        } else if (statement instanceof AssignExpression assignment && (atomic.getServiceType() == calculate
                || assignment.getLeft() instanceof CalculationReference reference && reference.local
                        && !reference.getValue().contains("."))) {
            line(java, depth, expressions.assignment(assignment));
        } else if (statement instanceof CalculationServiceCall call && atomic.getServiceType() == calculate) {
            var callee = call.callee;
            if (callee == null || callee.getDeclaringDomain() != domain || callee.getServiceType() != calculate
                    || call.resolvedArguments.size() != callee.getServiceBody().getSppLocalVarList().size())
                throw unsupported("projected, delegated, or unresolved calculation call " + call.name
                        + " in " + atomic.getFuncName());
            var arguments = new ArrayList<String>();
            for (var argument : call.resolvedArguments) arguments.add(expressions.value(argument));
            if (callee.hasLocalServiceBinding()) {
                if (!call.roleBindings.isEmpty())
                    throw unsupported("role projection on a delegated calculation " + call.name);
                var provider = callee.getLocalServiceProvider();
                if (provider == null || provider.getServiceType() != calculate)
                    throw unsupported("unresolved calculation provider on " + atomic.getFuncName());
                var invocation = new StringBuilder();
                emitProviderCall(invocation, callee.getFuncName(), callee.getLocalServiceBinding(), provider,
                        new ArrayList<>(callee.getServiceBody().getSppLocalVarList()), arguments, "false", List.of());
                java.append(invocation.toString().indent(4 * (depth - 2)));
            } else {
                atomics.add(callee);
                String name = atomicCall(identifier(callee.getFuncName()));
                if (call.roleBindings.isEmpty()) {
                    if (atomicNeedsWork(callee)) arguments.addFirst("$work");
                    arguments.addFirst("$traceArgument");
                    line(java, depth, name + "(" + String.join(", ", arguments) + ");");
                } else {
                    emitRoleCalculation(java, name, callee, arguments, call.roleBindings, depth);
                }
            }
        } else if (statement instanceof CalculationRule rule) {
            line(java, depth, "if (" + expressions.condition(rule.getCondition()) + ") {");
            emitAtomicStatements(java, depth + 1, atomic, expressions, rule.getWhenTrue());
            if (!rule.getWhenFalse().isEmpty()) {
                line(java, depth, "} else {");
                emitAtomicStatements(java, depth + 1, atomic, expressions, rule.getWhenFalse());
            }
            line(java, depth, "}");
        } else if (statement instanceof CalculationControl control) {
            emitCalculationControl(java, depth, atomic, expressions, control);
        } else {
            throw unsupported("atomic statement " + statement.getClass().getSimpleName() + " in " + atomic.getFuncName());
        }
    }

    private void emitCalculationControl(StringBuilder java, int depth, SppService atomic, SpringExpressions expressions,
                                        CalculationControl control) throws CompilationException {
        switch (control.kind) {
            case LOCAL -> {
                line(java, depth, javaType(control.local) + " $local_" + plainName(control.local.getName())
                        + " = " + expressions.assignedValue(control.local, control.condition) + ";");
                emitAtomicStatements(java, depth, atomic, expressions, control.body);
            }
            case BLOCK -> {
                line(java, depth, "{");
                emitAtomicStatements(java, depth + 1, atomic, expressions, control.body);
                line(java, depth, "}");
            }
            case EACH -> {
                if (control.local.getType() != control.condition.getReturnType())
                    throw unsupported("projected collection loop in " + atomic.getFuncName());
                line(java, depth, "for (var $local_" + plainName(control.local.getName()) + " : SppCollections.iterable("
                        + expressions.value(control.condition) + ")) {");
                emitAtomicStatements(java, depth + 1, atomic, expressions, control.body);
                line(java, depth, "}");
            }
            case WHILE -> {
                line(java, depth, "while (" + expressions.condition(control.condition) + ") {");
                emitAtomicStatements(java, depth + 1, atomic, expressions, control.body);
                line(java, depth, "}");
            }
            case FOR -> {
                var updates = new ArrayList<String>();
                for (var statement : control.update) {
                    if (!(statement instanceof AssignExpression assignment))
                        throw unsupported("non-assignment loop update in " + atomic.getFuncName());
                    String update = expressions.assignment(assignment);
                    updates.add(update.substring(0, update.length() - 1));
                }
                line(java, depth, "{");
                emitAtomicStatements(java, depth + 1, atomic, expressions, control.init);
                String condition = control.condition == null ? "" : expressions.condition(control.condition);
                line(java, depth + 1, "for (; " + condition + "; " + String.join(", ", updates) + ") {");
                emitAtomicStatements(java, depth + 2, atomic, expressions, control.body);
                line(java, depth + 1, "}");
                line(java, depth, "}");
            }
            case PICK -> emitCalculationPick(java, depth, atomic, expressions, control);
            case SWITCH -> emitCalculationSwitch(java, depth, atomic, expressions, control);
            case BREAK -> line(java, depth, "break;");
            case CONTINUE -> line(java, depth, "continue;");
            case EMPTY -> { }
            case CASE -> throw unsupported("case outside switch in " + atomic.getFuncName());
        }
    }

    private void emitCalculationPick(StringBuilder java, int depth, SppService atomic, SpringExpressions expressions,
                                     CalculationControl control) throws CompilationException {
        if (control.pickKeys.isEmpty())
            throw unsupported("quantum or unbound collection pick in " + atomic.getFuncName());
        String selected = "$local_" + plainName(control.local.getName());
        String element = "$local_" + CalculationControl.PICK_ELEMENT;
        String matches = "$matches" + queryOrdinal++;
        boolean unique = control.pickMode == CalculationControl.PickMode.ONE;
        var conditions = new ArrayList<String>();
        for (var key : control.pickKeys) {
            conditions.add("Objects.nonNull(" + expressions.value(key.value()) + ")");
            conditions.add("(" + expressions.condition(key.match()) + ")");
        }
        line(java, depth, javaType(control.local) + " " + selected + " = null;");
        if (unique) line(java, depth, "int " + matches + " = 0;");
        line(java, depth, "for (var " + element + " : SppCollections.iterable("
                + expressions.value(control.condition) + ")) {");
        line(java, depth + 1, "if (" + String.join(" && ", conditions) + ") {");
        line(java, depth + 2, selected + " = " + element + ";");
        if (unique) line(java, depth + 2, matches + "++;");
        if (control.pickMode == CalculationControl.PickMode.FIRST) line(java, depth + 2, "break;");
        line(java, depth + 1, "}");
        line(java, depth, "}");
        if (unique) {
            rejectPersistenceIf(java, depth, matches + " == 0", "PICK_MATCH_MISSING");
            rejectPersistenceIf(java, depth, matches + " > 1", "PICK_MATCH_AMBIGUOUS");
        }
    }

    private void emitCalculationSwitch(StringBuilder java, int depth, SppService atomic, SpringExpressions expressions,
                                       CalculationControl control) throws CompilationException {
        String type = control.condition.getReturnType().getName();
        if (!Set.of("String", "int").contains(type))
            throw unsupported("switch on " + type + " in " + atomic.getFuncName());
        line(java, depth, "switch (" + expressions.value(control.condition) + ") {");
        boolean hasDefault = false;
        for (var statement : control.body) {
            var entry = (CalculationControl) statement;
            if (entry.condition == null) {
                line(java, depth + 1, "case null:");
                line(java, depth + 1, "default:");
                hasDefault = true;
            } else if (entry.condition instanceof Literal literal) {
                String label = type.equals("String") ? expressions.value(literal) : literal.getValue();
                if (type.equals("int") && !label.matches("-?(0|[1-9][0-9]*)"))
                    throw unsupported("non-integer switch label in " + atomic.getFuncName());
                line(java, depth + 1, "case " + label + ":");
            } else {
                throw unsupported("nonliteral switch label in " + atomic.getFuncName());
            }
            emitAtomicStatements(java, depth + 2, atomic, expressions, entry.body);
        }
        if (!hasDefault) {
            line(java, depth + 1, "case null:");
            line(java, depth + 1, "default: break;");
        }
        line(java, depth, "}");
    }

    private void emitPrefab(StringBuilder java, SppPrefab prefab) throws CompilationException {
        var parameters = new ArrayList<String>();
        for (var parameter : prefab.getParameters())
            parameters.add("BigDecimal " + identifier(parameter.name()));
        var context = new SppService(prefab.getName());
        context.setFuncName(prefab.getName());
        context.setDeclaringDomain(domain);
        java.append('\n');
        line(java, 1, "static BigDecimal " + identifier(prefab.getName())
                + "(" + String.join(", ", parameters) + ") {");
        line(java, 2, "return " + SpringExpressions.prefabBody(context, prefab) + ";");
        line(java, 1, "}");
    }

    boolean isWebScenario(String name) {
        return domain.getRuleBlock().getWebServiceNames().contains(name);
    }

    String route(String scenario) {
        return project.qualifiesRoutes() ? domain.getName() + "." + scenario : scenario;
    }

    record WebBinding(SppParameter participant, SppField field) { }

    static Map<String, String> fixtureSnapshots(Table table) {
        var snapshots = new LinkedHashMap<String, String>();
        table.columns().stream().filter(SpringDomainEmitter::snapshotColumn)
                .forEach(column -> snapshots.put(column.property(), column.name()));
        if (table.performer() != null) snapshots.put(table.performer().property(), table.performer().column());
        return snapshots;
    }

    Table fixtureTable(String name) {
        return tables.get(name);
    }

    SppService unitService(String name) {
        return domain.getMapsOfClass().values().stream().filter(SppService.class::isInstance)
                .map(SppService.class::cast).filter(SppService::isReal)
                .filter(service -> !(service instanceof SppScenario) && name.equals(service.getFuncName()))
                .findFirst().orElse(null);
    }

    SppScenario namedScenario(String name) {
        return scenarios.stream().filter(scenario -> scenario.getFuncName().equals(name)).findFirst().orElse(null);
    }

    InterfaceDeclarations.Operation webOperation(String name) {
        return scenarios.stream().filter(scenario -> scenario.getFuncName().equals(name)).findFirst()
                .map(InterfaceDeclarations::operation).filter(InterfaceDeclarations.Operation::hasRequestMapping).orElse(null);
    }

    String webPath(String name, InterfaceDeclarations.Operation operation) {
        return operation == null ? "/api/" + route(name) : "/" + domain.getName() + "/" + operation.path();
    }

    WebBinding webBinding(String scenario, String participant, String field) throws CompilationException {
        var service = scenarios.stream().filter(unit -> unit.getFuncName().equals(scenario)).findFirst().orElseThrow();
        for (var parameter : service.getServiceBody().getSppLocalVarList()) {
            if (parameter.getArrayDimension() == 0 && parameter.getType() instanceof SppClass model
                    && (parameter.getParticipantWireName().equalsIgnoreCase(participant) || model.getName().equals(participant))) {
                var member = model.getField(field);
                if (member != null) return new WebBinding(parameter, member);
            }
        }
        throw unsupported("nested or unknown REST projection " + participant + "." + field + " on " + scenario);
    }

    int emitTest(java.nio.file.Path path, com.servpp.lang.antlr.SppTestParser.SuiteContext suite, int index)
            throws IOException, CompilationException {
        return new SpringTestEmitter(project, this, domain, pkg, tables).emit(path, suite, index);
    }

    private static boolean coordinated(SppScenario scenario) {
        var scope = scenario.getScopeItem();
        return scope != null && !scope.isOrderKey() && scenario.isIdempotencyExecutionRequired()
                && !scope.getIdempotencyKeyPaths().isEmpty();
    }

    private String requestPointers(SppScenario scenario, List<String> paths) throws CompilationException {
        var pointers = new ArrayList<String>();
        for (String path : paths) {
            int separator = path.indexOf('.');
            String root = separator < 0 ? path : path.substring(0, separator);
            String fields = separator < 0 ? "" : path.substring(separator);
            var participants = scenario.getServiceBody().getSppLocalVarList();
            var matches = participants.stream().filter(value -> value.getName().equals(root)).toList();
            if (matches.isEmpty())
                matches = participants.stream().filter(value -> value.getType().getName().equals(root)).toList();
            if (matches.size() != 1)
                throw unsupported("unresolved or ambiguous APP request policy fact " + path
                        + " on " + scenario.getFuncName());
            pointers.add(quote(jsonPointer(matches.getFirst().getParticipantWireName() + fields)));
        }
        return "java.util.List.of(" + String.join(", ", pointers) + ")";
    }

    private void emitWeb() throws IOException, CompilationException {
        var exposed = new TreeSet<>(domain.getRuleBlock().getWebServiceNames());
        for (var scenario : scenarios) {
            if (exposed.remove(scenario.getFuncName())) emitController(scenario);
        }
        if (!exposed.isEmpty()) throw unsupported("web exposure " + exposed);
    }

    private void emitController(SppScenario scenario) throws IOException, CompilationException {
        String name = scenario.getFuncName();
        String serviceName = scenarioClass(name);
        String controller = upper(name) + "Controller";
        var bindings = domain.getRuleBlock().getReplyFormats().bindings(domain, scenario);
        var declarations = InterfaceDeclarations.operations(scenario);
        var declaration = declarations.isEmpty() ? null : declarations.getFirst();
        var aliases = declarations.size() < 2 ? List.<InterfaceDeclarations.Operation>of()
                : declarations.subList(1, declarations.size());
        var operation = webOperation(name);
        var header = inputHeader(scenario);
        boolean localized = !bindings.isEmpty();
        boolean coordinates = coordinated(scenario);
        boolean tracesReplay = coordinates && scenario.getTechnicalBindings().stream()
                .anyMatch(binding -> INVOCATION_TRACE_TYPE.equals(binding.implementation().className()));
        if (localized) project.useReplyMessages(domain);
        var java = new StringBuilder("import " + project.basePackage() + ".BusinessException;\n\n").append("""
                import org.springframework.web.bind.annotation.PostMapping;
                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.PathVariable;
                import org.springframework.web.bind.annotation.RequestParam;
                import org.springframework.web.bind.annotation.ResponseStatus;
                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.RequestMethod;
                import java.math.BigDecimal;
                import java.time.LocalDate;
                import org.springframework.web.bind.annotation.RequestBody;
                import org.springframework.web.bind.annotation.RestController;
                """);
        if (header != null) {
            java.append("import ").append(project.basePackage()).append(".WebCallContext;\n");
            java.append("import jakarta.servlet.http.HttpServletRequest;\nimport jakarta.servlet.http.HttpServletResponse;\n");
        }
        if (coordinates) java.append("import ").append(project.basePackage()).append(".RequestCoordinator;\n");
        if (tracesReplay) java.append("import ").append(project.basePackage()).append(".InvocationTrace;\n");
        java.append("""
                import com.fasterxml.jackson.databind.JsonNode;
                import com.fasterxml.jackson.databind.ObjectMapper;
                """);
        if (localized) java.append("import ").append(project.basePackage()).append(".LocalizedReplies;\n")
                .append("import org.springframework.web.bind.annotation.RequestHeader;\n");
        if (operation != null || !aliases.isEmpty()) java.append("""
                import org.springframework.http.ResponseEntity;
                """);
        java.append("\n/** HTTP endpoint for ").append(description(name).toLowerCase(Locale.ROOT)).append(". */\n");
        line(java, 0, "@io.swagger.v3.oas.annotations.tags.Tag(name = "
                + quote(InterfaceDeclarations.tag(scenario, domain.getName())) + ")");
        java.append("@RestController\npublic class ").append(controller).append(" {\n");
        line(java, 1, "private final " + serviceName + " service;");
        line(java, 1, "private final ObjectMapper json;");
        if (localized) line(java, 1, "private final LocalizedReplies replies;");
        if (coordinates) line(java, 1, "private final RequestCoordinator requests;");
        if (tracesReplay) line(java, 1, "private final InvocationTrace $invocationTrace;");
        java.append('\n');
        line(java, 1, "public " + controller + "(" + serviceName + " service"
                + ", ObjectMapper json"
                + (localized ? ", LocalizedReplies replies" : "")
                + (coordinates ? ", RequestCoordinator requests" : "")
                + (tracesReplay ? ", InvocationTrace invocationTrace" : "") + ") {");
        line(java, 2, "this.service = service;");
        line(java, 2, (participantArrays || decimalModels) && (operation != null || !aliases.isEmpty())
                ? "this.json = " + project.basePackage() + ".SppDateJsonWeb.requestMapper(json);" : "this.json = json;");
        if (localized) line(java, 2, "this.replies = replies;");
        if (coordinates) line(java, 2, "this.requests = requests;");
        if (tracesReplay) line(java, 2, "this.$invocationTrace = invocationTrace;");
        line(java, 1, "}");
        java.append('\n');

        String request = serviceName + "." + upper(name) + "Request";
        boolean coordinate = coordinates;
        if (coordinate && (operation != null || header == null || !aliases.isEmpty()))
            throw unsupported("APP request coordination without a technical header on " + name);
        if (operation != null) {
            project.resourcePaths.reserveResourcePath(Objects.toString(operation.method(), "PUT"), webPath(name, operation));
            project.lower(domain.getName() + "." + name, () -> emitProjectedEndpoint(java, scenario, operation, bindings, name, true));
        } else {
            project.useScenarioResponses();
            java.append('\n');
            emitResourceEndpoint(java, scenario, declaration, request, header != null, coordinate, bindings);
            String ingress = header == null ? "" : ", HttpServletRequest http, HttpServletResponse response";
            String replyType = bindings.isEmpty() ? request : "JsonNode";
            String responseType = project.basePackage() + ".ScenarioResponse<" + replyType + ">";
            line(java, 1, "public " + (coordinate ? "JsonNode" : responseType) + " " + name + "(@RequestBody " + request + " request"
                    + ingress + acceptLanguage(bindings) + ") {");
            var accessors = scenario.getServiceBody().getSppLocalVarList().stream()
                    .map(p -> p.getParticipantWireName() + "()").toList();
            String parameters = accessors.stream().map(p -> "request." + p).collect(Collectors.joining(", "));
            if (header != null) {
                line(java, 2, "var context = WebCallContext.from(http, response);");
                line(java, 2, "var header = " + upper(plainName(header.getName())) + ".forWeb(request.appHeader(), "
                        + "context, " + quote(route(name)) + ");");
                String headed = "new " + request + "(" + appendHeader(parameters) + ")";
                if (coordinate) {
                    var scope = scenario.getScopeItem();
                    var defaults = domain.getRuleBlock().getRequestPolicies();
                    var rules = domain.getRuleBlock();
                    String retention = rules.isSystemServiceEnabled("idempotency") && scenario.isUpdateEntry()
                            ? quote(defaults.getOrDefault("requestIdempotencyRetention", "P3D")) : "null";
                    String window = rules.isSystemServiceEnabled("duplicateGuard")
                            ? quote(Objects.requireNonNullElse(scope.getDuplicateWindow(),
                                    defaults.getOrDefault("requestDuplicateWindow", "PT5S"))) : "null";
                    project.requestPolicy(domain, scenario);
                    line(java, 2, "var input = " + headed + ";");
                    line(java, 2, "return requests.execute(context, " + quote(route(name)) + ", input,");
                    line(java, 3, requestPointers(scenario, scope.getIdempotencyKeyPaths()) + ", "
                            + requestPointers(scenario, scope.getIdempotencyFactsPaths()) + ",");
                    line(java, 3, retention + ", " + window + ", () -> dispatch" + upper(name)
                            + "(input" + (bindings.isEmpty() ? "" : ", language") + "),");
                    line(java, 3, !tracesReplay ? "() -> {});"
                            : "() -> " + traceStart(scenario) + ".completed());");
                    line(java, 1, "}");
                    java.append('\n');
                    line(java, 1, "private " + responseType + " dispatch" + upper(name) + "(" + request
                            + " request" + (bindings.isEmpty() ? "" : ", String language") + ") {");
                    line(java, 2, "var header = request.appHeader();");
                } else {
                    line(java, 2, "var input = " + headed + ";");
                }
            }
            String original = "request";
            if (header != null && !coordinate) original = "input";
            String call = header != null && scenarioHooks(scenario)
                    ? "$sppEntry(" + original + ")" : name + "(" + parameters + ")";
            line(java, 2, "return " + project.basePackage() + ".ScenarioResponse.dispatch(" + original + ", "
                    + hasOutputHeader(scenario) + ", " + (coordinate
                    ? request + ".class, () -> service." + call + ", participants -> {" : "() -> {"));
            if (!coordinate) line(java, 3, "var participants = service." + call + ";");
            if (scenarioHooks(scenario) && (header != null || !bindings.isEmpty()))
                line(java, 3, "if (participants == null) return null;");
            if (header != null) {
                String fields = accessors.stream().map(p -> "participants." + p).collect(Collectors.joining(", "));
                line(java, 3, "participants = new " + request + "(" + appendHeader(fields) + ");");
            }
            String participants = bindings.isEmpty() ? "participants" : localizedReply(scenario, "participants", bindings);
            line(java, 3, "return " + participants + ";");
            line(java, 2, "});");
            line(java, 1, "}");
        }
        // Further APP interface blocks on the same scenario: each its own route, handler and projection.
        for (int index = 0; index < aliases.size(); index++) {
            var alias = aliases.get(index);
            String handler = name + "_" + (index + 2);
            project.lower(domain.getName() + "." + handler, () -> {
                if (alias.path() == null || !alias.hasRequestMapping())
                    throw unsupported("additional APP interface block without an explicit path and @payload request on " + name);
                project.resourcePaths.reserveResourcePath(Objects.toString(alias.method(), "PUT"), webPath(name, alias));
                emitProjectedEndpoint(java, scenario, alias, bindings, handler, false);
            });
        }
        java.append("}\n");
        if (operation == null) {
            String envelope = controller + "Envelope";
            line(java, 0, "@RestController");
            line(java, 0, "@io.swagger.v3.oas.annotations.Hidden");
            line(java, 0, "@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = \"spp.web.envelope-enabled\", havingValue = \"true\")");
            line(java, 0, "class " + envelope + " {");
            line(java, 1, "private final " + controller + " controller;");
            line(java, 1, envelope + "(" + controller + " controller) { this.controller = controller; }");
            line(java, 1, "@PostMapping(" + quote("/api/" + route(name)) + ")");
            String replyType = bindings.isEmpty() ? request : "JsonNode";
            String reply = coordinates ? "JsonNode" : project.basePackage() + ".ScenarioResponse<" + replyType + ">";
            String ingress = header == null ? "" : ", HttpServletRequest http, HttpServletResponse response";
            line(java, 1, "public " + reply + " " + name + "(@RequestBody " + request + " request"
                    + ingress + acceptLanguage(bindings) + ") {");
            line(java, 2, "return controller." + name + "(request" + (header == null ? "" : ", http, response")
                    + (localized ? ", language" : "") + ");");
            line(java, 1, "}");
            boolean requestCodes = domain.usesDateTime() || instantModels || dateModels || decimalModels;
            line(java, 1, "@org.springframework.web.bind.annotation.ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)");
            line(java, 1, "public org.springframework.http.ResponseEntity<java.util.Map<String, Object>> unreadable(Exception unreadable) {");
            if (requestCodes) line(java, 2, "String code = " + requestRejections() + ".rejection(unreadable);");
            String code = requestCodes ? "code == null ? \"MALFORMED_REQUEST\" : code" : "\"MALFORMED_REQUEST\"";
            line(java, 2, "return org.springframework.http.ResponseEntity.badRequest().body(java.util.Map.of(\"error\", " + code + "));");
            line(java, 1, "}");
            line(java, 0, "}");
        }
        project.javaFile(pkg, controller, java.toString());
    }

    private ResourceRoutes.FieldUse ruleFieldUse(SppServiceCall call, String participant, String field) throws CompilationException {
        var callee = call.getCallee();
        if (callee == null) return ResourceRoutes.FieldUse.UNUSED;
        var actuals = call.getSppParameterList();
        var formals = callee.getServiceBody().getSppLocalVarList();
        for (int index = 0; index < actuals.size(); index++) {
            String actual = actuals.get(index).getName();
            if (!actual.equals(participant) && !actual.startsWith(participant + ".")) continue;
            if (!actual.equals(participant) || !atomicBodies.containsKey(callee)
                    || !call.getSharedPlayerBindings().isEmpty() || index >= formals.size()
                    || callee.hasLocalServiceBinding()) return ResourceRoutes.FieldUse.INPUT;
            String receiver = variable(formals.get(index).getName());
            String getter = receiver + ".get" + upper(field) + "()";
            String setter = receiver + ".set" + upper(field) + "(";
            var wholeParticipant = Pattern.compile("(?<![\\w$.])"
                    + Pattern.quote(receiver) + "(?![\\w$.])");
            for (String line : atomicBodies.get(callee).lines().toList()) {
                if (line.contains(getter) || wholeParticipant.matcher(line).find()) return ResourceRoutes.FieldUse.INPUT;
                if (line.contains(setter)) {
                    // Only a direct assignment at the rule's outermost level is guaranteed.
                    return line.startsWith("        " + setter) ? ResourceRoutes.FieldUse.INITIALIZED : ResourceRoutes.FieldUse.INPUT;
                }
            }
        }
        return ResourceRoutes.FieldUse.UNUSED;
    }

    private void emitResourceEndpoint(StringBuilder java, SppScenario scenario, InterfaceDeclarations.Operation override,
                                      String serviceRequest, boolean hasHeader, boolean coordinates, List<ReplyFormats.Binding> bindings)
            throws CompilationException {
        var endpoint = new ResourceRoutes(domain, model -> {
            var table = tables.get(model);
            return table == null ? null : table.keys().stream().map(Column::property).toList();
        }, project.resourcePaths, this::ruleFieldUse).derive(scenario, override);
        var projection = override == null ? List.<InterfaceDeclarations.ResponseEntry>of() : override.response();
        var records = new HashSet<String>();
        emitResourceHandler(java, scenario, endpoint, serviceRequest, hasHeader, coordinates, bindings, projection, false, records);
        if (endpoint.legacyGet() != null)
            emitResourceHandler(java, scenario, endpoint.legacyGet(), serviceRequest, hasHeader, coordinates, bindings, projection, true, records);
        emitResourceErrors(java);
    }

    private void emitResourceHandler(StringBuilder java, SppScenario scenario, ResourceRoutes.Endpoint endpoint,
                                     String serviceRequest, boolean hasHeader, boolean coordinates,
                                     List<ReplyFormats.Binding> bindings, List<InterfaceDeclarations.ResponseEntry> projection,
                                     boolean legacy, Set<String> records) throws CompilationException {
        boolean localized = !bindings.isEmpty();
        boolean projected = !projection.isEmpty();
        var participants = scenario.getServiceBody().getSppLocalVarList();
        String scenarioName = scenario.getFuncName();
        String method = endpoint.method();
        String path = endpoint.path();
        boolean createsRoot = endpoint.createsRoot();
        boolean queryParameters = endpoint.queryParameters();
        var pathFacts = endpoint.pathFacts();
        var input = endpoint.input();
        var response = endpoint.response();
        String prefix = upper(scenarioName);
        String requestType = prefix + "Request";
        String replyType = projected ? "JsonNode" : prefix + "Response";
        if (!queryParameters && !input.isEmpty())
            requestType = emitResourceRecord(java, requestType, input, endpoint.requiredInputs(), endpoint.pathSources(),
                    records, participant -> null);
        if (legacy) line(java, 1, "@io.swagger.v3.oas.annotations.Hidden");
        else {
            if (!projected) replyType = emitResourceRecord(java, replyType, response, null, Set.of(), records,
                    this::standsFor);
            emitOperation(java, scenario, createsRoot && method.equals("POST") ? 201 : 200, false);
        }
        String mapping = switch (method) {
            case "GET" -> "@GetMapping(";
            case "POST" -> "@PostMapping(";
            default -> "@RequestMapping(method = RequestMethod." + method + ", path = ";
        };
        line(java, 1, mapping + quote(path) + ")");
        if (createsRoot && method.equals("POST")) line(java, 1, "@ResponseStatus(org.springframework.http.HttpStatus.CREATED)");
        var args = new ArrayList<String>();
        // A key reached through a reference binds like any key; its field is the leaf (membershipNumber).
        for (var fact : pathFacts) args.add((fact.field().apiDescription() == null ? ""
                : "@io.swagger.v3.oas.annotations.Parameter(description = " + quote(fact.field().apiDescription()) + ") ")
                + "@PathVariable(" + quote(fact.name()) + ") " + parameterType(fact) + " $" + fact.name());
        if (queryParameters) {
            for (var fact : input) args.add("@RequestParam(name = " + quote(fact.name())
                    + ", required = false) " + parameterType(fact) + " $" + fact.name());
        } else if (!input.isEmpty()) args.add("@RequestBody " + requestType + " body");
        if (hasHeader && (!localized || coordinates)) {
            args.add("HttpServletRequest http");
            args.add("HttpServletResponse response");
        }
        if (localized && (projected || hasHeader && coordinates))
            args.add("@RequestHeader(name = \"Accept-Language\", required = false) String language");
        line(java, 1, "public " + replyType + " " + identifier(scenarioName) + (legacy ? "LegacyGet(" : "Rest(") + String.join(", ", args) + ") {");
        var callArguments = new ArrayList<String>();
        for (var participant : participants) {
            String local = "$" + variable(participant.getName()) + "_model";
            if (participant.getArrayDimension() == 0 && participant.getType() instanceof SppClass model
                    && model.getType() != null) {
                String type = javaType(participant);
                String part = "body." + participant.getParticipantWireName() + "()";
                boolean fromBody = !queryParameters && input.stream().anyMatch(f -> f.participant() == participant);
                String modelValue = fromBody ? part + " == null ? new " + type + "() : json.convertValue("
                        + part + ", " + type + ".class)" : "new " + type + "()";
                line(java, 2, "var " + local + " = " + modelValue + ";");
                for (var fact : pathFacts)
                    if (fact.participant() == participant && fact.through().isEmpty())
                        line(java, 2, local + ".set" + upper(fact.field().getName()) + "(" + parameterValue(fact) + ");");
                if (queryParameters) for (var fact : input)
                    if (fact.participant() == participant)
                        line(java, 2, local + ".set" + upper(fact.field().getName()) + "(" + parameterValue(fact) + ");");
                // Written last, so the path wins over the same fact in the body or the query.
                for (var fact : pathFacts) {
                    if (fact.participant() != participant || fact.through().isEmpty()) continue;
                    String owner = local;
                    for (var step : fact.through()) {
                        String value = owner + ".get" + upper(step.getName()) + "()";
                        line(java, 2, "if (" + value + " == null) " + owner + ".set" + upper(step.getName())
                                + "(new " + javaType(step) + "());");
                        owner = value;
                    }
                    line(java, 2, owner + ".set" + upper(fact.field().getName()) + "(" + parameterValue(fact) + ");");
                }
                callArguments.add(local);
            } else {
                var fact = input.stream().filter(field -> field.participant() == participant).findFirst().orElse(null);
                if (fact == null) callArguments.add("null");
                else if (queryParameters) callArguments.add(parameterValue(fact));
                else {
                    String value = "body." + participant.getParticipantWireName() + "()";
                    if (participant.getType() instanceof SppClass model && model.getType() != null)
                        value = "json.convertValue(" + value + ", new com.fasterxml.jackson.core.type.TypeReference<"
                                + fact.type() + ">() {})";
                    callArguments.add(value);
                }
            }
        }
        String arguments = String.join(", ", callArguments);
        if (hasHeader && (!localized || coordinates)) {
            line(java, 2, "var outcome = " + scenarioName + "(new " + serviceRequest + "("
                    + (arguments.isEmpty() ? "" : arguments + ", ") + "null), http, response"
                    + (localized ? ", language" : "") + ");");
            if (coordinates) line(java, 2, "var result = json.convertValue(outcome.path(\"participants\"), "
                    + serviceRequest + ".class);");
            else line(java, 2, "var result = outcome.participants();");
        } else line(java, 2, "var result = service." + scenarioName + "(" + arguments + ");");
        if (scenarioHooks(scenario)) line(java, 2, "if (result == null) return null;");
        if (scenario.isUsesSystemResult()) {
            for (var participant : participants) {
                if (participant.getArrayDimension() != 0 || !(participant.getType() instanceof SppClass model)) continue;
                var resultInfo = model.getField("resultInfo");
                if (resultInfo == null || !resultInfo.isSystemResult()) continue;
                String resultInfoPath = getter("result." + participant.getParticipantWireName() + "()", "resultInfo");
                line(java, 2, "if (" + resultInfoPath + " != null && \"FAILED\".equals(" + resultInfoPath + ".getStatus())) {");
                line(java, 3, "var failure = " + resultInfoPath + ".getFailure();");
                line(java, 3, "throw new BusinessException(failure == null ? \"TRANSACTION_FAILED\" : failure.getCode());");
                line(java, 2, "}");
            }
        }
        if (projected) {
            emitResponseProjection(java, 2, scenario, projection, bindings);
            line(java, 2, "return $response;");
            line(java, 1, "}");
            return;
        }
        var replyArguments = new ArrayList<String>();
        for (var group : ResourceRoutes.byParticipant(response).entrySet()) {
            String role = group.getKey().getParticipantWireName();
            String value = "result." + role + "()";
            var facts = group.getValue();
            if (facts.getFirst().field() != null) {
                value = "new " + replyType + upper(role) + "(" + facts.stream()
                        .map(fact -> getter("result." + role + "()", fact.field().getName()))
                        .collect(Collectors.joining(", "))
                        + (standsFor(group.getKey()) == null ? "" : ", result." + role + "()") + ")";
            }
            replyArguments.add(value);
        }
        line(java, 2, "return new " + replyType + "(" + String.join(", ", replyArguments) + ");");
        line(java, 1, "}");
    }

    private void emitMalformedRequest(StringBuilder java, Map<String, Integer> statuses, int fallback) {
        line(java, 1, "@org.springframework.web.bind.annotation.ExceptionHandler({"
                + "org.springframework.http.converter.HttpMessageNotReadableException.class, "
                + "org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})");
        if (domain.usesDateTime() || instantModels || dateModels || decimalModels) {
            // Preserve business rejections wrapped by the request decoder.
            line(java, 1, "public org.springframework.http.ProblemDetail malformedRequest(Exception unreadable) {");
            line(java, 2, "String code = " + requestRejections() + ".rejection(unreadable);");
            if (statuses.isEmpty() && fallback == 400) {
                line(java, 2, "return code == null ? " + project.basePackage() + ".RestProblems.rejection(400, \"MALFORMED_REQUEST\")");
                line(java, 3, ": " + project.basePackage() + ".RestProblems.rejection(" + project.basePackage() + ".RestProblems.status(code, 0), code);");
            } else {
                line(java, 2, "if (code == null) return malformedRequest();");
                emitRejectionStatus(java, 2, statuses, Integer.toString(fallback));
                line(java, 2, "return " + project.basePackage() + ".RestProblems.rejection(status, code);");
            }
            line(java, 1, "}");
            line(java, 1, "public org.springframework.http.ProblemDetail malformedRequest() {");
            line(java, 2, "return " + project.basePackage() + ".RestProblems.rejection(400, \"MALFORMED_REQUEST\");");
            line(java, 1, "}");
            return;
        }
        line(java, 1, "public org.springframework.http.ProblemDetail malformedRequest() {");
        line(java, 2, "return " + project.basePackage() + ".RestProblems.rejection(400, \"MALFORMED_REQUEST\");");
        line(java, 1, "}");
    }

    private void emitResourceErrors(StringBuilder java) {
        var statuses = InterfaceDeclarations.rejectionStatuses(domain);
        Integer fallback = InterfaceDeclarations.fallbackStatus(domain);
        statuses.values().removeIf(status -> status < 400 || status >= 500);
        if (fallback != null && (fallback < 400 || fallback >= 500)) fallback = null;
        emitMalformedRequest(java, statuses, Objects.requireNonNullElse(fallback, 400));
        line(java, 1, "@org.springframework.web.bind.annotation.ExceptionHandler(BusinessException.class)");
        line(java, 1, "public org.springframework.http.ProblemDetail rejection(BusinessException rejected) {");
        line(java, 2, "String code = rejected.getMessage();");
        String defaultStatus = project.basePackage() + ".RestProblems.status(code, " + Objects.requireNonNullElse(fallback, 0) + ")";
        if (statuses.isEmpty()) {
            line(java, 2, "return " + project.basePackage() + ".RestProblems.rejection(" + defaultStatus + ", code);");
            line(java, 1, "}");
            return;
        }
        emitRejectionStatus(java, 2, statuses, defaultStatus);
        line(java, 2, "return " + project.basePackage() + ".RestProblems.rejection(status, code);");
        line(java, 1, "}");
    }

    private void emitRejectionStatus(StringBuilder java, int depth, Map<String, Integer> statuses, String defaultStatus) {
        if (statuses.isEmpty()) {
            line(java, depth, "int status = " + defaultStatus + ";");
            return;
        }
        line(java, depth, "int status = switch (code) {");
        statuses.forEach((code, status) -> line(java, depth + 1, "case " + quote(code) + " -> " + status + ";"));
        line(java, depth + 1, "default -> " + defaultStatus + ";");
        line(java, depth, "};");
    }

    private void emitOperation(StringBuilder java, SppScenario scenario, int success, boolean projected) {
        var statuses = InterfaceDeclarations.rejectionStatuses(domain);
        Integer fallback = InterfaceDeclarations.fallbackStatus(domain);
        if (projected) fallback = Objects.requireNonNullElse(fallback, 400);
        else {
            statuses.values().removeIf(status -> status < 400 || status >= 500);
            if (fallback != null && (fallback < 400 || fallback >= 500)) fallback = null;
        }
        var errors = ApiRejections.responses(scenario, statuses, fallback);
        errors.computeIfAbsent(400, ignored -> new TreeSet<>()).add("MALFORMED_REQUEST");
        String annotation = "io.swagger.v3.oas.annotations.";
        String response = "@" + annotation + "responses.ApiResponse(";
        line(java, 1, response + "responseCode = " + quote(Integer.toString(success))
                + ", description = " + quote(success == 201 ? "Created" : "OK") + ", useReturnTypeSchema = true)");
        errors.forEach((status, codes) -> {
            String description = codes.isEmpty() ? "Business rejection" : String.join(", ", codes);
            line(java, 1, response + "responseCode = " + quote(status.toString()) + ", description = " + quote(description)
                    + ", content = @" + annotation + "media.Content(mediaType = \"application/problem+json\", schema = @"
                    + annotation + "media.Schema(implementation = " + project.basePackage() + ".RestProblems.Problem.class)))");
        });

        String text = scenario.getDocumentation();
        line(java, 1, "@io.swagger.v3.oas.annotations.Operation(summary = " + quote(description(scenario.getFuncName()))
                + (text == null ? "" : ", description = " + quote(text)) + ")");
    }

    private static String schema(SppField field, boolean required) {
        String annotation = "io.swagger.v3.oas.annotations.media.Schema";
        String text = field == null ? null : field.apiDescription();
        String property = "@" + annotation + "(requiredMode = " + annotation + ".RequiredMode."
                + (required ? "REQUIRED" : "NOT_REQUIRED") + (text == null ? "" : ", description = " + quote(text)) + ")";
        if (field == null || field.getArrayDimension() == 0) return property + " ";
        if (field.isParticipantCollection()) return property + " ";
        return "@io.swagger.v3.oas.annotations.media.ArraySchema(arraySchema = " + property
                + ", schema = @" + annotation + "(nullable = true)) ";
    }

    private String decimalAnnotation(SppParameter field) {
        var dimensions = field.requestDecimalDimensions();
        if (dimensions == null) return "";
        return "@" + project.basePackage() + ".SppDateJsonWeb.Decimal(precision = "
                + dimensions[0] + ", scale = " + dimensions[1] + ", mode = java.math.RoundingMode."
                + field.roundingModeOrDown() + ")";
    }

    private String requestAnnotations(SppParameter parameter) {
        String decimal = decimalAnnotation(parameter);
        return decimal.isEmpty() ? participantItems(parameter) : decimal + " ";
    }

    private static String participantItems(SppParameter parameter) {
        return parameter.isParticipantCollection()
                ? "@com.fasterxml.jackson.annotation.JsonSetter(contentNulls = com.fasterxml.jackson.annotation.Nulls.FAIL) " : "";
    }

    // Emit context-specific record shapes so the same model can have different required facts per route.
    /**
     * The interface a reply record of the participant implements when the participant can reach a reference cycle
     * (SppReferenceCycles.StandsFor): the record lists the participant's facts, and the reply cut must see the
     * participant itself on the output path. Null for every other participant.
     */
    private String standsFor(SppParameter participant) {
        return project.referenceCycles() && participant.getType() instanceof SppClass model && model.getType() != null
                && com.servpp.generator.openapi.OpenApiGenerator.reachesReferenceCycle(model)
                ? project.basePackage() + ".SppReferenceCycles.StandsFor" : null;
    }

    // {@code records} holds the record names already used in the controller; the final name is returned.
    private String emitResourceRecord(StringBuilder java, String name, List<RestFact> projection,
                                      Set<String> requiredInputs, Set<String> excluded, Set<String> records,
                                      java.util.function.Function<SppParameter, String> standsFor)
            throws CompilationException {
        name = recordName(records, name);
        boolean request = requiredInputs != null;
        var components = new ArrayList<String>();
        for (var group : ResourceRoutes.byParticipant(projection).entrySet()) {
            String role = identifier(group.getKey().getParticipantWireName());
            var facts = group.getValue();
            String type = facts.getFirst().type();
            if (facts.getFirst().field() != null) {
                type = recordName(records, name + upper(role));
                var members = new ArrayList<String>();
                for (var fact : facts) {
                    var field = fact.field();
                    String memberType = request ? requestType(java, type + upper(field.getName()), field,
                            fact.sourcePath(), requiredInputs, excluded, records, new HashSet<>()) : fact.type();
                    members.add((request ? requestAnnotations(field) : "") + schema(field, request ? fact.required() : !field.isNullableNumeric())
                            + recordJson(memberType, request && field.getArrayDimension() > 0)
                            + memberType + " " + identifier(field.getName()));
                }
                String stands = standsFor.apply(group.getKey());
                if (stands != null) members.add("@com.fasterxml.jackson.annotation.JsonIgnore "
                        + "@io.swagger.v3.oas.annotations.media.Schema(hidden = true) Object sppStandsFor");
                line(java, 1, "public record " + type + "(" + String.join(", ", members) + ")"
                        + (stands == null ? "" : " implements " + stands) + " {}");
            } else if (request) {
                type = requestType(java, name + upper(role), group.getKey(),
                        facts.getFirst().sourcePath(), requiredInputs, excluded, records, new HashSet<>());
            }
            String items = request && facts.getFirst().field() == null ? participantItems(group.getKey()) : "";
            components.add(items + schema(null, !request || facts.stream().anyMatch(RestFact::required))
                    + recordJson(type, false) + type + " " + role);
        }
        line(java, 1, "public record " + name + "(" + String.join(", ", components) + ") {}");
        return name;
    }

    /** A record name not yet used in the controller: the field cart.lines and the participant cartLines both want
     *  ...CartLines, so the later one gets a number. */
    private static String recordName(Set<String> records, String wanted) {
        String name = wanted;
        for (int suffix = 2; !records.add(name); suffix++) name = wanted + suffix;
        return name;
    }

    /** {@code excluded}: facts the path supplies (cart.buyer.membershipNumber); they are not request members. */
    private String requestType(StringBuilder java, String name, SppParameter parameter, String path,
                               Set<String> inputs, Set<String> excluded, Set<String> records,
                               Set<SppClass> ancestors) throws CompilationException {
        if (!(parameter.getType() instanceof SppClass model) || model.getType() == null || !ancestors.add(model))
            return qualifiedType(parameter);
        name = recordName(records, name);
        var members = new ArrayList<String>();
        for (var field : model.getSppFieldList()) {
            if (field.isSyntheticRolePerformer()) continue;
            String memberPath = path + "." + field.getName();
            if (excluded.contains(memberPath)) continue;
            String type = requestType(java, name + upper(field.getName()), field, memberPath, inputs, excluded, records, ancestors);
            String wireName = field.getName();
            String property = javaName(wireName);
            boolean renamed = !wireName.equals(property) || Set.of("clone", "finalize", "getClass", "hashCode",
                    "notify", "notifyAll", "toString", "wait").contains(property);
            String jsonName = renamed ? "@com.fasterxml.jackson.annotation.JsonProperty(" + quote(wireName) + ") " : "";
            members.add(requestAnnotations(field) + schema(field, ParticipantFactFlow.requires(inputs, memberPath, field))
                    + jsonName + recordJson(type, field.getArrayDimension() > 0) + type + " "
                    + (renamed ? "$request_" + wireName : property));
        }
        line(java, 1, "public record " + name + "(" + String.join(", ", members) + ") {}");
        ancestors.remove(model);
        return parameter.isParticipantCollection() ? "java.util.List<" + name + ">" : name + parameter.getArrayString();
    }

    /**
     * The strict DateTime JSON of a derived REST record component (request or response): strict UTC text in
     * (SPP_DATETIME_INVALID), canonical text out, on a DateTime and on every element of a DateTime[]. Empty for any
     * other type, so a project without DateTime is unchanged.
     */
    private String recordJson(String type, boolean requestCollection) {
        String using = switch (type) {
            case "java.time.Instant" -> "using";
            case "java.time.Instant[]", "java.util.List<java.time.Instant>" -> "contentUsing";
            default -> null;
        };
        String collection = requestCollection ? "using = " + project.basePackage() + ".SppParticipants.RequestCollection.class" : "";
        String deserialize = "@com.fasterxml.jackson.databind.annotation.JsonDeserialize(";
        if (using == null) return requestCollection ? deserialize + collection + ") " : "";
        instantHelper();
        return "@com.fasterxml.jackson.databind.annotation.JsonSerialize(" + using + " = " + project.basePackage()
                + ".SppDateTimes.Writer.class) " + deserialize + (requestCollection ? collection + ", " : "")
                + using + " = " + project.basePackage() + ".SppDateTimes.Reader.class) ";
    }

    /** A path or query DateTime arrives as text and is read with the strict rule; any other fact keeps its type. */
    private String parameterType(RestFact fact) throws CompilationException {
        return "java.time.Instant".equals(fact.type()) || dateType(fact.type()) ? "String" : fact.type();
    }

    private static boolean dateType(String type) { return "java.time.LocalDate".equals(type) || "LocalDate".equals(type); }

    private String parameterValue(RestFact fact) throws CompilationException {
        String raw = "$" + fact.name();
        if (dateType(fact.type())) {
            dateHelpers();
            return project.basePackage() + ".SppDateJson.parse(" + raw + ")";
        }
        if (!"java.time.Instant".equals(fact.type())) return raw;
        instantHelper();
        return "(" + raw + " == null ? null : " + project.basePackage() + ".SppDateTimes.parse(" + raw + "))";
    }

    private static String appendHeader(String parameters) {
        return parameters.isEmpty() ? "header" : parameters + ", header";
    }

    private static String acceptLanguage(List<ReplyFormats.Binding> bindings) {
        return bindings.isEmpty() ? "" : ", @RequestHeader(name = \"Accept-Language\", required = false) String language";
    }

    private String localizedReply(SppScenario scenario, String participants, List<ReplyFormats.Binding> bindings)
            throws CompilationException {
        return renderReply(scenario, "json.valueToTree(" + participants + ")", bindings);
    }

    private String renderReply(SppScenario scenario, String facts, List<ReplyFormats.Binding> bindings)
            throws CompilationException {
        var rules = domain.getRuleBlock();
        String fallback = Objects.requireNonNullElse(rules.getDefaultLocale(), "en-US");
        var layout = new ArrayList<String>();
        for (var binding : bindings) {
            var arguments = new ArrayList<String>();
            for (var entry : binding.arguments().entrySet())
                arguments.add("java.util.Map.entry(" + quote(entry.getKey()) + ", " + replyFact(scenario, entry.getValue()) + ")");
            layout.add("new LocalizedReplies.Binding(" + quote(replyPath(scenario, binding.target())) + ", "
                    + (binding.key() == null ? "null" : quote(binding.key())) + ", " + replyFact(scenario, binding.source())
                    + ", java.util.Map.ofEntries(" + String.join(", ", arguments) + "))");
        }
        return "replies.render(" + facts + ", " + quote(domain.getName()) + ", language, "
                + quote(fallback) + ", java.util.List.of("
                + rules.getSupportedLocales().stream().map(SpringDomainEmitter::quote).collect(Collectors.joining(", "))
                + "), java.util.List.of(" + String.join(", ", layout) + "))";
    }

    private String replyFact(SppScenario scenario, ReplyFormats.Fact fact) throws CompilationException {
        if (fact == null) return "null";
        return "new LocalizedReplies.Fact(" + quote(replyPath(scenario, fact.path())) + ", "
                + (fact.label() == null ? "null" : quote(fact.label().getName())) + ", " + fact.date() + ")";
    }

    private String replyPath(SppScenario scenario, String path) throws CompilationException {
        int separator = path.indexOf('.');
        String root = separator < 0 ? path : path.substring(0, separator);
        for (var participant : scenario.getServiceBody().getSppLocalVarList()) {
            if (participant.getName().equalsIgnoreCase(root) || participant.getParticipantWireName().equalsIgnoreCase(root)
                    || participant.getType().getName().equals(root))
                return jsonPointer(participant.getParticipantWireName() + (separator < 0 ? "" : path.substring(separator)));
        }
        throw unsupported("localized reply participant " + root + " on " + scenario.getFuncName());
    }

    int startupCount() {
        return domain.getRuleBlock().getWebStartupNames().size();
    }

    private void emitStartup() throws IOException, CompilationException {
        var names = domain.getRuleBlock().getWebStartupNames();
        if (names.isEmpty()) return;
        int index = 0;
        for (String name : names) emitStartup(name, index++);
    }

    private void emitStartup(String name, int index) throws IOException, CompilationException {
        String type = upper(name) + "Startup";
        String serviceName = scenarioClass(name);
        var java = new StringBuilder("""
                import org.springframework.boot.ApplicationArguments;
                import org.springframework.boot.ApplicationRunner;
                import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
                import org.springframework.core.annotation.Order;
                import org.springframework.stereotype.Component;

                @Component
                @ConditionalOnProperty(name = "spp.web-startup.enabled", matchIfMissing = true)
                """);
        line(java, 0, "@Order(" + project.startupOrder(domain.getName(), index) + ")");
        line(java, 0, "public class " + type + " implements ApplicationRunner {");
        line(java, 1, "private final " + serviceName + " service;");
        line(java, 1, "public " + type + "(" + serviceName + " service) { this.service = service; }");
        line(java, 1, "@Override");
        line(java, 1, "public void run(ApplicationArguments args) {");
        {
            var scenario = scenarios.stream().filter(candidate -> candidate.getFuncName().equals(name)).findFirst()
                    .orElseThrow(() -> unsupported("APP startup target " + name));
            var arguments = new ArrayList<String>();
            for (var parameter : scenario.getServiceBody().getSppLocalVarList()) {
                if (parameter.isParticipantCollection()) arguments.add("new java.util.ArrayList<>()");
                else if (parameter.getArrayDimension() == 0 && parameter.getType() instanceof SppClass model && model.getType() != null)
                    arguments.add("new " + javaType(parameter) + "()");
                else throw unsupported("non-participant APP startup parameter on " + name);
            }
            line(java, 2, "service." + name + "(" + String.join(", ", arguments) + ");");
        }
        line(java, 1, "}");
        line(java, 0, "}");
        project.javaFile(pkg, type, java.toString());
    }

    private void emitProjectedEndpoint(StringBuilder java, SppScenario scenario, InterfaceDeclarations.Operation operation,
                                       List<ReplyFormats.Binding> bindings, String handler, boolean malformedHandler)
            throws CompilationException {
        String name = scenario.getFuncName();
        if (operation.path() == null || !operation.hasRequestMapping())
            throw unsupported("REST declaration without an explicit path and request mapping on " + name);
        String method = Objects.toString(operation.method(), "PUT");
        java.append('\n');
        emitOperation(java, scenario, 200, true);
        line(java, 1, "@RequestMapping(method = RequestMethod." + method + ", path = " + quote(webPath(name, operation)) + ")");
        if (!handler.equals(name)) line(java, 1, "@io.swagger.v3.oas.annotations.tags.Tag(name = "
                + quote(InterfaceDeclarations.tag(scenario, operation, domain.getName())) + ")");
        line(java, 1, "public ResponseEntity<?> " + handler + "(@PathVariable java.util.Map<String, String> path,");
        line(java, 2, "@RequestParam java.util.Map<String, String> query, @RequestBody(required = false) JsonNode body"
                + acceptLanguage(bindings) + ") {");
        line(java, 2, "try {");
        var parameters = scenario.getServiceBody().getSppLocalVarList();
        for (var parameter : parameters) {
            if (!(parameter.getType() instanceof SppClass model) || model.getType() == null)
                throw unsupported("scalar REST participant on " + name);
            if (parameter.isParticipantCollection()) {
                // A collection participant is filled by the scenario itself (find ... into); the route starts it empty.
                line(java, 3, javaType(parameter) + " $" + variable(parameter.getName()) + " = new java.util.ArrayList<>();");
                continue;
            }
            if (parameter.getArrayDimension() != 0) throw unsupported("array REST participant on " + name);
            line(java, 3, "var $" + variable(parameter.getName()) + " = new " + javaType(parameter) + "();");
        }
        int nextValue = 0;
        boolean decodesJson = false;
        for (var input : operation.request()) {
            var target = webBinding(name, input.participant(), input.field());
            var type = target.field();
            String value = "$value" + nextValue++;
            String source = switch (input.kind()) {
                case "body" -> "body == null ? null : body.at(" + quote(jsonPointer(input.name())) + ")";
                case "path", "query" -> input.kind() + ".get(" + quote(input.name()) + ")";
                case "generate" -> "java.util.UUID.randomUUID().toString()";
                default -> throw unsupported("REST input source " + input.kind() + " on " + name);
            };
            line(java, 3, "var " + value + " = " + source + ";");
            boolean body = input.kind().equals("body");
            String present = value + " != null";
            if (body) {
                present += " && !" + value + ".isMissingNode()";
                if (type.getArrayDimension() == 0) present += " && !" + value + ".isNull()";
            }
            line(java, 3, "if (" + present + ") {");
            String decoded = value;
            String fieldType = qualifiedType(type);
            if (fieldType.equals("java.time.Instant")) {
                // a DateTime: the strict UTC text, whatever the source; anything else rejects with SPP_DATETIME_INVALID
                instantHelper();
                decoded = project.basePackage() + ".SppDateTimes.parse(" + (body ? value + ".isTextual() ? " + value
                        + ".textValue() : " + value + ".toString()" : value) + ")";
            } else if (dateType(fieldType)) {
                // a Date: the strict YYYY-MM-DD text, whatever the source; anything else rejects with SPP_DATE_INVALID
                dateHelpers();
                decoded = project.basePackage() + ".SppDateJson.parse(" + (body ? value + ".isTextual() ? " + value
                        + ".textValue() : " + value + ".toString()" : value) + ")";
            } else if (body || !fieldType.equals("String")) {
                decodesJson = true;
                String node = body ? value : "json.getNodeFactory().textNode(" + value + ")";
                String targetType = type.isParticipantCollection()
                        ? "new com.fasterxml.jackson.core.type.TypeReference<" + fieldType + ">() {}" : fieldType + ".class";
                decoded = "json.readValue(" + node + ".traverse(json), " + targetType + ")";
                if (type.isParticipantCollection()) {
                    line(java, 4, "var " + value + "Items = " + decoded + ";");
                    line(java, 4, "if (" + value + "Items != null && " + value
                            + "Items.contains(null)) throw new java.io.IOException(\"Null participant element\");");
                    decoded = value + "Items";
                }
                if (body) decoded = switch (fieldType) {
                    case "String" -> value + ".isTextual() ? " + value + ".textValue() : " + decoded;
                    case "Boolean" -> value + ".isBoolean() ? Boolean.valueOf(" + value + ".booleanValue()) : " + decoded;
                    case "Integer" -> value + ".isInt() ? Integer.valueOf(" + value + ".intValue()) : " + decoded;
                    case "Long" -> value + ".isIntegralNumber() && " + value + ".canConvertToLong() ? Long.valueOf(" + value + ".longValue()) : " + decoded;
                    case "java.math.BigDecimal" -> value + ".isBigDecimal() ? " + value + ".decimalValue() : " + decoded;
                    default -> decoded;
                };
            }
            String decimal = type.javaRequestDecimalArguments();
            if (decimal != null) {
                String helper = project.basePackage() + ".SppMath.specification(";
                decoded = type.getArrayDimension() == 0 ? helper + decoded + ", " + decimal + ")"
                        : decoded + ".stream().map(item -> " + helper + "item, " + decimal + ")).collect(java.util.stream.Collectors.toList())";
            }
            line(java, 4, "$" + variable(target.participant().getName()) + ".set" + upper(type.getName()) + "(" + decoded + ");");
            line(java, 3, "}");
        }
        var arguments = new ArrayList<String>();
        for (var parameter : parameters) arguments.add("$" + variable(parameter.getName()));
        line(java, 3, "var result = service." + name + "(" + String.join(", ", arguments) + ");");
        if (scenarioHooks(scenario)) line(java, 3, "if (result == null) return ResponseEntity.ok().build();");
        if (operation.response().isEmpty()) {
            line(java, 3, "return ResponseEntity.ok(" + (bindings.isEmpty() ? "result" : localizedReply(scenario, "result", bindings)) + ");");
        } else {
            emitResponseProjection(java, 3, scenario, operation.response(), bindings);
            line(java, 3, "return ResponseEntity.ok($response);");
        }
        line(java, 2, "} catch (BusinessException rejected) {");
        var statuses = InterfaceDeclarations.rejectionStatuses(domain);
        int fallback = Objects.requireNonNullElse(InterfaceDeclarations.fallbackStatus(domain), 400);
        line(java, 3, "String code = rejected.getMessage();");
        emitRejectionStatus(java, 3, statuses, Integer.toString(fallback));
        line(java, 3, "return ResponseEntity.status(status).contentType(org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON)"
                + ".body(" + project.basePackage() + ".RestProblems.rejection(status, code));");
        if (decodesJson) {
            line(java, 2, "} catch (java.io.IOException invalid) {");
            String malformed = decimalModels || domain.usesDateTime() || instantModels || dateModels
                    ? "malformedRequest(invalid)" : "malformedRequest()";
            line(java, 3, "return ResponseEntity.badRequest().contentType(org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON)"
                    + ".body(" + malformed + ");");
        }
        line(java, 2, "}");
        line(java, 1, "}");
        if (malformedHandler) emitMalformedRequest(java, statuses, fallback);
    }

    private void emitResponseProjection(StringBuilder java, int depth, SppScenario scenario,
                                        List<InterfaceDeclarations.ResponseEntry> outputs,
                                        List<ReplyFormats.Binding> bindings) throws CompilationException {
        var selected = new LinkedHashSet<String>();
        for (var output : outputs) selected.add(replyPath(scenario, output.participant() + "." + output.field()));
        var formats = new ArrayList<ReplyFormats.Binding>();
        var facts = new LinkedHashSet<String>();
        for (var binding : bindings) {
            if (!selected.contains(replyPath(scenario, binding.target()))) continue;
            formats.add(binding);
            facts.add(binding.target());
            if (binding.source() != null) facts.add(binding.source().path());
            for (var fact : binding.arguments().values()) facts.add(fact.path());
        }
        var rendered = new LinkedHashSet<String>();
        if (!formats.isEmpty()) {
            line(java, depth, "var formatFacts = json.createObjectNode();");
            int index = 0;
            for (String fact : facts) {
                String pointer = replyPath(scenario, fact);
                if (!rendered.add(pointer)) continue;
                String value = "$fact" + index++;
                line(java, depth, "var " + value + " = " + replyGetter(scenario, fact) + ";");
                boolean instant = "java.time.Instant".equals(qualifiedType(replyAccess(scenario, fact).field()));
                line(java, depth, "if (" + value + " != null) " + replyOwner("formatFacts", pointer)
                        + (instant ? ".put(" + quote(lastSegment(fact, '.')) + ", " + project.basePackage() + ".SppDateTimes.text(" + value + "));"
                        : ".set(" + quote(lastSegment(fact, '.')) + ", json.valueToTree(" + value + "));"));
            }
            line(java, depth, "var formatted = " + renderReply(scenario, "formatFacts", formats) + ";");
            rendered.clear();
            for (var format : formats) rendered.add(replyPath(scenario, format.target()));
        }
        line(java, depth, "var $response = json.createObjectNode();");
        int index = 0;
        for (var output : outputs) {
            String path = output.participant() + "." + output.field();
            String pointer = replyPath(scenario, path);
            boolean formatted = rendered.contains(pointer);
            String value = "$output" + index++;
            line(java, depth, "var " + value + " = " + (formatted ? "formatted.at(" + quote(pointer) + ")"
                    : replyGetter(scenario, path)) + ";");
            String wireName = output.wireName();
            String condition = formatted ? "!" + value + ".isMissingNode() && !" + value + ".isNull()" : value + " != null";
            String target = replyOwner("$response", jsonPointer(wireName));
            String key = quote(lastSegment(wireName, '.'));
            if (formatted) {
                line(java, depth, "if (" + condition + ") " + target + ".set(" + key + ", " + value + ");");
            } else {
                String type = qualifiedType(replyAccess(scenario, path).field());
                String tree = switch (type) {
                    case "String", "Integer", "Long", "Boolean", "java.time.Instant" -> null;
                    default -> replyTree(scenario, path, value);
                };
                if (tree != null && tree.startsWith(project.basePackage() + ".SppReferenceCycles.tree(")) {
                    // a fact that is the participant itself (or an object above it) has no key in the reply
                    String cut = value + "Cut";
                    line(java, depth, "if (" + condition + ") {");
                    line(java, depth + 1, "var " + cut + " = " + tree + ";");
                    line(java, depth + 1, "if (" + cut + " != null) " + target + ".set(" + key + ", " + cut + ");");
                    line(java, depth, "}");
                    continue;
                }
                String assignment = switch (type) {
                    case "String", "Integer", "Long", "Boolean" -> ".put(" + key + ", " + value + ")";
                    // a DateTime leaves as its canonical text, as in every other reply
                    case "java.time.Instant" -> ".put(" + key + ", " + project.basePackage() + ".SppDateTimes.text(" + value + "))";
                    default -> ".set(" + key + ", " + replyTree(scenario, path, value) + ")";
                };
                line(java, depth, "if (" + condition + ") " + target + assignment + ";");
            }
        }
    }

    private record ReplyAccess(String value, SppField field) { }

    private String replyGetter(SppScenario scenario, String path) throws CompilationException {
        return replyAccess(scenario, path).value();
    }

    private ReplyAccess replyAccess(SppScenario scenario, String path) throws CompilationException {
        String[] parts = path.split("\\.");
        var root = webBinding(scenario.getFuncName(), parts[0], parts[1]);
        String owner = "result." + root.participant().getParticipantWireName() + "()";
        var checks = new ArrayList<String>();
        checks.add(owner + " == null");
        SppField field = root.field();
        String value = getter(owner, field.getName());
        for (int index = 2; index < parts.length; index++) {
            if (field.getArrayDimension() != 0 || !(field.getType() instanceof SppClass nested)) {
                throw unsupported("nested REST projection " + path + " on " + scenario.getFuncName());
            }
            field = nested.getField(parts[index]);
            if (field == null) throw unsupported("unknown REST projection " + path + " on " + scenario.getFuncName());
            checks.add(value + " == null");
            value = getter(value, field.getName());
        }
        return new ReplyAccess(String.join(" || ", checks) + " ? null : " + value, field);
    }

    /**
     * The fact as a JSON tree. When the participant can reach a reference cycle the objects above the fact (the
     * participant, then each object down to the fact's owner) are on the output path while it is written, so a fact that
     * refers back to one of them is cut as in the whole reply; otherwise a plain conversion.
     */
    private String replyTree(SppScenario scenario, String path, String value) throws CompilationException {
        String[] parts = path.split("\\.");
        var root = webBinding(scenario.getFuncName(), parts[0], parts[1]);
        if (!(project.referenceCycles() && root.participant().getType() instanceof SppClass model && model.getType() != null
                && com.servpp.generator.openapi.OpenApiGenerator.reachesReferenceCycle(model)))
            return "json.valueToTree(" + value + ")";
        String owner = "result." + root.participant().getParticipantWireName() + "()";
        var ancestors = new StringBuilder(", " + owner);
        var checks = new ArrayList<String>();
        checks.add(owner + " == null");
        SppField field = root.field();
        String current = getter(owner, field.getName());
        for (int index = 2; index < parts.length; index++) {
            if (field.getArrayDimension() != 0 || !(field.getType() instanceof SppClass nested)) break;
            ancestors.append(", ").append(String.join(" || ", checks)).append(" ? null : ").append(current);
            field = nested.getField(parts[index]);
            if (field == null) break;
            checks.add(current + " == null");
            current = getter(current, field.getName());
        }
        return project.basePackage() + ".SppReferenceCycles.tree(json, " + value + ancestors + ")";
    }

    private static String replyOwner(String root, String pointer) {
        int separator = pointer.lastIndexOf('/');
        return separator == 0 ? root : root + ".withObject(" + quote(pointer.substring(0, separator)) + ")";
    }

    private static String lastSegment(String path, char separator) {
        return path.substring(path.lastIndexOf(separator) + 1);
    }

    static String jsonPointer(String dotted) {
        return "/" + dotted.replace("~", "~0").replace("/", "~1").replace('.', '/');
    }

    static String qualifiedType(SppParameter field) throws CompilationException {
        return switch (javaType(field)) {
            case "BigDecimal" -> "java.math.BigDecimal";
            case "LocalDate" -> "java.time.LocalDate";
            default -> javaType(field);
        };
    }

    private static String quote(String value) {
        return EnumValue.javaLiteral(value);
    }

    private static void rejectCheckIf(StringBuilder java, int depth, String condition, String code) {
        line(java, depth, "if (" + condition + ") {");
        line(java, depth + 1, "throw BusinessException.checkRejection(" + quote(code) + ");");
        line(java, depth, "}");
    }

    private void rejectIf(StringBuilder java, int depth, String condition, String code) {
        line(java, depth, "if (" + condition + ") {");
        line(java, depth + 1, "throw new BusinessException(" + EnumValue.javaLiteral(code) + ");");
        line(java, depth, "}");
    }

    private static String signature(List<? extends SppParameter> parameters) throws CompilationException {
        var parts = new ArrayList<String>();
        for (var p : parameters) parts.add(javaType(p) + " " + variable(p.getName()));
        return String.join(", ", parts);
    }

    private static String wireSignature(List<? extends SppParameter> parameters) throws CompilationException {
        var parts = new ArrayList<String>();
        for (var p : parameters) parts.add(participantItems(p) + javaType(p) + " " + identifier(p.getParticipantWireName()));
        return String.join(", ", parts);
    }

    private static String arguments(List<? extends SppParameter> parameters) throws CompilationException {
        var parts = new ArrayList<String>();
        for (var p : parameters) parts.add(variable(p.getName()));
        return String.join(", ", parts);
    }

    private static String getter(String receiver, Column column) {
        return getter(receiver, column.property());
    }

    private static String getter(String receiver, String property) {
        int dot = property.indexOf('.');
        if (dot < 0) return receiver + ".get" + upper(property) + "()";
        String parent = receiver + ".get" + upper(property.substring(0, dot)) + "()";
        return "(" + parent + " == null ? null : " + getter(parent, property.substring(dot + 1)) + ")";
    }

    static void line(StringBuilder java, int depth, String content) {
        java.append("    ".repeat(depth)).append(content).append('\n');
    }

    static String identifier(String name) throws CompilationException {
        if (!SourceVersion.isIdentifier(name) || SourceVersion.isKeyword(name)) {
            throw unsupported("Java identifier " + name);
        }
        return name;
    }

    /** A business name that is only a suffix of a generated name (\), so a Java keyword is fine. */
    static String plainName(String name) throws CompilationException {
        if (!SourceVersion.isIdentifier(name)) throw unsupported("Java identifier " + name);
        return name;
    }

    /** A TypeScript local: the declared name with a lower-case first letter; the $local_ prefix makes a keyword safe. */
    static String localName(String name) throws CompilationException {
        return plainName(lower(name));
    }

    /** A Java name for a business field, variable or parameter: a Java keyword (const, default, switch) is suffixed with $. */
    static String javaName(String name) throws CompilationException {
        if (!SourceVersion.isIdentifier(name)) throw unsupported("Java identifier " + name);
        return SourceVersion.isKeyword(name) ? name + "$" : name;
    }

    private static String sqlIdentifier(String name) throws CompilationException {
        if (name == null || !name.matches("[A-Za-z_][A-Za-z0-9_]*"))
            throw unsupported("SQL identifier " + name);
        return SqlIdentifiers.render(name);
    }

    static String upper(String name) {
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    static String variable(String name) throws CompilationException {
        return identifier(lower(name));
    }

    private static String lower(String name) {
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }
}
