package com.servpp.lang.models;

import com.servpp.lang.general.IConstance.CompilationUnitType;
import com.servpp.lang.models.app.*;
import com.servpp.lang.spi.QuantumStoreCapability;
import java.util.*;

/** Resolves APP environment contracts against the selected PHY, before service binding. */
public final class DeploymentEnvironmentPlanner {
    private DeploymentEnvironmentPlanner() { }
    /** A fieldless role uses the provider's facts, including explicit key renames. */
    public static RolePlay inheritPlayFields(SppDomain domain, RolePlay play) {
        return inheritPlayFields(domain, play, message -> { });
    }

    /**
     * A field-less role takes the player's collection fields like any other fact, except across domains when the consumer
     * domain has no type of the element's name: the generated consumer model could not name the element, so such a
     * collection stays with the owner domain. It is not inherited, and mapping it explicitly is reported through
     * {@code errors}. Within one domain, or when the consumer declares the element type, nothing changes.
     */
    public static RolePlay inheritPlayFields(SppDomain domain, RolePlay play, java.util.function.Consumer<String> errors) {
        var owner = domain.getProject() == null ? null : domain.getProject().getDomain(play.providerDomain());
        if (owner == null || !(owner.getSppClass(play.providerType()) instanceof SppClass player)
                || !(domain.getSppClass(play.role()) instanceof SppClass role) || player == role) return play;
        // Facts taken provisionally from the first take give way to the player's: the play names the player.
        if (role.isRoleFieldsFromTake()) {
            role.clearFields();
            role.setRoleFieldsFromTake(false);
        } else if (!role.getSppFieldList().isEmpty()) return play;
        var renames = new HashMap<String, String>();
        for (var unit : domain.getMapsOfClass().values())
            if (unit instanceof SppRoleMapper take && take.getRole() == role && take.getDeclaredPerformers().contains(player))
                for (var field : take.getSppFieldList())
                    if (field instanceof SppRoleField mapping) renames.put(mapping.getEntityName(), mapping.getName());
        var mappings = new java.util.LinkedHashMap<>(play.fields());
        boolean crossDomain = !play.providerDomain().equals(domain.getName());
        for (var mapping : play.fields().entrySet()) {
            var mapped = player.getField(mapping.getValue());
            if (mapped != null && crossDomain && elementTypeMissing(domain, mapped)) {
                errors.accept("PLAY_COLLECTION_FIELD_UNSUPPORTED: play " + play.role() + " by " + play.providerDomain() + "."
                        + play.providerType() + " maps collection field " + mapping.getValue() + " of " + mapped.getType().getName()
                        + ", a type domain " + domain.getName() + " does not declare; access the collection through a service of domain "
                        + play.providerDomain());
                mappings.remove(mapping.getKey());
            }
        }
        for (var field : player.getSppFieldList()) {
            // The consumer model names the element type in its own domain: without that type the collection stays with the owner.
            if (crossDomain && elementTypeMissing(domain, field)) {
                role.addOwnerCollection(field.getName(), play.providerDomain() + "." + play.providerType());
                continue;
            }
            // An uncoded enum can only enter a role with a code table: unmapped, it stays with the player.
            if (field.getType() instanceof SppEnum enumeration && enumeration.needsPlayCodeTable()
                    && !renames.containsKey(field.getName()) && !play.codeTables().containsKey(field.getName())) continue;
            if (!mappings.containsValue(field.getName()))
                mappings.putIfAbsent(renames.getOrDefault(field.getName(), field.getName()), field.getName());
        }
        mappings.forEach((target, source) -> {
            var field = player.getField(source);
            if (field != null) role.addField(field.inheritedAs(target));
        });
        domain.inheritTakeRoleFacts(role);
        return new RolePlay(play.role(), play.providerDomain(), play.providerType(),
                mappings, play.codeTables());
    }

    private static boolean elementTypeMissing(SppDomain consumer, SppField field) {
        return field.isParticipantCollection() && !(consumer.getSppClass(field.getType().getName()) instanceof SppClass);
    }

