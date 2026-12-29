package com.servpp.sdk.basic;

import com.servpp.lang.models.*;
import com.servpp.lang.models.app.InterfaceDeclarations;
import com.servpp.lang.models.app.expr.ParticipantFactFlow;
import com.servpp.sdk.CompilationException;

import java.util.*;
import java.util.regex.Pattern;

import static com.servpp.lang.general.IConstance.ServiceType.*;
import static com.servpp.sdk.basic.SpringDomainEmitter.*;
import static com.servpp.sdk.basic.SpringProjectEmitter.unsupported;

/** The APP resource route and transport projection shared by standalone targets. */
final class ResourceRoutes {
    /** {@code pathSources} are the facts below a participant field that the path supplies (cart.buyer.membershipNumber):
     *  they are left out of the request shape of that field. */
    record Endpoint(String method, String path, boolean queryParameters, boolean createsRoot,
                    List<RestFact> pathFacts, List<RestFact> input, List<RestFact> response,
                    Set<String> requiredInputs, Set<String> pathSources, Endpoint legacyGet) { }

    @FunctionalInterface
    interface FieldUsage {
        FieldUse apply(SppServiceCall call, String participant, String field) throws CompilationException;
    }

    private final SppDomain domain;
    private final java.util.function.Function<String, List<String>> tableKeys;
    private final Paths paths;
    private final FieldUsage fieldUsage;

    ResourceRoutes(SppDomain domain, java.util.function.Function<String, List<String>> tableKeys,
                   Paths paths, FieldUsage fieldUsage) {
        this.domain = domain;
        this.tableKeys = tableKeys;
        this.paths = paths;
        this.fieldUsage = fieldUsage;
    }

    /** {@code chains} holds, per key, the fields from the participant to the key (one field, or buyer then membershipNumber). */
    private record ResourceParticipant(SppParameter parameter, SppClass model, List<String> keys, List<List<SppField>> chains) { }

    /** {@code through} is empty unless the fact is a key reached through a reference: then it holds the fields before
     *  {@code field} (buyer for cart.buyer.membershipNumber) and the fact only ever binds a path variable. */
    record RestFact(SppParameter participant, SppField field, String name, boolean required, List<SppField> through) {
        RestFact(SppParameter participant, SppField field, String name, boolean required) {
            this(participant, field, name, required, List.of());
        }

        String wirePath() {
            direct();
            return participant.getParticipantWireName() + (field == null ? "" : "." + field.getName());
        }

        String sourcePath() {
            direct();
            return participant.getName() + (field == null ? "" : "." + field.getName());
        }

        /** participant.buyer.membershipNumber: where the path value is written. */
        String throughPath() {
            var path = new StringBuilder(participant.getName());
            for (var step : through) path.append('.').append(step.getName());
            return path.append('.').append(field.getName()).toString();
        }

        private void direct() {
            if (!through.isEmpty())
                throw new IllegalStateException("a key reached through a reference is a path variable only: " + throughPath());
        }

        String type() throws CompilationException {
            return qualifiedType(field == null ? participant : field);
        }
    }

    private void resourceCalls(List<IServiceBodyStatement> statements, List<SppServiceCall> calls) {
        if (statements == null) return;
        for (var statement : statements) {
            if (statement instanceof SppServiceCall call) calls.add(call);
            else if (statement instanceof TransactionFailureBlock handler)
                resourceCalls(handler.getTransaction().getSppServiceCallList(), calls);
            else if (statement instanceof ServiceBaseBody block && !(statement instanceof ConditionalBlock))
                resourceCalls(block.getSppServiceCallList(), calls);
        }
    }

    private boolean initializedByRules(SppScenario scenario, SppParameter participant, SppField field)
            throws CompilationException {
        if (field.getArrayDimension() != 0 || field.getType() instanceof SppClass model && model.getType() != null)
            return false;
        return initializedByRules(scenario.getServiceBody().getSppServiceCallList(), participant.getName(), field.getName())
                == FieldUse.INITIALIZED;
    }

    enum FieldUse { UNUSED, INITIALIZED, INPUT }

    private FieldUse initializedByRules(List<IServiceBodyStatement> statements, String participant, String field)
            throws CompilationException {
        if (statements == null) return FieldUse.UNUSED;
        for (var statement : statements) {
            FieldUse use;
            if (statement instanceof SppServiceCall call) {
                use = fieldUsage.apply(call, participant, field);
            } else if (statement instanceof ServiceBaseBody block
                    && !(statement instanceof ConditionalBlock) && !(statement instanceof TransactionFailureBlock)
                    && !(statement instanceof LoopBlock)) {
                use = initializedByRules(block.getSppServiceCallList(), participant, field);
            } else {
                return FieldUse.INPUT;
            }
            if (use != FieldUse.UNUSED) return use;
        }
        return FieldUse.UNUSED;
    }