    public static List<String> prepare(SppProject project) {
        List<String> errors = new ArrayList<>();
        String selected = System.getProperty("spp.environment", "develop");
        boolean hasProfiles = false, selectedAny = false;
        boolean distributedEnvironment = project.getSppDomainMap().values().stream().flatMap(domain ->
                domain.getRuleBlock().getDeploymentEnvironments().values().stream()).map(environments -> environments.get(selected))
                .filter(Objects::nonNull).anyMatch(environment -> hasExternalBindings(project,environment));
        // Ordinary resource aliases belong to the deployed application, unlike the shared quantum identity.
        Map<String,String> domainResources=new LinkedHashMap<>();
        for (var source : project.getSppDomainMap().values())
            for (var profiles : source.getRuleBlock().getDeploymentEnvironments().values()) {
                var environment=profiles.get(selected); if (environment==null) continue;
                String mode=environment.getTransactionMode();
                if (mode==null) mode=!distributedEnvironment && !hasExternalBindings(project,environment)
                        && !requiresSaga(project, environment) && !selectsSagaEngine(project,environment) && commonLocalStore(project,environment)?"LOCAL":"SAGA";
                String resource=environment.getTransactionResource();
                if (resource==null) resource=inferResource(project,environment,mode);
                if (resource==null) continue;
                for (String name : environment.getDomains()) {
                    String previous=domainResources.putIfAbsent(name,resource);
                    if (previous!=null && !previous.equals(resource))
                        errors.add("Domain "+name+" has conflicting application transaction resources");
                }
            }
        for (var declaring : project.getSppDomainMap().values()) {
            var rules = declaring.getRuleBlock();
            for (var application : rules.getDeploymentEnvironments().entrySet()) {
                if (application.getValue().isEmpty()) continue; // historical application syntax
                hasProfiles = true;
                var environment = application.getValue().get(selected);
                if (environment == null) continue; // Application is not deployed in this environment.
                selectedAny = true;
                for (var candidate : application.getValue().values()) {
                    if (candidate.getDomains().isEmpty() || new HashSet<>(candidate.getDomains()).size() != candidate.getDomains().size())
                        errors.add("Environment " + candidate.getName() + " requires unique deployed domains");
                    for (String member : candidate.getDomains()) if (project.getDomain(member) == null)
                        errors.add("Environment " + candidate.getName() + " deploys undefined domain " + member);
                    if (!candidate.getDomains().contains(declaring.getName()))
                        errors.add("Environment " + candidate.getName() + " must deploy application entry domain " + declaring.getName());
                    if (candidate.getQuantumSystem() != null && !Set.of("UNIFIED_STORE", "UNIFIED_SERVICE", "TCC").contains(candidate.getQuantumSystem()))
                        errors.add("Unknown quantum system " + candidate.getQuantumSystem());
                    if ("LOCAL".equals(candidate.getTransactionMode()) && hasExternalBindings(project,candidate))
                        errors.add("LOCAL environment " + candidate.getName() + " cannot invoke undeployed domain services");
                }
                boolean sagaStore = requiresSaga(project, environment);
                boolean local = !hasExternalBindings(project, environment) && commonLocalStore(project,environment)
                        && !selectsSagaEngine(project, environment);
                String mode = environment.getTransactionMode() == null ? local && !distributedEnvironment && !sagaStore ? "LOCAL" : "SAGA" : environment.getTransactionMode();
                // A-452: all ordinary XA writes can use one local connection. A separately settled quantum
                // ledger is reversed by transfer and is never an XA branch.
                boolean localXa = "XA".equals(mode) && !distributedEnvironment && !selectsSagaEngine(project, environment)
                        && environment.getDomains().containsAll(project.getSppDomainMap().keySet())
                        && commonLocalStore(project, environment, true);
                if (sagaStore && !"SAGA".equals(mode))
                    errors.add("Environment " + selected + " requires SAGA for its independently committed quantum store");
                if ("LOCAL".equals(mode) && !local && !sagaStore)
                    errors.add("LOCAL environment " + selected + " requires same JVM, database, schema and shared JDBC resource");
                String resource = environment.getTransactionResource();
                if (resource == null) resource = inferResource(project, environment, mode);
                if (resource == null) errors.add("Environment " + selected + " needs an unambiguous transaction resource");
                if ("LOCAL".equals(mode) && environment.getQuantumSystem() != null)
                    errors.add("LOCAL uses the shared database transaction; do not select a separately committed quantum system");
                rules.getApplicationDeployments().put(application.getKey(), List.copyOf(environment.getDomains()));
                // All source domains get the environment contract, including independently deployed providers.
                for (var domain : project.getSppDomainMap().values()) {
                    var member = domain.getRuleBlock();
                    String storageMode = mode.equals("LOCAL") || mode.equals("SEATA_AT") ? "AT" : mode;
                    // UNIFIED_SERVICE: ordinary rows stay local `at` writes in the domain datasource; only the
                    // quantum stage is a separate service command (settled first, reversed if a later stage fails).
                    if (sagaStore && "SAGA".equals(mode) && !distributedEnvironment
                            && !selectsSagaEngine(project, environment) && !member.hasTransactionPolicy()) storageMode = "AT";
                    if ("SAGA".equals(mode) && ("UNIFIED_SERVICE".equals(environment.getQuantumSystem())
                            || com.servpp.lang.spi.QuantumStoreCapability.implementsSystem(environment.getQuantumSystem()))
                            && "AT".equals(member.getDefaultUpdateMode())) storageMode = "AT";
                    if (member.hasTransactionPolicy() && !Objects.equals(member.getDefaultUpdateMode(), storageMode)
                            && !Objects.equals(member.getDefaultUpdateMode(), mode))
                        errors.add("Domain " + domain.getName() + " conflicts with environment transaction mode " + mode);
                    try { member.selectDeployment(selected, mode, environment.getQuantumSystem(), environment.getQuantumResource()); }
                    catch (IllegalArgumentException conflict) { errors.add(domain.getName() + ": " + conflict.getMessage()); }
                    if (environment.getOrdinaryUpdates() != null) {
                        try { member.selectOrdinaryUpdates(environment.getOrdinaryUpdates()); }
                        catch (IllegalArgumentException conflict) { errors.add(domain.getName() + ": " + conflict.getMessage()); }
                    }
                    String domainResource=domainResources.getOrDefault(domain.getName(),resource);
                    member.setDefaultUpdateTransaction(storageMode, domainResource);
                    if (!localXa) validateCoordinator(domain, mode, domainResource, errors);
                }
                validateQuantumSystem(project, environment, errors);
                if (!localXa && Set.of("XA", "SEATA_AT").contains(mode)) {
                    Set<String> coordinators = new HashSet<>();
                    for (var domain : project.getSppDomainMap().values())
                        for (var backend : domain.getRuleBlock().getAppPhysicalBackends())
                            if ("seata".equals(backend.getAdapterName())) coordinators.add(backend.getConfiguration().get("transactionServiceGroup"));
                    if (coordinators.size() != 1 || coordinators.contains(null))
                        errors.add("Environment " + selected + " requires one shared distributed transaction coordination identity");
                }
            }
        }
        if (hasProfiles && !selectedAny) errors.add("No application is declared for environment " + selected);
        return errors;
    }
    private static final String TCC_PENDING =
            "distributed cross-domain quantum transfer not yet supported (APP TCC pending)";

    private record QuantumPosition(SppDomain owner, String attributeId, List<String> keys, Map<String, PlayCodeBinding> codeTables) { }

    /** {@code service} is the QService endpoint, namespace and protocol; empty for a JDBC store. */
    private record QuantumStoreIdentity(String adapter, String jdbc, String valueTable,
                                        String journalTable, String decimalStorage, String service) {
        static QuantumStoreIdentity of(AppQuantumStoreAdapter store) {
            var config = store.getConfiguration();
            String adapter = "jdbc-quantum".equals(store.getAdapterName()) ? "jdbcQuantum" : store.getAdapterName();
            return new QuantumStoreIdentity(adapter, localIdentity(config),
                    config.get("valueTable"), config.get("journalTable"),
                    config.getOrDefault("decimalStorage", "decimal"),
                    "quantumService".equals(adapter) ? config.get("endpoint") + "|" + config.get("namespace")
                            + "|" + config.get("serviceProtocol") : "");
        }
    }

    /** One settlement service can process a cross-domain transfer in a single command. */
    private static boolean sameSettlementServiceEverywhere(SppProject project, List<DeploymentEnvironment> environments,
                                                           Collection<SppDomain> owners, Collection<AppQuantumStoreAdapter> stores) {
        if (stores.isEmpty() || stores.stream().anyMatch(Objects::isNull) || environments.isEmpty()) return false;
        String identity = unifiedServiceIdentity(stores.iterator().next());
        return identity != null && stores.stream().allMatch(store -> identity.equals(unifiedServiceIdentity(store)))
                && environments.stream().allMatch(environment -> "UNIFIED_SERVICE".equals(environment.getQuantumSystem())
                        && owners.stream().allMatch(owner -> environment.getDomains().contains(owner.getName()))
                        && environment.getDomains().stream().map(project::getDomain).filter(Objects::nonNull)
                                .flatMap(member -> member.getRuleBlock().getAppQuantumStoreAdapters().stream())
                                .allMatch(store -> identity.equals(unifiedServiceIdentity(store))));
    }

    private static String unifiedServiceIdentity(AppQuantumStoreAdapter store) {
        var config = store.getConfiguration();
        String adapter = store.getAdapterName();
        if ("quantumService".equals(adapter))
            return adapter + "|" + config.get("endpoint") + "|" + config.get("namespace") + "|" + config.get("serviceProtocol");
        return QuantumStoreCapability.find(adapter)
                .filter(capability -> "UNIFIED_SERVICE".equals(capability.quantumSystem()))
                .map(capability -> capability.coordinatorIdentity(config))
                .map(identity -> adapter + "|" + identity).orElse(null);
    }

    /**
     * Endpoints whose owning domains all settle through one closed-module quantum store implementation with a
     * cross-domain system (for example TCC on DTM: per-domain stores, one coordinator identity), in environments that
     * select that {@code quantum { system: ... }}: a distributed cross-domain transfer is allowed, one branch per
     * owning domain resource. See {@link com.servpp.lang.spi.QuantumStoreCapability}.
     */
    private static com.servpp.lang.spi.QuantumStoreCapability coordinatedEverywhere(SppProject project,
            List<DeploymentEnvironment> environments, Collection<SppDomain> owners,
            Collection<AppQuantumStoreAdapter> stores) {
        if (stores.isEmpty() || stores.stream().anyMatch(Objects::isNull) || environments.isEmpty()) return null;
        var capabilities = stores.stream().map(store -> com.servpp.lang.spi.QuantumStoreCapability
                .find(store.getAdapterName()).orElse(null)).toList();
        if (capabilities.stream().anyMatch(Objects::isNull)) return null;
        var capability = capabilities.get(0);
        String system = capability.quantumSystem();
        if (system == null || "UNIFIED_SERVICE".equals(system) || capabilities.stream().anyMatch(other -> !system.equals(other.quantumSystem()))) return null;
        var identities = stores.stream().map(store -> capability.coordinatorIdentity(store.getConfiguration()))
                .collect(java.util.stream.Collectors.toSet());
        if (identities.size() != 1 || identities.contains(null)) return null;
        return environments.stream().allMatch(environment -> system.equals(environment.getQuantumSystem())
                && owners.stream().allMatch(owner -> environment.getDomains().contains(owner.getName()))) ? capability : null;
    }

    static List<String> bindQuantumTransfers(SppProject project) {
        List<String> errors = new ArrayList<>();
        for (var domain : project.getSppDomainMap().values()) {
            for (var unit : domain.getMapsOfClass().values()) {
                if (unit instanceof SppService service && !service.getTransferPaths().isEmpty()) {
                    int before = errors.size();
                    bindQuantumTransfer(project, domain, service, errors);
                    if (errors.size() == before) validatePickKeys(domain, service, errors);
                }
            }
        }
        return errors;
    }

    /** A pick that chooses a transfer endpoint must name every key field of the position it chooses. */
    private static void validatePickKeys(SppDomain domain, SppService service, List<String> errors) {
        service.pickEndpoints().forEach((pick, attributes) -> {
            Set<String> required = new LinkedHashSet<>();
            for (String attribute : attributes) {
                Set<String> mapped = service.quantumKeyPaths(attribute);
                if (!mapped.isEmpty()) { required.addAll(mapped); continue; }
                if (pick.local.getType() instanceof SppClass type && type.getReferenceSource() == null)
                    required.addAll(ParticipantRoleBindings.primaryKeys(domain, type));
            }
            // An independent storage identity (@...) is not a fact a pick can key on.
            required.removeIf(key -> key.startsWith("@"));
            Set<String> given = new LinkedHashSet<>();
            pick.pickKeys.forEach(key -> given.add(key.field()));
            required.removeAll(given);
            // Fields every element of the collection shares, because the query that hydrates it is keyed by them.
            if (!required.isEmpty()) required.removeAll(fixedHydrationKeys(domain, service, pick.collectionName));
            if (!required.isEmpty())
                errors.add(domain.getName() + "." + service.getFuncName() + ": " + pick.sourceLocation
                        + " [PICK_KEY_INCOMPLETE] " + pick.collectionName + "[" + String.join(" && ", given.stream().map(g -> g + " == ...").toList()) + "].one"
                        + " chooses a quantum position but does not key " + String.join(", ", required)
                        + ", so it may match several positions. Key them, or omit them only if the scenario finds "
                        + pick.collectionName + " by a query keyed by them in its APP repository declaration."
                        + " Run spp-basic explain PICK_KEY_INCOMPLETE.");
        });
    }

    /**
     * Key fields constant across a collection parameter: the scalar-argument keys of the repository rule of the query
     * that hydrates it, in every scenario that calls the service. Empty when no scenario or rule shows them.
     */
    private static Set<String> fixedHydrationKeys(SppDomain domain, SppService service, String collection) {
        var formals = service.getServiceBody().getSppLocalVarList();
        int position = -1;
        for (int i = 0; i < formals.size(); i++) if (formals.get(i).getName().equals(collection)) position = i;
        if (position < 0) return Set.of();
        Set<String> fixed = null;
        for (var unit : domain.getMapsOfClass().values()) {
            if (!(unit instanceof SppScenario scenario)) continue;
            List<SppServiceCall> calls = new ArrayList<>();
            flattenCalls(scenario.getServiceBody().getSppServiceCallList(), calls);
            for (int c = 0; c < calls.size(); c++) {
                var call = calls.get(c);
                if (call.getCallee() != service || call.getSppParameterList().size() <= position) continue;
                String actual = call.getSppParameterList().get(position).getName();
                Set<String> here = new LinkedHashSet<>();
                for (int q = 0; q < c; q++) here.addAll(hydrationKeys(calls.get(q), actual));
                fixed = fixed == null ? here : new LinkedHashSet<>(fixed);
                fixed.retainAll(here.isEmpty() ? Set.of() : here);
                if (here.isEmpty()) fixed.clear();
            }
        }
        return fixed == null ? Set.of() : fixed;
    }

    private static Set<String> hydrationKeys(SppServiceCall query, String actual) {
        var callee = query.getCallee();
        if (callee == null || callee.getScopeItem() == null) return Set.of();
        var formals = callee.getServiceBody().getSppLocalVarList();
        int destination = -1;
        for (int i = 0; i < query.getSppParameterList().size() && i < formals.size(); i++)
            if (query.getSppParameterList().get(i).getName().equals(actual) && formals.get(i).getArrayDimension() == 1) destination = i;
        if (destination < 0) return Set.of();
        Set<String> keys = new LinkedHashSet<>();
        for (var rule : callee.getScopeItem().getRepositoryHydrationRules()) {
            if (!rule.responseMethodName().equals(formals.get(destination).getName())) continue;
            for (var target : rule.keyTargets())
                if (target.op() == com.servpp.lang.models.app.RepositoryHydrationRule.Op.EQ && !target.isConstant()
                        && target.argumentIndex() >= 0 && target.argumentIndex() < formals.size()
                        && formals.get(target.argumentIndex()).getArrayDimension() == 0)
                    keys.add(target.getRepositoryObjectIdPath());
        }
        return keys;
    }