    private ResourceParticipant resource(SppParameter parameter) {
        if (parameter.getArrayDimension() != 0 || !(parameter.getType() instanceof SppClass model)
                || model.getType() == null) return null;
        var player = SharedPlayerBinding.player(domain, model);
        var table = tableKeys.apply(model.getName());
        if (table != null) player = model;
        else table = tableKeys.apply(player.getName());
        if (table == null) return null;
        var mapping = player == model ? null : SharedPlayerBinding.resolve(domain, player, model);
        var keys = new ArrayList<String>();
        var chains = new ArrayList<List<SppField>>();
        for (String key : table) {
            String property = key;
            if (mapping != null) property = mapping.fields().entrySet().stream()
                    .filter(field -> field.getValue().equals(key)).map(Map.Entry::getKey)
                    .findFirst().orElse(property);
            // A key reached through a reference (Cart.buyer -> buyer.membershipNumber) keeps the resource keyed.
            var chain = model.fieldChain(property);
            var field = chain == null ? null : chain.getLast();
            if (field == null || field.getArrayDimension() != 0
                    || field.getType() instanceof SppClass nested && nested.getType() != null) return null;
            keys.add(property);
            chains.add(chain);
        }
        return new ResourceParticipant(parameter, player, List.copyOf(keys), List.copyOf(chains));
    }