    /**
     * A played-role update writes the player's own row, so a second update or delete of that player in the same
     * scenario may hit the same row and make the final state depend on order: refused at compile time.
     */
    static List<String> validatePlayedRoleWrites(SppDomain domain) {
        List<String> errors = new ArrayList<>();
        for (var unit : domain.getMapsOfClass().values()) {
            if (!(unit instanceof SppScenario scenario)) continue;
            List<SppServiceCall> calls = new ArrayList<>();
            flattenCalls(scenario.getServiceBody().getSppServiceCallList(), calls);
            for (int i = 0; i < calls.size(); i++) {
                var first = calls.get(i).getCallee();
                if (first == null || !first.isPlayedRoleUpdate() || first.getScopeItem() == null) continue;
                var types = first.getScopeItem().getPersistenceRules().stream()
                        .map(rule -> rule.objectType()).collect(java.util.stream.Collectors.toSet());
                for (int j = 0; j < calls.size(); j++) {
                    var other = j == i ? null : calls.get(j).getCallee();
                    if (other == null || other.getScopeItem() == null) continue;
                    boolean clash = other.getScopeItem().getPersistenceRules().stream().anyMatch(rule ->
                            types.contains(rule.objectType()) && !rule.operation().startsWith("insert"));
                    if (clash) errors.add("Scenario " + scenario.getFuncName() + ": " + first.getFuncName()
                            + " writes the row of its player and " + other.getFuncName()
                            + " may write the same row; two writes to one row in a scenario are refused.");
                }
            }
        }
        return errors;
    }

    private static void flattenCalls(List<IServiceBodyStatement> statements, List<SppServiceCall> result) {
        if (statements == null) return;
        for (var statement : statements) {
            if (statement instanceof SppServiceCall call) { result.add(call); flattenCalls(call.getGuardStatements(), result); }
            else if (statement instanceof TryBlock block) {
                flattenCalls(block.getTryStatements(), result); flattenCalls(block.getCatchStatements(), result);
            } else if (statement instanceof ConditionalBlock block) {
                flattenCalls(block.getThenStatements(), result); flattenCalls(block.getElseStatements(), result);
            } else if (statement instanceof ExecuteBlock block) flattenCalls(block.getExecuteCallList(), result);
            else if (statement instanceof TransactionBlock block) flattenCalls(block.getTransactionCallList(), result);
        }
    }

    private static void bindQuantumTransfer(SppProject project, SppDomain domain, SppService service,
                                            List<String> errors) {
        service.setQuantumEndpoints(Map.of());
        Set<String> attributes = new LinkedHashSet<>();
        for (String path : service.getTransferPaths()) {
            // An endpoint is a parameter or an element of a for-each over a participant collection parameter.
            String attribute = service.transferAttributeId(path);
            if (attribute != null) attributes.add(attribute);
        }
        if (attributes.stream().allMatch(attribute -> quantumIdentities(domain, attribute)
                .equals(Set.of(domain.getName() + "." + attribute)))) return;
        attributes.addAll(service.getAssignedQuantumAttributeIds());
        if (service.getScopeItem() != null) attributes.addAll(service.getScopeItem().getQuantumConservationAttributeIds());

        String prefix = domain.getName() + "." + service.getFuncName() + ": ";
        Map<String, List<QuantumPosition>> positions = new LinkedHashMap<>();
        Set<QuantumStoreIdentity> stores = new HashSet<>();
        for (String attribute : attributes) {
            String[] parts = attribute.split("\\.");
            var type = domain.getSppClass(parts[0]);
            List<QuantumPosition> candidates = parts.length == 2 && type instanceof SppClass participant
                    ? quantumPositions(project, domain, participant, parts[1]) : List.of();
            if (candidates.isEmpty()) {
                errors.add(prefix + "Unmapped quantum transfer endpoint " + attribute
                        + " requires a unique provider quantum attribute and a complete play key");
                return;
            }
            for (var position : candidates) {
                String name = position.owner().quantumStoreNameForAttribute(position.attributeId());
                var adapter = position.owner().quantumStoreAdapter(name);
                if (adapter == null) {
                    errors.add(prefix + TCC_PENDING + ": missing quantum store for " + attribute);
                    return;
                }
                stores.add(QuantumStoreIdentity.of(adapter));
            }
            positions.put(attribute, candidates);
        }
        if (positions.values().stream().flatMap(List::stream).allMatch(position -> position.owner() == domain)) {
            registerQuantumEndpoints(service, positions);
            return;
        }

        var environments = quantumEnvironments(project, domain);
        var positionOwners = positions.values().stream().flatMap(List::stream)
                .map(QuantumPosition::owner).collect(java.util.stream.Collectors.toSet());
        var storeAdapters = positionOwners.isEmpty() ? List.<AppQuantumStoreAdapter>of()
                : positions.values().stream().flatMap(List::stream).map(position -> position.owner()
                        .quantumStoreAdapter(position.owner().quantumStoreNameForAttribute(position.attributeId()))).toList();
        if (sameSettlementServiceEverywhere(project, environments, positionOwners, storeAdapters)) {
            if (!checkUnifiedDeclarations(project, environments, prefix, errors)) return;
            registerQuantumEndpoints(service, positions);
            return;
        }
        var coordinated = coordinatedEverywhere(project, environments, positionOwners, storeAdapters);
        if (coordinated != null) {
            for (var position : positions.values().stream().flatMap(List::stream).toList()) {
                var problems = coordinated.validatePosition(position.owner(), position.attributeId());
                if (!problems.isEmpty()) {
                    problems.forEach(problem -> errors.add(prefix + problem));
                    return;
                }
            }
            registerQuantumEndpoints(service, positions);
            return;
        }
        if (stores.size() != 1 || !"LOCAL".equals(domain.getRuleBlock().getDeploymentTransactionMode())
                || environments.isEmpty() || environments.stream().anyMatch(environment ->
                        positions.values().stream().flatMap(List::stream)
                                .anyMatch(position -> !environment.getDomains().contains(position.owner().getName())))) {
            errors.add(prefix + TCC_PENDING);
            return;
        }

        var store = stores.iterator().next();
        if (!"jdbcQuantum".equals(store.adapter())
                || environments.stream().anyMatch(environment -> !commonLocalStore(project, environment))
                || domain.getRuleBlock().getAppPhysicalBackends().stream().noneMatch(backend ->
                        localQuantumBackend(domain, backend, service.getTransactionResourceIdLiteral(), store))) {
            errors.add(prefix + TCC_PENDING);
            return;
        }
        if (environments.stream().flatMap(environment -> environment.getDomains().stream()).distinct()
                .map(project::getDomain).filter(Objects::nonNull)
                .flatMap(member -> member.getRuleBlock().getAppQuantumStoreAdapters().stream())
                .map(QuantumStoreIdentity::of).anyMatch(candidate -> !store.equals(candidate))) {
            errors.add(prefix + TCC_PENDING);
            return;
        }
        if (!checkUnifiedDeclarations(project, environments, prefix, errors)) return;
        registerQuantumEndpoints(service, positions);
    }