    Endpoint derive(SppScenario scenario, InterfaceDeclarations.Operation override)
            throws CompilationException {
        var participants = scenario.getServiceBody().getSppLocalVarList();
        var resources = new LinkedHashMap<String, ResourceParticipant>();
        for (var participant : participants) {
            var resource = resource(participant);
            if (resource != null) resources.put(participant.getName(), resource);
        }
        var calls = new ArrayList<SppServiceCall>();
        resourceCalls(scenario.getServiceBody().getSppServiceCallList(), calls);
        var identified = new LinkedHashSet<ResourceParticipant>();
        var lookedUp = new LinkedHashSet<ResourceParticipant>();
        var inserted = new LinkedHashSet<ResourceParticipant>();
        var changed = new LinkedHashSet<ResourceParticipant>();
        for (var call : calls) {
            var target = resources.get(call.getIdentityTarget());
            if (target != null) identified.add(target);
            var callee = call.getCallee();
            if (callee == null || !callee.isImplicitParticipantCrud() || call.getSppParameterList().isEmpty()) continue;
            target = resources.get(call.getSppParameterList().getFirst().getName());
            if (target == null) continue;
            if (callee.getServiceType() == query && !inserted.contains(target)) lookedUp.add(target);
            if ("insert".equals(callee.getPersistenceOperation())) inserted.add(target);
            if (callee.getServiceType() == update && !"insert".equals(callee.getPersistenceOperation()))
                changed.add(target);
        }
        String scenarioName = scenario.getFuncName();
        boolean read = scenario.isReadonly() || !scenario.isUpdateEntry()
                && calls.stream().anyMatch(call -> call.getCallee() != null && call.getCallee().getServiceType() == query);
        String method = override == null ? null : override.method();
        if (method == null) method = read ? "GET" : "POST";
        boolean queryParameters = method.equals("GET") || method.equals("DELETE");
        var existing = !identified.isEmpty() ? identified.getFirst()
                : !lookedUp.isEmpty() ? lookedUp.getFirst() : resources.values().stream().findFirst().orElse(null);
        var created = inserted.isEmpty() ? null : inserted.getFirst();
        boolean createsRoot = !read && created != null && (existing == null || !changed.contains(existing));
        var primary = createsRoot ? created : existing;
        boolean keyed = primary != null && !createsRoot
                && (identified.contains(primary) || lookedUp.contains(primary) || !read);
        String operation = kebab(scenarioName);
        String path = primary == null ? "/" + kebab(domain.getName()) : "/" + collection(primary.model().getName());
        // Placeholders are named once the path facts have their final names (below).
        if (keyed) for (int index = 0; index < primary.keys().size(); index++) path += "/{" + placeholderMark(index) + "}";
        if (!read && !createsRoot) {
            String model = primary == null ? "" : "-" + kebab(primary.model().getName());
            if (!model.isEmpty() && operation.endsWith(model)) operation = operation.substring(0, operation.length() - model.length());
            if (keyed && created != null && operation.startsWith("add-")
                    && created.model().getName().startsWith(primary.model().getName())) {
                operation = collection(created.model().getName().substring(primary.model().getName().length()));
            }
            path += "/" + operation;
        } else if (primary == null) path += "/" + operation;
        Set<String> overriddenKeys = null;
        if (override != null && override.path() != null) {
            path = "/" + domain.getName() + "/" + override.path();
            overriddenKeys = new LinkedHashSet<>();
            var placeholders = Pattern.compile("\\{([^}]+)}").matcher(path);
            while (placeholders.find()) overriddenKeys.add(placeholders.group(1));
            if (!overriddenKeys.isEmpty()) explicitPlaceholders(scenarioName, primary, overriddenKeys);
            paths.reserveResourcePath(method, path);
        } else path = paths.resourcePath(method, path, kebab(scenarioName), kebab(domain.getName()));

        // A key reached through a reference is in the path exactly when a direct key would be (keyed, or named by
        // the APP path). Its leaf then comes only from the path, so it no longer makes the reference a request input.
        var throughKeys = new LinkedHashMap<String, List<SppField>>();
        if (primary != null) for (int index = 0; index < primary.keys().size(); index++) {
            String key = primary.keys().get(index);
            if (primary.chains().get(index).size() > 1
                    && (overriddenKeys == null ? keyed : overriddenKeys.contains(pathVariable(key))))
                throughKeys.put(key, primary.chains().get(index));
        }
        var pathSources = new LinkedHashSet<String>();
        if (primary != null) for (String key : throughKeys.keySet()) pathSources.add(primary.parameter().getName() + "." + key);
        var requiredInputs = ParticipantFactFlow.requestInputs(scenario);
        if (!pathSources.isEmpty()) {
            var remaining = new LinkedHashSet<>(requiredInputs);
            remaining.removeAll(pathSources);
            requiredInputs = Set.copyOf(remaining);
        }
        var pathFacts = new ArrayList<RestFact>();
        var keyFacts = new LinkedHashMap<String, RestFact>();
        var input = new ArrayList<RestFact>();
        var response = new ArrayList<RestFact>();
        var names = new HashSet<String>();
        var ordered = new ArrayList<SppParameter>(participants);
        if (primary != null) {
            ordered.remove(primary.parameter());
            ordered.addFirst(primary.parameter());
        }
        for (var participant : ordered) {
            ResourceParticipant resource = resources.get(participant.getName());
            if (participant.getArrayDimension() == 0 && participant.getType() instanceof SppClass model
                    && model.getType() != null) {
                for (var field : model.getSppFieldList()) {
                    if (field.isSyntheticRolePerformer() || field.isSystemResult()) continue;
                    boolean key = resource != null && resource.keys().contains(field.getName());
                    boolean inPath = resource == primary && key && (overriddenKeys == null
                            ? keyed : overriddenKeys.contains(field.getName()));
                    boolean required = ParticipantFactFlow.requires(requiredInputs,
                            participant.getName() + "." + field.getName(), field);
                    var fact = new RestFact(participant, field, field.getName(), inPath || required);
                    response.add(fact);
                    if (resource == primary) for (var entry : throughKeys.entrySet()) {
                        var chain = entry.getValue();
                        if (chain.getFirst() != field) continue;
                        var through = new RestFact(participant, chain.getLast(), pathVariable(entry.getKey()), true,
                                chain.subList(0, chain.size() - 1));
                        pathFacts.add(through);
                        keyFacts.put(entry.getKey(), through);
                    }
                    if (inPath) {
                        pathFacts.add(fact);
                        keyFacts.put(field.getName(), fact);
                    }
                    else if (required || key || !identified.contains(resource) && !initializedByRules(scenario, participant, field))
                        input.add(fact);
                }
            } else {
                var fact = new RestFact(participant, null, participant.getParticipantWireName(),
                        ParticipantFactFlow.requires(requiredInputs, participant.getName()));
                response.add(fact);
                if (!queryParameters || participant.getArrayDimension() == 0) input.add(fact);
            }
        }
        var renamed = new LinkedHashMap<RestFact, RestFact>();
        for (var group : List.of(pathFacts, input)) {
            for (var fact : group) {
                if (!renamed.containsKey(fact))
                    renamed.put(fact, new RestFact(fact.participant(), fact.field(), factName(names, fact.participant(), fact.name()),
                            fact.required(), fact.through()));
            }
        }
        pathFacts.replaceAll(renamed::get);
        input.replaceAll(renamed::get);
        keyFacts.replaceAll((key, fact) -> renamed.get(fact));
        if (overriddenKeys == null && keyed) {
            for (int index = 0; index < primary.keys().size(); index++) {
                String key = primary.keys().get(index);
                var fact = keyFacts.get(key);
                // A key field the loop skips (a synthetic performer) keeps the name it always had.
                path = path.replace("{" + placeholderMark(index) + "}", "{" + (fact == null ? pathVariable(key) : fact.name()) + "}");
            }
        } else if (overriddenKeys != null && !overriddenKeys.isEmpty()) {
            // Check the declared keys after naming. A skipped field has no fact to visit in pathFacts.
            for (String key : primary.keys()) {
                String name = pathVariable(key);
                if (!overriddenKeys.contains(name)) continue;
                var fact = keyFacts.get(key);
                if (fact == null)
                    throw unsupported("APP REST path placeholder {" + name + "} on " + scenarioName
                            + " has no path binding for key " + key + ". Use an exposed key or declare @payload request mappings");
                if (!name.equals(fact.name()))
                    throw unsupported("APP REST path placeholder {" + name + "} on " + scenarioName
                            + " has an internal binding error for key " + key
                            + " during naming (expected {" + name + "}, generated {" + fact.name() + "})");
            }
        }
        var original = new Endpoint(method, path, queryParameters, createsRoot, pathFacts, input, response, requiredInputs,
                Set.copyOf(pathSources), null);
        if (!read || override != null && override.method() != null) return original;
        // The old GET could not carry participant arrays. A calculation may consume them,
        // while a collection populated by a query is normally an output.
        var body = new ArrayList<>(input);
        for (var fact : response)
            if (fact.field() == null && fact.participant().getArrayDimension() > 0
                    && !queryOutput(calls, fact.participant())) body.add(fact);
        if (body.isEmpty()) return original;

        // Allocate the old GET first, so later GET collisions keep their existing paths.
        // Keep unkeyed collection POSTs free for creates regardless of scenario order.
        String postPath = path;
        if (overriddenKeys != null) paths.reserveResourcePath("POST", postPath);
        else {
            String suffix = "/" + kebab(scenarioName);
            if (primary != null && !keyed && !postPath.endsWith(suffix)) postPath += suffix;
            postPath = paths.resourcePath("POST", postPath, kebab(scenarioName), kebab(domain.getName()));
        }
        return new Endpoint("POST", postPath, false, false, pathFacts, body, response, requiredInputs,
                Set.copyOf(pathSources), original);
    }

    static Map<SppParameter, List<RestFact>> byParticipant(List<RestFact> facts) {
        var groups = new LinkedHashMap<SppParameter, List<RestFact>>();
        for (var fact : facts) groups.computeIfAbsent(fact.participant(), ignored -> new ArrayList<>()).add(fact);
        return groups;
    }

    private static boolean queryOutput(List<SppServiceCall> calls, SppParameter array) {
        for (var call : calls) {
            var arguments = call.getSppParameterList();
            for (int index = 0; index < arguments.size(); index++) {
                if (!arguments.get(index).getName().equals(array.getName())) continue;
                var service = call.getCallee();
                if (service == null || service.getServiceType() != query) return false;
                var scope = service.getScopeItem();
                if (scope == null) return true;
                int position = index;
                if (scope.getRepositoryHydrationRules().stream().flatMap(rule -> rule.keyTargets().stream())
                        .anyMatch(key -> !key.isConstant() && key.argumentIndex() == position)) return false;
                return !scope.hasQueryBindings() || scope.getQueryBindings().stream()
                        .anyMatch(rule -> rule.argumentIndex() == position);
            }
        }
        return false;
    }

    private static String factName(Set<String> names, SppParameter participant, String field) throws CompilationException {
        String name = identifier(field);
        if (names.add(name)) return name;
        String prefixed = variable(participant.getName()) + upper(name);
        String unique = prefixed;
        for (int suffix = 2; !names.add(unique); suffix++) unique = prefixed + suffix;
        return unique;
    }

    /** A temporary placeholder; it never contains '.', so route reservation sees an ordinary variable. */
    private static String placeholderMark(int index) {
        return "\u0000" + index;
    }