    private static boolean checkUnifiedDeclarations(SppProject project, List<DeploymentEnvironment> environments,
                                                    String prefix, List<String> errors) {
        for (var environment : environments) {
            Set<String> ownedAttributes = new HashSet<>();
            for (String name : environment.getDomains()) {
                var member = project.getDomain(name);
                for (var assignment : member.getRuleBlock().getAppQuantumStores()) {
                    for (String attribute : new HashSet<>(assignment.getAttributeIds())) {
                        if (!ownedAttributes.add(attribute)) {
                            errors.add(prefix + "Unified quantum store has conflicting declarations for " + attribute);
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }

    private static void registerQuantumEndpoints(SppService service, Map<String, List<QuantumPosition>> positions) {
        Map<String, List<SppService.QuantumEndpoint>> bindings = new LinkedHashMap<>();
        positions.forEach((logical, candidates) -> {
            if (!candidates.get(0).keys().isEmpty())
                bindings.put(logical, candidates.stream().map(position ->
                        new SppService.QuantumEndpoint(position.attributeId(), position.keys(), position.codeTables(),
                                position.owner().getName() + "." + position.attributeId().split("\\.", 2)[0])).toList());
        });
        service.setQuantumEndpoints(bindings);
    }

    private static boolean localQuantumBackend(SppDomain domain, AppPhysicalBackend backend, String resource,
                                               QuantumStoreIdentity store) {
        if (!Set.of("localJdbc", "local-jdbc").contains(backend.getAdapterName())
                || !domain.backendSupportsTransaction(backend, "at")
                || !localIdentity(backend.getConfiguration()).equals(store.jdbc())) return false;
        if (!backend.getBindings().isEmpty() && backend.getBindings().stream().noneMatch(binding ->
                binding.getKind() == AppPhysicalBinding.Kind.at
                        && (binding.isAllTargets() || resource.equals(binding.getTargetName())))) return false;
        String storeName = backend.getQuantumStoreName();
        if (storeName == null) return true;
        var bound = domain.quantumStoreAdapter(storeName);
        return bound != null && store.equals(QuantumStoreIdentity.of(bound));
    }

    private static List<DeploymentEnvironment> quantumEnvironments(SppProject project, SppDomain domain) {
        String selected = System.getProperty("spp.environment", "develop");
        return project.getSppDomainMap().values().stream()
                .flatMap(member -> member.getRuleBlock().getDeploymentEnvironments().values().stream())
                .map(profiles -> profiles.get(selected)).filter(Objects::nonNull)
                .filter(environment -> environment.getDomains().contains(domain.getName())).toList();
    }

    static List<RolePlay> plays(SppDomain domain, SppClass role) {
        return domain.getRuleBlock().getRolePlays().stream()
                .filter(play -> play.role().equals(role.getName()) && !isStoredRolePlay(domain, role, play)).toList();
    }

    static boolean isAppPlayedRole(SppDomain domain, SppClass role) {
        return role.getType() == CompilationUnitType.role && !plays(domain, role).isEmpty();
    }

    private static boolean isStoredRolePlay(SppDomain domain, SppClass role, RolePlay play) {
        return domain.getRuleBlock().getAppTables().stream().flatMap(group -> group.getAppTableList().stream())
                .anyMatch(table -> ParticipantRoleBindings.mapsType(table, role))
                && play.fields().keySet().stream().map(role::getField).filter(Objects::nonNull)
                        .noneMatch(SppField::isQuantum);
    }

    /** Compile ordinary performer facts for a stored role into the shared role mapping model. */
    static List<String> bindStoredRolePlays(SppProject project) {
        List<String> errors = new ArrayList<>();
        for (var domain : project.getSppDomainMap().values()) {
            Set<String> bound = new HashSet<>();
            for (var play : domain.getRuleBlock().getRolePlays()) {
                if (!(domain.getSppClass(play.role()) instanceof SppClass role)
                        || !isStoredRolePlay(domain, role, play)) continue;
                String provider = play.providerDomain() + "." + play.providerType();
                String prefix = domain.getName() + ": play " + play.role() + " by " + provider + ": ";
                if (isAppPlayedRole(domain, role)) {
                    errors.add(prefix + "cannot mix stored role bindings and provider-owned quantum bindings");
                    continue;
                }
                var references = domain.getMapsOfClass().values().stream()
                        .filter(unit -> unit instanceof SppClass reference && provider.equals(reference.getReferenceSource()))
                        .map(unit -> (SppClass) unit).toList();
                if (references.size() != 1 || !play.fields().values().stream()
                        .allMatch(field -> references.get(0).getField(field) != null)) {
                    errors.add(prefix + "stored role bindings require one Reference declaring the mapped provider facts");
                    continue;
                }
                var reference = references.get(0);
                String name = "Mapper" + reference.getName() + "To" + role.getName();
                if (!bound.add(name)) {
                    errors.add(prefix + "duplicate stored role binding");
                    continue;
                }
                var existing = domain.getSppClass(name);
                if (existing instanceof SppRoleMapper existingMapper && existingMapper.isAppPlay()) continue;
                if (existing != null) {
                    errors.add(prefix + "conflicts with an existing role mapping");
                    continue;
                }
                var mapper = new SppRoleMapper(name);
                mapper.setAppPlay(play);
                mapper.setRole(role);
                mapper.setDomainName(domain.getName());
                mapper.setReal(true);
                mapper.addEntity(reference);
                play.fields().forEach((field, source) -> {
                    var fact = role.getField(field);
                    var mapping = new SppRoleField(fact.getType(), field, source);
                    mapping.setArrayDimension(fact.getArrayDimension());
                    mapper.addField(mapping);
                });
                domain.getMapsOfClass().put(name, mapper);
            }
        }
        return errors;
    }

    static List<String> validateRolePlays(SppProject project, boolean storesReady) {
        List<String> errors = new ArrayList<>();
        for (var domain : project.getSppDomainMap().values()) {
            if (!storesReady) for (var unit : domain.getMapsOfClass().values()) {
                if (unit instanceof SppRoleMapper mapper && !mapper.isAppPlay()
                        && mapper.getRole().getReferenceSource() != null
                        && mapper.getRole().getSppFieldList().stream().anyMatch(SppField::isQuantum))
                    errors.add(domain.getName() + ": cross-domain quantum roles require APP play: " + mapper.getRole().getName());
            }
            for (var play : domain.getRuleBlock().getRolePlays()) {
                String prefix = domain.getName() + ": play " + play.role() + " by "
                        + play.providerDomain() + "." + play.providerType() + ": ";
                if (!(domain.getSppClass(play.role()) instanceof SppClass role)
                        || role.getType() != CompilationUnitType.role) {
                    errors.add(prefix + "unknown consumer role");
                    continue;
                }
                var owner = project.getDomain(play.providerDomain());
                if (owner == null) {
                    errors.add(prefix + "unknown provider domain");
                    continue;
                }
                if (!(owner.getSppClass(play.providerType()) instanceof SppClass performer) || !performer.isReal()) {
                    errors.add(prefix + "unknown provider type");
                    continue;
                }
                if (!Set.of(CompilationUnitType.entity, CompilationUnitType.contract, CompilationUnitType.role)
                                .contains(performer.getType()) || performer.getReferenceSource() != null
                        || performer == role || !plays(owner, performer).isEmpty()) {
                    errors.add(prefix + "invalid provider type");
                    continue;
                }
                if (!storesReady) {
                    for (var mapping : play.fields().entrySet()) {
                        var left = role.getField(mapping.getKey());
                        var right = performer.getField(mapping.getValue());
                        if (left == null || right == null) errors.add(prefix + "unknown field " + mapping);
                        else if (play.codeTables().containsKey(mapping.getKey()) && !SppEnum.bindsProviderString(left, right))
                            errors.add(prefix + "code table requires a scalar consumer enum and scalar provider String: " + mapping);
                        else if (left.getType() instanceof SppEnum enumeration && !play.codeTables().containsKey(mapping.getKey())
                                && enumeration.needsPlayCodeTable())
                            errors.add(prefix + "code table required for uncoded enum member: " + mapping);
                        else if (left.isQuantum() != right.isQuantum())
                            errors.add(prefix + "quantum/non-quantum field mismatch " + mapping);
                        else if ((!left.getType().getName().equals(right.getType().getName())
                                || left.getArrayDimension() != right.getArrayDimension())
                                && !SppEnum.bindsProviderString(left, right))
                            errors.add(prefix + "type mismatch " + mapping);
                        else if (left.isQuantum() && !Objects.equals(
                                scale(domain, role, left), scale(owner, performer, right)))
                            errors.add(prefix + "scale mismatch " + mapping);
                        if (left != null && left.getType() instanceof SppEnum enumeration && play.codeTables().containsKey(mapping.getKey()))
                            new PlayCodeBinding(enumeration, play.codeTables().get(mapping.getKey())).validate(prefix + mapping + ": ", errors);
                    }
                    for (var field : role.getSppFieldList()) if (!isStoredRolePlay(domain, role, play) && field.isQuantum()
                            && !play.fields().containsKey(field.getName()))
                        errors.add(prefix + "unmapped consumer quantum field " + field.getName());
                    if (playKeys(owner, performer, play).isEmpty())
                        errors.add(prefix + "unmapped provider primary-key field or missing provider primary key");
                } else if (!isStoredRolePlay(domain, role, play) && owner != domain) {
                    // A same-domain play runs in the consumer's own transaction; no cross-domain resource agreement applies.
                    var environments = quantumEnvironments(project, domain);
                    var stores = performer.getSppFieldList().stream()
                            .filter(field -> field.isQuantum() && play.fields().containsValue(field.getName()))
                            .map(field -> owner.quantumStoreAdapter(owner.quantumStoreNameForAttribute(
                                    performer.getName() + "." + field.getName()))).toList();
                    if (sameSettlementServiceEverywhere(project, environments, List.of(owner), stores)) continue;
                    if (coordinatedEverywhere(project, environments, List.of(owner), stores) != null) continue;
                    if (stores.isEmpty()) {
                        // A play that moves no quantum (a read of the provider record) needs no coordinator in any
                        // mode: it runs in the consumer transaction, which commits as plain JDBC. It only needs the
                        // provider deployed in the same application, and under LOCAL the shared database.
                        if (environments.isEmpty() || environments.stream().anyMatch(env -> !env.getDomains().contains(owner.getName())
                                || ("LOCAL".equals(domain.getRuleBlock().getDeploymentTransactionMode()) && !commonLocalStore(project, env))))
                            errors.add(prefix + TCC_PENDING);
                        continue;
                    }
                    if (environments.isEmpty() || !"LOCAL".equals(domain.getRuleBlock().getDeploymentTransactionMode())
                            || environments.stream().anyMatch(env -> !env.getDomains().contains(owner.getName())
                                    || !commonLocalStore(project, env))
                            || stores.stream().anyMatch(Objects::isNull)
                            || stores.stream().map(QuantumStoreIdentity::of).anyMatch(store ->
                                    !"jdbcQuantum".equals(store.adapter())
                                    || environments.stream().flatMap(env -> env.getDomains().stream()).distinct()
                                            .map(project::getDomain).filter(Objects::nonNull)
                                            .flatMap(member -> member.getRuleBlock().getAppQuantumStoreAdapters().stream())
                                            .map(QuantumStoreIdentity::of).anyMatch(candidate -> !store.equals(candidate))
                                    || domain.getRuleBlock().getAppPhysicalBackends().stream().noneMatch(backend ->
                                            localQuantumBackend(domain, backend, domain.getRuleBlock().getDefaultUpdateResource(), store))))
                        errors.add(prefix + TCC_PENDING);
                }
            }
        }
        return errors;
    }

    private static Integer scale(SppDomain domain, SppClass type, SppField field) {
        String original = field.getDeclaredNumericSpecification();
        String specification = original;
        for (var binding : domain.getRuleBlock().getNumericBindings())
            if (binding.matches(original)) specification = binding.representation();
        for (var binding : domain.getRuleBlock().getNumericBindings())
            if (binding.target().equals(type.getName() + "." + field.getName())) specification = binding.representation();
        try {
            var dimensions = NumericBinding.dimensions(specification);
            return dimensions == null ? null : dimensions[1];
        } catch (IllegalArgumentException invalid) {
            return null; // Reported by numeric declaration validation.
        }
    }

    static List<String> playKeys(SppDomain owner, SppClass performer, RolePlay play) {
        List<String> paths = new ArrayList<>();
        for (String key : ParticipantRoleBindings.primaryKeys(owner, performer)) {
            String[] path = key.split("\\.", 2);
            String source = play.fields().entrySet().stream().filter(mapping -> path[0].equals(mapping.getValue()))
                    .map(Map.Entry::getKey).findFirst().orElse(null);
            if (source == null) return List.of();
            paths.add(source + (path.length == 2 ? "." + path[1] : ""));
        }
        return paths;
    }

    /** A role's logical name does not create a second conserved storage attribute. */
    static Set<String> quantumIdentities(SppDomain domain, String attribute) {
        String[] parts = attribute.split("\\.", 2);
        if (parts.length != 2 || !(domain.getSppClass(parts[0]) instanceof SppClass role))
            return Set.of(domain.getName() + "." + attribute);
        var bindings = plays(domain, role);
        if (!bindings.isEmpty()) {
            var identities = new TreeSet<String>();
            for (var play : bindings) {
                String field = play.fields().get(parts[1]);
                if (field != null) identities.add(play.providerDomain() + "." + play.providerType() + "." + field);
            }
            if (!identities.isEmpty()) return identities;
        }
        var player = takeQuantumPlayer(domain, role);
        var binding = SharedPlayerBinding.resolve(domain, player, role);
        String field = binding == null ? null : binding.fields().get(parts[1]);
        if (field == null) return Set.of(domain.getName() + "." + attribute);
        String playerName = player.getReferenceSource() == null
                ? domain.getName() + "." + player.getName() : player.getReferenceSource();
        return Set.of(playerName + "." + field);
    }

    private static SppClass takeQuantumPlayer(SppDomain domain, SppClass role) {
        boolean stored = domain.getRuleBlock().getAppTables().stream()
                .flatMap(group -> group.getAppTableList().stream()).anyMatch(table -> ParticipantRoleBindings.mapsType(table, role));
        return stored ? role : SharedPlayerBinding.player(domain, role);
    }

    private static List<QuantumPosition> quantumPositions(SppProject project, SppDomain domain, SppClass type, String field) {
        if (type.getField(field) == null || !type.getField(field).isQuantum() || type.getReferenceSource() != null)
            return List.of();
        var plays = plays(domain, type);
        if (plays.isEmpty()) {
            var player = takeQuantumPlayer(domain, type);
            if (player == type) return List.of(new QuantumPosition(domain, type.getName() + "." + field, List.of(), Map.of()));
            var fromPlayer = SharedPlayerBinding.resolve(domain, player, type);
            var toPlayer = SharedPlayerBinding.resolve(domain, type, player);
            if (fromPlayer == null || toPlayer == null) return List.of();
            String playerField = fromPlayer.fields().get(field);
            var keys = ParticipantRoleBindings.primaryKeys(domain, player).stream()
                    .map(key -> SharedPlayerBinding.sourcePath(toPlayer.fields(), key)).toList();
            if (playerField == null || keys.isEmpty() || keys.contains(null) || keys.stream().anyMatch(key -> key.startsWith("@")))
                return List.of();
            if (player.getReferenceSource() == null)
                return List.of(new QuantumPosition(domain, player.getName() + "." + playerField, keys, Map.of()));
            String[] external = player.getReferenceSource().split("\\.", 2);
            var owner = project.getDomain(external[0]);
            return owner == null ? List.of() : List.of(new QuantumPosition(owner, external[1] + "." + playerField, keys, Map.of()));
        }
        List<QuantumPosition> positions = new ArrayList<>();
        for (var play : plays) {
            var owner = project.getDomain(play.providerDomain());
            var performer = (SppClass) owner.getSppClass(play.providerType());
            var keys = playKeys(owner, performer, play);
            var codeTables = new LinkedHashMap<String, PlayCodeBinding>();
            for (String key : keys) {
                if (play.codeTables().containsKey(key))
                    codeTables.put(key, new PlayCodeBinding((SppEnum) type.getField(key).getType(), play.codeTables().get(key)));
            }
            positions.add(new QuantumPosition(owner, performer.getName() + "." + play.fields().get(field),
                    keys, codeTables));
        }
        return positions;
    }

    private static void validateQuantumSystem(SppProject project, DeploymentEnvironment environment, List<String> errors) {
        if (environment.getQuantumSystem() == null) return;
        Set<String> identities = new LinkedHashSet<>();
        for (var domain : project.getSppDomainMap().values()) {
            boolean quantum = domain.getMapsOfClass().values().stream().anyMatch(unit -> unit instanceof SppClass type
                    && !(type instanceof SppService) && type.getReferenceSource() == null
                    // An APP-played consumer role owns no storage: its quantum attributes are the provider domain's.
                    && !isAppPlayedRole(domain, type)
                    && type.getSppFieldList().stream().anyMatch(SppField::isQuantum));
            if (!quantum) continue;
            var stores = domain.getRuleBlock().getAppQuantumStoreAdapters().stream()
                    .filter(store -> Objects.equals(store.getName(), environment.getQuantumResource())).toList();
            if (stores.size() != 1) { errors.add("Domain " + domain.getName() + " needs the environment quantum resource " + environment.getQuantumResource()); continue; }
            var store = stores.get(0);
            var config = store.getConfiguration();
            var capability = com.servpp.lang.spi.QuantumStoreCapability.find(store.getAdapterName())
                    .filter(found -> environment.getQuantumSystem().equals(found.quantumSystem()));
            var strategy = environment.getWriteStrategy();
            if (strategy != null) {
                if (capability.filter(adapter -> adapter.supportsWriteStrategy(strategy)).isEmpty())
                    errors.add("Quantum adapter " + store.getAdapterName() + " does not support writeStrategy " + strategy);
                else if (config.putIfAbsent("writeStrategy", strategy) != null && !strategy.equals(config.get("writeStrategy")))
                    errors.add("Conflicting writeStrategy for quantum store " + store.getName());
            }
            if (capability.isPresent()) {
                // A closed-module store (for example TCC on DTM): per-domain stores sharing one coordinator identity.
                errors.addAll(capability.get().validateQuantumSystem(domain, store));
                if ("UNIFIED_SERVICE".equals(environment.getQuantumSystem())) {
                    String identity = unifiedServiceIdentity(store);
                    if (identity == null) errors.add("UNIFIED_SERVICE requires a settlement identity in " + domain.getName());
                    else identities.add(identity);
                } else identities.add(String.valueOf(capability.get().coordinatorIdentity(config)));
                continue;
            }
            switch (environment.getQuantumSystem()) {
                case "UNIFIED_STORE" -> {
                    if (!Set.of("jdbcQuantum", "jdbc-quantum").contains(store.getAdapterName())) errors.add("UNIFIED_STORE requires a JDBC quantum adapter in " + domain.getName());
                    identities.add(config.get("datasourceUrl") + "|" + config.getOrDefault("schema", "<default>") + "|"
                            + config.getOrDefault("valueTable", "spp_quantum_value") + "|" + config.getOrDefault("journalTable", "spp_quantum_journal"));
                }
                case "UNIFIED_SERVICE" -> {
                    if (!"quantumService".equals(store.getAdapterName())) errors.add("UNIFIED_SERVICE requires quantumService in " + domain.getName());
                    identities.add(unifiedServiceIdentity(store));
                }
                case "TCC" -> {
                    if (!"tccObjectStore".equals(store.getAdapterName())) errors.add("TCC requires tccObjectStore in " + domain.getName());
                    var coordinators = domain.getRuleBlock().getAppPhysicalBackends().stream().filter(backend -> "seata".equals(backend.getAdapterName())).toList();
                    if (coordinators.size() != 1) errors.add("TCC needs one quantum coordinator backend in " + domain.getName());
                    else identities.add(coordinators.get(0).getConfiguration().get("transactionServiceGroup"));
                }
            }
        }
        if (identities.size() > 1) errors.add("Environment " + environment.getName() + " has incompatible quantum coordination identities across domains");
    }

    private static boolean requiresSaga(SppProject project, DeploymentEnvironment environment) {
        return environment.getDomains().stream().map(project::getDomain).filter(Objects::nonNull)
                .flatMap(domain -> domain.getRuleBlock().getAppQuantumStoreAdapters().stream())
                .anyMatch(store -> QuantumStoreCapability.find(store.getAdapterName())
                        .map(QuantumStoreCapability::requiresSaga).orElse(false));
    }

    /** A PHY backend that selects a saga coordinator (coordinator dtm) makes the environment a distributed SAGA one. */
    private static boolean selectsSagaEngine(SppProject project, DeploymentEnvironment environment) {
        for (String name : environment.getDomains()) {
            var domain = project.getDomain(name); if (domain == null) continue;
            for (var backend : domain.getRuleBlock().getAppPhysicalBackends())
                if ("dtm".equalsIgnoreCase(backend.getConfiguration().getOrDefault("coordinator", ""))) return true;
        }
        return false;
    }
    private static boolean hasExternalBindings(SppProject project, DeploymentEnvironment environment) {
        for (String name : environment.getDomains()) {
            var domain = project.getDomain(name); if (domain == null) continue;
            for (var binding : domain.getRuleBlock().getLocalServiceBindings())
                if (!environment.getDomains().contains(binding.getTarget().split("\\.")[0])) return true;
            for (var unit : domain.getMapsOfClass().values()) if (unit instanceof SppClass type && type.getReferenceSource() != null
                    && !environment.getDomains().contains(type.getReferenceSource().split("\\.")[0])) return true;
        }
        return false;
    }
    private static boolean commonLocalStore(SppProject project, DeploymentEnvironment environment) {
        return commonLocalStore(project, environment, false);
    }
    private static boolean commonLocalStore(SppProject project, DeploymentEnvironment environment, boolean ordinaryOnly) {
        Set<String> identities = new HashSet<>();
        for (String name : environment.getDomains()) {
            var domain = project.getDomain(name); if (domain == null) return false;
            var rules = domain.getRuleBlock();
            for (var backend : rules.getAppPhysicalBackends()) {
                if (!("localJdbc".equals(backend.getAdapterName()) || "local-jdbc".equals(backend.getAdapterName()))) return false;
                if (ordinaryOnly && !backend.getBindings().isEmpty() && backend.getBindings().stream()
                        .allMatch(binding -> binding.getKind() == AppPhysicalBinding.Kind.quantum)) continue;
                String url = backend.getConfiguration().get("datasourceUrl");
                if (url == null || url.isBlank()) return false;
                String schema = backend.getConfiguration().getOrDefault("schema", "<default>");
                String identity = localIdentity(backend.getConfiguration());
                identities.add(identity);
                for (var repository : rules.getAppRepositoryAdapters())
                    if (!Objects.equals(url,repository.getConfiguration().get("datasourceUrl"))
                            || !Objects.equals(schema,repository.getConfiguration().getOrDefault("schema", "<default>"))
                            || !localIdentity(backend.getConfiguration()).equals(localIdentity(repository.getConfiguration()))) return false;
                if (!ordinaryOnly) for (var quantum : rules.getAppQuantumStoreAdapters())
                    if (!Objects.equals(url,quantum.getConfiguration().get("datasourceUrl"))
                            || !Objects.equals(schema,quantum.getConfiguration().getOrDefault("schema", "<default>"))
                            || !localIdentity(backend.getConfiguration()).equals(localIdentity(quantum.getConfiguration()))) return false;
            }
        }
        return identities.size() == 1;
    }
    private static String localIdentity(Map<String,String> config) {
        String user=config.getOrDefault("username",config.getOrDefault("user",""));
        return Arrays.asList(config.get("datasourceUrl"),config.getOrDefault("schema","<default>"),
                config.getOrDefault("driverClassName",""),user,config.getOrDefault("password","")).stream()
                .map(value -> value==null?"-1:":value.length()+":"+value).collect(java.util.stream.Collectors.joining());
    }
    private static String inferResource(SppProject project, DeploymentEnvironment environment, String mode) {
        Set<String> resources = new LinkedHashSet<>();
        for (String name : environment.getDomains()) {
            var domain = project.getDomain(name); if (domain == null) continue;
            for (var backend : domain.getRuleBlock().getAppPhysicalBackends()) for (var binding : backend.getBindings())
                if (Set.of(AppPhysicalBinding.Kind.at,AppPhysicalBinding.Kind.xa,AppPhysicalBinding.Kind.saga).contains(binding.getKind()) && !binding.isAllTargets()) resources.add(binding.getTargetName());
        }
        return resources.size() == 1 ? resources.iterator().next() : "SAGA".equals(mode) ? "saga" : null;
    }
    private static void validateCoordinator(SppDomain domain, String mode, String resource, List<String> errors) {
        if (!Set.of("XA", "SEATA_AT").contains(mode)) return;
        var matches = domain.getRuleBlock().getAppPhysicalBackends().stream().filter(backend ->
                "seata".equals(backend.getAdapterName()) && backend.getBindings().stream().anyMatch(binding ->
                        (mode.equals("XA") ? binding.getKind().name().equals("xa") : binding.getKind() == AppPhysicalBinding.Kind.at)
                                && (binding.isAllTargets() || Objects.equals(resource,binding.getTargetName())))).toList();
        if (matches.size() != 1) errors.add("Domain " + domain.getName() + " " + mode + " needs one matching distributed coordinator backend");
        else if (mode.equals("XA") && !"XA".equals(matches.get(0).getConfiguration().get("datasourceProxyMode")))
            errors.add("XA requires PHY datasourceProxyMode = XA and XA-capable resources");
    }
}