    /** The placeholders an APP path may use are the keys' path variable names (buyerMembershipNumber), as written. */
    private static void explicitPlaceholders(String scenario, ResourceParticipant primary, Set<String> placeholders)
            throws CompilationException {
        for (String placeholder : placeholders)
            if (primary != null && placeholder.contains(".") && primary.keys().contains(placeholder))
                throw unsupported("APP REST path placeholder {" + placeholder + "} on " + scenario
                        + "; write {" + pathVariable(placeholder) + "}, a path variable cannot contain '.'");
        if (primary == null) throw unsupported("APP REST path must use primary key names on " + scenario
                + " or declare @payload request mappings");
        var names = new LinkedHashMap<String, String>();
        for (String key : primary.keys()) {
            String name = pathVariable(key);
            String other = names.putIfAbsent(name, key);
            if (other != null && placeholders.contains(name))
                throw unsupported("APP REST path placeholder {" + name + "} on " + scenario + " is ambiguous: keys "
                        + other + " and " + key + " both have that name");
        }
        if (!names.keySet().containsAll(placeholders))
            throw unsupported("APP REST path must use primary key names on " + scenario
                    + " or declare @payload request mappings");
    }

    /** A key reached through a reference (buyer.membershipNumber) becomes buyerMembershipNumber: Spring rejects '.' in a
     *  captured variable name and path-to-regexp would read ":buyer" followed by the literal ".membershipNumber". */
    static String pathVariable(String key) {
        var name = new StringBuilder();
        for (String part : key.split("\\.")) {
            if (part.isEmpty()) continue;
            name.append(name.isEmpty() ? part : Character.toUpperCase(part.charAt(0)) + part.substring(1));
        }
        return name.toString();
    }

    private static String kebab(String name) {
        return name.replaceAll("([A-Z]+)([A-Z][a-z])", "$1-$2")
                .replaceAll("([a-z0-9])([A-Z])", "$1-$2").replace('_', '-').toLowerCase(Locale.ROOT);
    }

    static String collection(String name) {
        String word = kebab(name);
        // Inflect only the last word. Preserve plural nouns such as Terms and Limits.
        String noun = word.substring(word.lastIndexOf('-') + 1);
        if (noun.equals("analysis") || noun.equals("basis") || noun.equals("crisis"))
            return word.substring(0, word.length() - 2) + "es";
        if (noun.endsWith("s") && !noun.endsWith("ss") && !noun.endsWith("us")) return word;
        if (word.matches(".*[^aeiou]y$")) return word.substring(0, word.length() - 1) + "ies";
        return word + (word.matches(".*(s|x|z|ch|sh)$") ? "es" : "s");
    }

    static final class Paths {
        private final Set<String> resourcePaths = new HashSet<>();
        private final Set<String> explicit = new HashSet<>();

        // Protect APP routes even when the convention-based controller is emitted first.
        void preferDeclared(Collection<SppDomain> domains) {
            for (var domain : domains) {
                var web = domain.getRuleBlock().getWebServiceNames();
                for (var unit : domain.getMapsOfClass().values()) {
                    if (!(unit instanceof SppScenario scenario) || !web.contains(scenario.getFuncName())) continue;
                    for (var operation : InterfaceDeclarations.operations(scenario)) {
                        if (operation.path() == null) continue;
                        String path = "/" + domain.getName() + "/" + operation.path();
                        if (operation.method() != null) explicit.add(resourceRouteKey(operation.method(), path));
                        else if (operation.hasRequestMapping()) explicit.add(resourceRouteKey("PUT", path));
                        else {
                            explicit.add(resourceRouteKey("GET", path));
                            explicit.add(resourceRouteKey("POST", path));
                        }
                    }
                }
            }
        }

        private static String resourceRouteKey(String method, String path) {
            return method + " " + path.replaceAll("\\{[^}]+}", "{}");
        }

        void reserveResourcePath(String method, String path) throws CompilationException {
            if (!resourcePaths.add(resourceRouteKey(method, path)))
                throw unsupported("duplicate APP REST route " + method + " " + path);
        }

        String resourcePath(String method, String path, String operation, String domain) throws CompilationException {
            for (String candidate : List.of(path, path + "/" + operation, "/" + domain + path + "/" + operation)) {
                String key = resourceRouteKey(method, candidate);
                if (!explicit.contains(key) && resourcePaths.add(key)) return candidate;
            }
            throw unsupported("duplicate REST route for " + domain + "." + operation + " (" + method + " " + path + ")");
        }
    }
}
