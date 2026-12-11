package com.servpp.lang.models;

import com.servpp.calc.CalcBudget;
import com.servpp.calc.CalcInterpreter;
import com.servpp.calc.CalcNumbers;
import com.servpp.calc.CanonicalJson;
import com.servpp.lang.general.IConstance;
import com.servpp.lang.models.app.*;
import com.servpp.lang.models.app.expr.*;
import com.servpp.pushdown.PushdownException;
import com.servpp.pushdown.PushdownVerifier;

import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;

import static com.servpp.calc.CalcTree.*;

/** Binds APP pushdown declarations against the resolved domain and lowers their checked SPP bodies. */
public final class PushdownCompiler {
    public static final String HOSTED_ADAPTER = "qservicePool";
    public record Declaration(String calculate, String pool) { }
    public record Artifacts(Map<String, Object> calculation, Map<String, Object> pool) { }
    private record Read(SppServiceCall call, RepositoryHydrationRule rule) { }
    private record CallSite(SppServiceCall call, Map<String, Set<Read>> reads, List<SppServiceCall> writes) { }
    private record Symbol(SppLocalVar variable, String parameter, boolean pool, boolean created) { }

    private final SppDomain domain;
    private final Declaration declaration;
    private final SppService service;
    private final AppRepositoryAdapter repository;
    private final List<String> errors;
    private final Map<String, AppTable> tables;
    private final Map<String, Map<String, Object>> queries = new LinkedHashMap<>();
    private final Map<String, String> prefabs = new LinkedHashMap<>();
    private final Set<String> readParameters = new LinkedHashSet<>();
    private final Set<String> poolParameters = new LinkedHashSet<>();
    private final Set<String> written = new LinkedHashSet<>();
    private final Set<String> referenced = new LinkedHashSet<>();
    private AppTable table;
    private int maxRead;

    private PushdownCompiler(SppDomain domain, Declaration declaration, SppService service,
                             AppRepositoryAdapter repository, List<String> errors) {
        this.domain = domain;
        this.declaration = declaration;
        this.service = service;
        this.repository = repository;
        this.errors = errors;
        this.tables = domain.getRuleBlock().getAppTables().stream().flatMap(group -> group.getAppTableList().stream())
                .filter(t -> t.getEntity() != null)
                .collect(Collectors.toMap(t -> t.getEntity().getName(), t -> t, (a, b) -> a, LinkedHashMap::new));
    }

    public static Map<String, Artifacts> compile(SppDomain domain, List<String> errors) {
        var rules = domain.getRuleBlock();
        var declarations = new LinkedHashMap<String, Declaration>();
        var repositories = new LinkedHashMap<String, AppRepositoryAdapter>();
        rules.getAppRepositoryAdapters().forEach(repository -> repositories.putIfAbsent(repository.getName(), repository));
        var services = new LinkedHashMap<String, SppService>();
        for (var unit : domain.getMapsOfClass().values()) {
            if (unit instanceof SppService service && !(unit instanceof SppRoleMapper))
                services.putIfAbsent(service.getFuncName(), service);
        }
        for (Declaration declaration : rules.getPushdowns()) {
            if (declarations.putIfAbsent(declaration.calculate(), declaration) != null)
                error(domain, errors, declaration, "TARGET_UNKNOWN", "Duplicate pushdown for " + declaration.calculate());
        }
        if (declarations.isEmpty() && repositories.values().stream().noneMatch(PushdownCompiler::hosted)) return Map.of();
        for (var repository : repositories.values()) {
            if (hosted(repository) && declarations.values().stream().noneMatch(value -> value.pool().equals(repository.getName()))) {
                error(domain, errors, repository, "REQUIRED", "Hosted repository " + repository.getName()
                        + " requires a pushdown declaration.");
            }
        }

        var sites = new ArrayList<CallSite>();
        for (SppService service : services.values()) if (service instanceof SppScenario)
            scan(domain, errors, service.getServiceBody().getSppServiceCallList(), new LinkedHashMap<>(),
                    declarations, repositories, sites, 0, false);
        var artifacts = new LinkedHashMap<String, Artifacts>();
        for (Declaration declaration : declarations.values()) {
            var service = services.get(declaration.calculate());
            var repository = repositories.get(declaration.pool());
            if (service == null || service instanceof SppScenario || (service.getServiceType() != IConstance.ServiceType.calculate
                    && !service.isDeclaredQuantumService())
                    || !service.hasBusinessImplementation() || repository == null) {
                error(domain, errors, declaration, "TARGET_UNKNOWN",
                        "Expected an atomic calculate or quantum update with a body and a resolved PHY repository: " + declaration.calculate()
                                + " to " + declaration.pool());
                continue;
            }
            var compiler = new PushdownCompiler(domain, declaration, service, repository, errors);
            var artifact = compiler.lower(sites.stream().filter(site -> callee(site.call()).equals(service.getFuncName())).toList());
            if (artifact != null) artifacts.put(declaration.calculate(), artifact);
        }
        if (errors.isEmpty()) artifacts.forEach((name, artifact) -> {
            var calculation = artifact.calculation();
            int read = map(calculation, "queries").values().stream().mapToInt(q -> integer(map(q), "first")).max().orElseThrow();
            services.get(name).setPushdownReadLimit(read);
        });
        return Collections.unmodifiableMap(artifacts);
    }

    private static boolean hosted(AppRepositoryAdapter repository) {
        return repository != null && HOSTED_ADAPTER.equals(repository.getAdapterName());
    }

    private static String callee(SppServiceCall call) {
        return call.getCallee() == null ? "" : call.getCallee().getFuncName();
    }

    private static int scan(SppDomain domain, List<String> errors, List<IServiceBodyStatement> body,
                            Map<String, Set<Read>> reads, Map<String, Declaration> declarations,
                            Map<String, AppRepositoryAdapter> repositories, List<CallSite> sites,
                            int pushed, boolean transaction) {
        if (body == null) return pushed;
        for (int index = 0; index < body.size(); index++) {
            var statement = body.get(index);
            switch (statement) {
                case TransactionBlock block -> scan(domain, errors, block.getSppServiceCallList(), new LinkedHashMap<>(reads),
                        declarations, repositories, sites, 0, true);
                case ConditionalBlock conditional -> {
                    var left = new LinkedHashMap<>(reads);
                    var right = new LinkedHashMap<>(reads);
                    int thenCount = scan(domain, errors, conditional.getThenStatements(), left, declarations, repositories, sites, pushed, transaction);
                    int elseCount = scan(domain, errors, conditional.getElseStatements(), right, declarations, repositories, sites, pushed, transaction);
                    reads.clear();
                    var names = new LinkedHashSet<>(left.keySet());
                    names.addAll(right.keySet());
                    for (String name : names) {
                        var origins = new LinkedHashSet<>(left.getOrDefault(name, Collections.singleton(null)));
                        origins.addAll(right.getOrDefault(name, Collections.singleton(null)));
                        reads.put(name, Collections.unmodifiableSet(origins));
                    }
                    pushed = Math.max(thenCount, elseCount);
                }
                case SppServiceCall call when call.getCallee() != null -> {
                    var target = call.getCallee();
                    if (declarations.containsKey(callee(call))) {
                        if (!transaction || ++pushed > 1) error(domain, errors, call, "POOL_QUERY_COUNT",
                                "A transaction must contain at most one pushdown invocation.");
                        var writes = new ArrayList<SppServiceCall>();
                        collectWrites(body.subList(index + 1, body.size()), writes);
                        sites.add(new CallSite(call, new LinkedHashMap<>(reads), writes));
                    } else if (target.getServiceType() == IConstance.ServiceType.calculate) {
                        for (var argument : call.getSppParameterList()) {
                            var origins = reads.getOrDefault(argument.getName(), Set.of());
                            if (origins.stream().filter(Objects::nonNull).anyMatch(read -> read.rule().repositoryName() != null
                                    && hosted(repositories.get(read.rule().repositoryName()))))
                                error(domain, errors, call, "REQUIRED", callee(call) + " reads a hosted pool and needs a pushdown declaration.");
                        }
                    }
                    var scope = target.getScopeItem();
                    if (scope != null) for (var rule : scope.getRepositoryHydrationRules()) {
                        int output = parameterIndex(target, rule.responseMethodName());
                        if (output >= 0 && output < call.getSppParameterList().size()) {
                            var actual = call.getSppParameterList().get(output).getName();
                            reads.put(actual, Set.of(new Read(call, rule)));
                        }
                    }
                    if (call.getGuardStatements() != null) {
                        var guarded = new LinkedHashMap<>(reads);
                        pushed = Math.max(pushed, scan(domain, errors, call.getGuardStatements(), guarded,
                                declarations, repositories, sites, pushed, transaction));
                        guarded.forEach((name, origins) -> {
                            if (!origins.equals(reads.get(name))) {
                                var alternatives = new LinkedHashSet<>(origins);
                                alternatives.addAll(reads.getOrDefault(name, Collections.singleton(null)));
                                reads.put(name, Collections.unmodifiableSet(alternatives));
                            }
                        });
                    }
                }
                case ServiceBaseBody block -> pushed = scan(domain, errors, block.getSppServiceCallList(), reads,
                        declarations, repositories, sites, pushed, transaction);
                default -> { }
            }
        }
        return pushed;
    }

    private static void collectWrites(List<IServiceBodyStatement> body, List<SppServiceCall> writes) {
        if (body == null) return;
        for (var statement : body) {
            if (statement instanceof SppServiceCall call && call.getCallee() != null && call.getCallee().getScopeItem() != null
                    && !call.getCallee().getScopeItem().getPersistenceRules().isEmpty()) writes.add(call);
            if (statement instanceof ServiceBaseBody block && !(statement instanceof TransactionBlock))
                collectWrites(block.getSppServiceCallList(), writes);
        }
    }

    private Artifacts lower(List<CallSite> sites) {
        int before = errors.size();
        if (hosted(repository)) validateConfiguredBackend();
        if (service.hasLocalServiceBinding()) add(declaration, "IMPURE", "Cannot push down a delegated calculate.");
        for (CallSite site : sites) identifyQueries(site);
        if (queries.isEmpty()) add(declaration, "POOL_QUERY_COUNT", "No locked pool query is bound to this calculate.");
        var symbols = new LinkedHashMap<String, Symbol>();
        for (var parameter : parameters()) {
            boolean pool = poolParameters.contains(parameter.getName()) || table != null && belongsToPool(parameter.getType());
            symbols.put(parameter.getName(), new Symbol(parameter, parameter.getName(), pool, false));
        }
        List<Map<String, Object>> body = statements(service.getDeclaredJavaStatements(), symbols, false);
        if (table == null && !queries.isEmpty()) add(declaration, "POOL_SCHEMA", "Pool query has no APP entity table.");
        for (var parameter : parameters()) {
            String name = parameter.getName();
            if (parameter.getArrayDimension() > 0 && !readParameters.contains(name)
                    && (!written.contains(name) || referenced.contains(name)))
                add(declaration, "POOL_QUERY_COUNT", "Collection " + name + " must be a locked input or a calculate-produced output.");
        }
        for (CallSite site : sites) validatePersistence(site, symbols);
        if (errors.size() != before || table == null) return null;

        Map<String, Object> pool = pool();
        if (errors.size() != before) return null;
        var parameters = parameters().stream().map(parameter -> {
            String name = parameter.getName();
            String mode = written.contains(name) ? referenced.contains(name) || readParameters.contains(name) ? "inout" : "out" : "in";
            return object("name", name, "type", type(parameter, new HashSet<>()), "mode", mode);
        }).toList();
        var calculation = object("format", "spp-calc/1", "name", service.getFuncName(),
                "pool", object("name", declaration.pool(), "schemaHash", CanonicalJson.hash(CanonicalJson.encode(pool))),
                "parameters", parameters, "queries", queries, "prefabs", prefabs, "body", body);
        if (errors.size() != before) return null;
        try {
            PushdownVerifier.verify(calculation, pool, CalcBudget.MAX_POOL_READ, CalcBudget.MAX_STEPS, CalcBudget.MAX_LEGS);
        } catch (PushdownException failure) {
            add(declaration, failure.code().substring("SPP_PUSHDOWN_".length()), failure.detail());
        }
        return errors.size() == before ? new Artifacts(calculation, pool) : null;
    }

    private void validateConfiguredBackend() {
        var config = repository.getConfiguration();
        // An endpoint capability is verified by calc deploy. Reject explicitly incompatible PHY advertisements early.
        if (config.containsKey("capabilities") && !Arrays.asList(config.get("capabilities").split("[, ]+")).contains("HOSTED_CALCULATE")
                || config.containsKey("artifactVersions") && !Arrays.asList(config.get("artifactVersions").split("[, ]+")).contains("spp-calc/1"))
            add(declaration, "BACKEND_UNSUPPORTED", "The PHY repository excludes HOSTED_CALCULATE or spp-calc/1.");
    }

    private void identifyQueries(CallSite site) {
        int collectionReads = 0;
        int scalarReads = 0;
        var slots = java.util.stream.IntStream.range(0, Math.min(parameters().size(), site.call().getSppParameterList().size()))
                .boxed().sorted(Comparator.comparing(slot -> parameters().get(slot).getArrayDimension() == 0)).toList();
        for (int slot : slots) {
            var parameter = parameters().get(slot);
            String actual = site.call().getSppParameterList().get(slot).getName();
            var sources = site.reads().getOrDefault(actual, Set.of());
            var candidates = sources.stream().filter(Objects::nonNull).filter(read -> {
                var rule = read.rule();
                return parameter.getArrayDimension() != 0 || tableFor(rule.objectType()) != null
                        && tableFor(rule.objectType()) == tableFor(parameter.getType().getName());
            }).toList();
            if (candidates.isEmpty()) continue;
            // Scalar preconditions and taker facts are inputs. A scalar pool read binds when it has the pool row type.
            if (parameter.getArrayDimension() == 0 && candidates.stream().noneMatch(read -> {
                var target = tableFor(read.rule().objectType());
                return target != null && (target == table || table == null && scalarIndex(read.rule(), target) != null
                        || service.getDeclaredJavaStatements().stream().anyMatch(statement -> writesParticipant(statement, parameter.getName())));
            })) continue;
            if (parameter.getArrayDimension() == 0) scalarReads++; else collectionReads++;
            if (sources.stream().anyMatch(Objects::isNull)) add(site.call(), "POOL_QUERY_COUNT", "A path to the calculate lacks a pool read for " + actual);
            readParameters.add(parameter.getName());
            poolParameters.add(parameter.getName());
            for (Read read : candidates) {
                String name = callee(read.call());
                query(site, parameter, read, name);
            }
        }
        if (collectionReads > 1 || scalarReads > 1 || collectionReads + scalarReads == 0)
            add(site.call(), "POOL_QUERY_COUNT", "Each invocation needs one bounded collection read or one locked unique-key read.");
    }

    private static String scalarIndex(RepositoryHydrationRule rule, AppTable table) {
        if (rule.keyTargets().isEmpty() || rule.keyTargets().stream().anyMatch(key -> key.op() != RepositoryHydrationRule.Op.EQ))
            return null;
        var fields = rule.keyTargets().stream().map(RepositoryHydrationRule.KeyTarget::getRepositoryObjectIdPath)
                .collect(Collectors.toSet());
        if (fields.size() != rule.keyTargets().size()) return null;
        if (fields.equals(Set.copyOf(keys(table)))) return "$primary";
        return table.getAppIndexes().stream()
                .filter(index -> index.isUnique() && fields.equals(Set.copyOf(indexFields(index))))
                .map(AppIndex::getName).sorted().findFirst().orElse(null);
    }

    private static boolean writesParticipant(IJavaStatement statement, String name) {
        if (statement instanceof AssignExpression assignment && assignment.getLeft() instanceof Reference reference)
            return reference.getValue().startsWith(name + ".");
        if (statement instanceof CalculationRule rule)
            return java.util.stream.Stream.concat(rule.getWhenTrue().stream(), rule.getWhenFalse().stream())
                    .anyMatch(child -> writesParticipant(child, name));
        if (statement instanceof CalculationControl control) return control.body.stream().anyMatch(child -> writesParticipant(child, name));
        return false;
    }

    private void query(CallSite site, SppLocalVar parameter, Read read, String name) {
        var rule = read.rule();
        var scope = read.call().getCallee().getScopeItem();
        if (!Objects.equals(rule.repositoryName(), declaration.pool()))
            add(read.call(), "POOL_MISMATCH", "Query " + name + " must use " + declaration.pool());
        if (!scope.isRepositoryReadLocked()) add(read.call(), "POOL_UNLOCKED", "Query " + name + " requires for update.");
        AppTable candidate = tableFor(rule.objectType());
        if (candidate == null || table != null && candidate != table) {
            add(read.call(), "POOL_SCHEMA", "The locked queries must address a single APP entity table.");
            return;
        }
        table = candidate;
        var keys = keys(table);
        var fields = rule.keyTargets().stream().map(RepositoryHydrationRule.KeyTarget::getRepositoryObjectIdPath).toList();
        boolean scalar = parameter.getArrayDimension() == 0;
        int first = scalar ? 1 : rule.limit();
        String scalarIndex = scalar ? scalarIndex(rule, table) : null;
        if (first <= 0 || first > CalcBudget.MAX_POOL_READ || scalar && scalarIndex == null) {
            add(read.call(), "POOL_UNBOUNDED", "Use first 1.." + CalcBudget.MAX_POOL_READ + " or equality on every column of a unique key.");
            return;
        }
        maxRead = Math.max(maxRead, first);
        var range = rule.keyTargets().stream().filter(key -> key.op() != RepositoryHydrationRule.Op.EQ).toList();
        if (range.size() > 1 || range.stream().anyMatch(key -> key.op() == RepositoryHydrationRule.Op.IN)) {
            add(read.call(), "POOL_SCHEMA", "Only index equality and one ordered range term are supported.");
            return;
        }
        var prefix = new LinkedHashSet<>(fields);
        String rangeField = range.isEmpty() ? null : range.getFirst().getRepositoryObjectIdPath();
        prefix.remove(rangeField);
        String index = "$primary";
        List<String> indexFields = keys;
        if (!"$primary".equals(scalarIndex) && (scalar || !matchesIndex(indexFields, prefix, rangeField))) {
            var chosen = table.getAppIndexes().stream().filter(i -> scalar
                            ? i.getName().equals(scalarIndex) : matchesIndex(indexFields(i), prefix, rangeField))
                    .sorted(Comparator.comparing(AppIndex::getName)).findFirst().orElse(null);
            if (chosen == null) {
                add(read.call(), "POOL_SCHEMA", "No named index supplies the query's equality prefix and range column.");
                return;
            }
            index = chosen.getName();
            indexFields = indexFields(chosen);
        }
        var terms = new ArrayList<Map<String, Object>>();
        for (String field : indexFields) for (var target : rule.keyTargets())
            if (field.equals(target.getRepositoryObjectIdPath())) {
                Map<String, Object> value = queryValue(site, read, target);
                if (value != null) terms.add(object("field", field, "op", target.op().name(), "value", value));
            }
        var order = new ArrayList<Map<String, Object>>();
        if (rangeField != null) order.add(object("field", rangeField, "direction", rule.descending() ? "DESC" : "ASC"));
        for (String key : keys) if (!key.equals(rangeField)) order.add(object("field", key, "direction", "ASC"));
        var query = object("target", parameter.getName(), "terms", terms, "index", index, "first", first,
                "order", order, "forUpdate", true);
        var previous = queries.putIfAbsent(name, query);
        if (previous != null && !previous.equals(query))
            add(site.call(), "POOL_MISMATCH", "Query " + name + " has incompatible call bindings.");
    }

    private Map<String, Object> queryValue(CallSite site, Read read, RepositoryHydrationRule.KeyTarget key) {
        var rule = read.rule();
        var rewrite = rule.keyRewrites().get(key.repositoryObjectPath());
        if (rewrite == null) rewrite = rule.keyRewrites().get(key.getRepositoryObjectIdPath());
        if (rewrite != null && rewrite.size() == 1 && rewrite.getFirst().literal()) return checkedLiteral(rewrite.getFirst().text(), null, read.call());
        if (key.isConstant() || key.argumentIndex() < 0 || key.argumentIndex() >= read.call().getSppParameterList().size()) {
            add(read.call(), "POOL_SCHEMA", "Query operand is not a bound parameter field.");
            return null;
        }
        String actual = read.call().getSppParameterList().get(key.argumentIndex()).getName();
        String field = key.getObjectIdPath();
        for (int slot = 0; slot < site.call().getSppParameterList().size(); slot++) {
            if (actual.equals(site.call().getSppParameterList().get(slot).getName()))
                return ref(parameters().get(slot).getName() + (field.isEmpty() ? "" : "." + field));
        }
        add(read.call(), "POOL_SCHEMA", "Query input " + actual + " must also be passed to the calculate.");
        return null;
    }

    private static boolean matchesIndex(List<String> columns, Set<String> equality, String range) {
        return columns.size() >= equality.size() + (range == null ? 0 : 1)
                && Set.copyOf(columns.subList(0, equality.size())).equals(equality)
                && (range == null || columns.get(equality.size()).equals(range));
    }

    private void validatePersistence(CallSite site, Map<String, Symbol> symbols) {
        for (int slot = 0; slot < parameters().size() && slot < site.call().getSppParameterList().size(); slot++) {
            String name = parameters().get(slot).getName();
            if (!written.contains(name) || !symbols.get(name).pool()) continue;
            String actual = site.call().getSppParameterList().get(slot).getName();
            boolean matched = false;
            for (var call : site.writes()) for (var rule : call.getCallee().getScopeItem().getPersistenceRules()) {
                if (rule.argumentIndex() >= call.getSppParameterList().size()
                        || !actual.equals(call.getSppParameterList().get(rule.argumentIndex()).getName())) continue;
                String resource = call.getCallee().getScopeItem().getResourceId();
                if (resource == null) resource = domain.getRuleBlock().getDefaultUpdateResource();
                String expected = repository.getConfiguration().getOrDefault("persistenceResource", declaration.pool());
                if (!expected.equals(resource) || tableFor(rule.objectType()) != table)
                    add(call, "PERSIST_MISMATCH", "Persist " + actual + " through " + declaration.pool() + ".");
                else matched = true;
            }
            if (!matched) add(site.call(), "PERSIST_MISMATCH", "Pool output " + actual + " has no same-pool persist in this transaction.");
        }
    }

    private List<Map<String, Object>> statements(List<IJavaStatement> source, Map<String, Symbol> symbols, boolean loop) {
        var body = new ArrayList<Map<String, Object>>();
        if (source == null) return body;
        for (var statement : source) {
            switch (statement) {
                case CalculationServiceCall call -> add(call, "IMPURE", "Service call " + call.name + " is forbidden.");
                case CalculationRule rule -> body.add(object("op", "if", "test", expression(rule.getCondition(), symbols, rule, false),
                        "then", statements(List.copyOf(rule.getWhenTrue()), new LinkedHashMap<>(symbols), loop),
                        "else", statements(List.copyOf(rule.getWhenFalse()), new LinkedHashMap<>(symbols), loop)));
                case CalculationControl control -> control(control, symbols, loop, body);
                case RequireStatement require -> {
                    if (require.isQuantumConstraint() || !(require.getRejectionCode() instanceof EnumValue code)) {
                        add(require, "STATEMENT", "A pushed-down require needs a declared enum member as its rejection code.");
                    } else {
                        body.add(object("op", "require", "cond", expression(require.getCondition(), symbols, require, false),
                                "code", code.getValue()));
                    }
                }
                case AssignExpression assignment -> {
                    if (!(assignment.getLeft() instanceof Reference reference)) {
                        add(assignment, "WRITE_TARGET", "An assignment needs a declared local, pool field or result field.");
                        continue;
                    }
                    write(reference, symbols, assignment);
                    var value = expression(assignment.getRight(), symbols, assignment, false);
                    String compound = ((IAssignOperation) assignment.getOperation()).getAssocOperation();
                    var parts = path(reference.getValue());
                    var collectionSymbol = symbols.get(parts.getFirst());
                    SppLocalVar collectionField = reference instanceof CalculationReference resolved ? resolved.field : null;
                    boolean collection = parts.size() == 1
                            ? collectionSymbol != null && collectionSymbol.variable().getArrayDimension() > 0
                            : collectionField != null && collectionField.getArrayDimension() > 0;
                    if ("+".equals(compound) && collection) {
                        // xs += x appends one element (the same lowering as the former xs = append(xs, x))
                        value = object("kind", "append", "target", parts.size() == 1 ? ref(reference.getValue())
                                : expression(reference, symbols, assignment, false), "value", value);
                    } else if (compound != null && !compound.isBlank()) {
                        value = object("kind", "binary", "op", compound, "left",
                                expression(reference, symbols, assignment, false), "right", value);
                    }
                    body.add(object("op", "set", "target", path(reference.getValue()), "value", value));
                }
                case QuantumTransferStatement transfer -> {
                    endpoint(transfer.source(), symbols, transfer);
                    endpoint(transfer.destination(), symbols, transfer);
                    body.add(object("op", "transfer", "from", path(transfer.source().getValue()),
                            "to", path(transfer.destination().getValue()), "amount", expression(transfer.amount(), symbols, transfer, true)));
                }
                default -> add(statement, "STATEMENT", "This statement is outside the pushdown subset.");
            }
        }
        return body;
    }

    private void control(CalculationControl control, Map<String, Symbol> symbols, boolean loop, List<Map<String, Object>> body) {
        switch (control.kind) {
            case BLOCK -> body.addAll(statements(control.body, new LinkedHashMap<>(symbols), loop));
            case LOCAL -> {
                var variable = control.local;
                boolean created = control.condition instanceof ParticipantConstruction construction && !construction.isCollection();
                boolean pool = belongsToPool(variable.getType());
                var value = control.condition == null ? literal("null", null) : expression(control.condition, symbols, control, false);
                symbols.put(variable.getName(), new Symbol(variable, null, pool, created));
                body.add(object("op", "let", "name", variable.getName(), "type", type(variable, new HashSet<>()), "value", value));
                body.addAll(statements(control.body, symbols, loop));
            }
            case EACH -> {
                if (loop || !(control.condition instanceof Reference source) || !readParameters.contains(source.getValue())
                        || !symbols.containsKey(source.getValue()) || symbols.get(source.getValue()).variable().getArrayDimension() != 1) {
                    add(control, "LOOP_UNBOUNDED", "Only an unnested iteration over the locked pool collection is permitted.");
                    return;
                }
                var member = new LinkedHashMap<>(symbols);
                member.put(control.local.getName(), new Symbol(control.local, source.getValue(), true, false));
                body.add(object("op", "for", "name", control.local.getName(), "source", path(source.getValue()),
                        "body", statements(control.body, member, true)));
            }
            case WHILE, FOR -> add(control, "LOOP_UNBOUNDED", "Only enhanced for over a locked pool collection is permitted.");
            case BREAK -> {
                if (!loop) add(control, "STATEMENT", "break must be within a pool iteration.");
                body.add(object("op", "break"));
            }
            case EMPTY -> { }
            default -> add(control, "STATEMENT", control.kind + " is outside the pushdown subset.");
        }
    }

    private void write(Reference reference, Map<String, Symbol> symbols, Object at) {
        var parts = path(reference.getValue());
        var symbol = symbols.get(parts.getFirst());
        SppLocalVar field = reference instanceof CalculationReference resolved ? resolved.field : null;
        if (symbol == null || parts.size() > 2 || field instanceof SppField f && f.isQuantum()
                || parts.size() > 1 && (!symbol.pool() && !isResult(symbol)
                        || symbol.pool() && !symbol.created() && symbol.parameter() == null)
                || parts.size() == 1 && symbol.parameter() != null && symbol.variable().getArrayDimension() == 0) {
            add(at, "WRITE_TARGET", "Cannot write " + reference.getValue());
            return;
        }
        if (symbol.parameter() != null) written.add(symbol.parameter());
    }

    private boolean isResult(Symbol symbol) {
        return symbol.variable().getType() instanceof SppClass type && type.getType() == IConstance.CompilationUnitType.role
                && tableFor(type.getName()) == null && !type.getSppFieldList().stream().anyMatch(SppField::isQuantum);
    }

    private void endpoint(Reference reference, Map<String, Symbol> symbols, Object at) {
        var parts = path(reference.getValue());
        var symbol = symbols.get(parts.getFirst());
        if (!(reference instanceof CalculationReference resolved) || !(resolved.field instanceof SppField field) || !field.isQuantum()
                || NumericBinding.dimensions(field.getDeclaredNumericSpecification()) == null
                || symbol == null || parts.size() < 2 || parts.size() > 3
                || symbol.parameter() == null && (!symbol.pool() || !symbol.created())
                || parts.size() == 3 && (!symbol.pool() || !association(parts.get(1)))) {
            add(at, "TRANSFER_ENDPOINT", "Unsupported transfer endpoint " + reference.getValue());
        }
        if (symbol != null && symbol.parameter() != null) referenced.add(symbol.parameter());
    }

    private Map<String, Object> expression(IExpression value, Map<String, Symbol> symbols, Object at, boolean amount) {
        return switch (value) {
            case EnumValue item -> object("kind", "literal", "type", enumType((SppEnum) item.getReturnType()), "value", item.getValue());
            case Literal literal -> checkedLiteral(literal.getValue(), literal.getReturnType(), at);
            case Reference reference -> {
                if (reference instanceof CalculationReference resolved && resolved.field instanceof SppConstant constant)
                    yield checkedLiteral(constant.getLiteral(), constant.getType(), at);
                var path = path(reference.getValue());
                var symbol = symbols.get(path.getFirst());
                if (symbol == null || path.size() > 3 || path.size() == 3 && (!symbol.pool() || !association(path.get(1)))
                        || reference instanceof CalculationReference r && "length".equals(r.collectionMember)) {
                    add(at, amount ? "AMOUNT" : "FIELD_READ", "Unsupported read " + reference.getValue());
                } else if (symbol.parameter() != null) referenced.add(symbol.parameter());
                yield ref(reference.getValue());
            }
            case ParticipantConstruction construction -> {
                var type = construction.getReturnType();
                if (amount || !belongsToPool(type) && (!(type instanceof SppClass cls)
                        || cls.getType() != IConstance.CompilationUnitType.role || tableFor(cls.getName()) != null))
                    add(at, amount ? "AMOUNT" : "STATEMENT", "Construction is limited to pool and result rows.");
                var descriptor = type(new SppLocalVar(type, "").setArrayDimension(construction.isCollection() ? 1 : 0), new HashSet<>());
                if (!construction.getElements().isEmpty()) add(at, "STATEMENT", "Initialize collections empty and use append.");
                yield object("kind", "new", "type", descriptor);
            }
            case CalculationFunction function -> {
                String name = function.getName();
                var args = function.getArguments();
                if (function.useQualifiedReference) yield expression(function.substitute(), symbols, at, amount);
                if (name.equals("append") && args.size() == 2 && !amount) {
                    var target = args.getFirst();
                    Map<String, Object> collection;
                    if (target instanceof Reference reference && !reference.getValue().contains(".")
                            && symbols.containsKey(reference.getValue())
                            && symbols.get(reference.getValue()).variable().getArrayDimension() > 0)
                        collection = ref(reference.getValue());
                    else collection = expression(target, symbols, at, false);
                    yield object("kind", "append", "target", collection,
                            "value", expression(args.get(1), symbols, at, false));
                }
                if (CalcInterpreter.numericArity(name) < 0) {
                    var prefab = domain.findPrefab(name);
                    if (prefab != null && prefab.artifact() != null) prefabs.put(name, prefab.artifact().hash());
                    else add(at, name.equals("append") && amount ? "AMOUNT" : "PREFAB_UNDECLARED",
                            "Call " + name + " needs a declared, hashed prefab or a permitted decimal function.");
                }
                yield object("kind", "call", "name", name, "args",
                        args.stream().map(arg -> expression(arg, symbols, at, amount)).toList());
            }
            case IOperationExpression operation -> {
                String operator = operation.getOperation().getOperator();
                if (operator.equals("(")) yield expression(operation.getRight(), symbols, at, amount);
                var accepted = amount ? Set.of("+", "-", "*", "/", "%", "^") : Set.of("+", "-", "*", "/", "%", "^",
                        "==", "!=", "<", "<=", ">", ">=", "!", "&&", "||");
                if (!accepted.contains(operator)) add(at, amount ? "AMOUNT" : "STATEMENT", "Unsupported operator " + operator);
                var right = expression(operation.getRight(), symbols, at, amount);
                yield operation.getLeft() == null ? object("kind", "unary", "op", operator, "value", right)
                        : object("kind", "binary", "op", operator, "left", expression(operation.getLeft(), symbols, at, amount), "right", right);
            }
            case null, default -> {
                add(at, amount ? "AMOUNT" : "STATEMENT", "Expression is outside the pushdown subset.");
                yield literal("null", null);
            }
        };
    }

    private static Map<String, Object> ref(String qualified) {
        return object("kind", "ref", "path", path(qualified));
    }

    private static List<String> path(String value) {
        return List.of(value.split("\\."));
    }

    private Map<String, Object> checkedLiteral(String text, SppCompilationUnit type, Object at) {
        try {
            return literal(text, type);
        } catch (ArithmeticException outOfBudget) {
            add(at, "BUDGET", "Numeric literal exceeds the hosted precision/scale budget.");
        } catch (IllegalArgumentException invalid) {
            add(at, "STATEMENT", "Unsupported literal " + text);
        }
        return literal("null", null);
    }

    private static Map<String, Object> literal(String text, SppCompilationUnit type) {
        if ("null".equals(text)) return object("kind", "literal", "type", object("kind", "null"), "value", null);
        if ("true".equals(text) || "false".equals(text))
            return object("kind", "literal", "type", object("kind", "boolean"), "value", Boolean.valueOf(text));
        if (type instanceof SppEnum enumeration)
            return object("kind", "literal", "type", enumType(enumeration), "value", text);
        if (text.startsWith("\"") || text.startsWith("'")) {
            String value = text.substring(1, text.length() - 1).translateEscapes();
            return object("kind", "literal", "type", object("kind", "string", "length", Math.max(1, value.codePointCount(0, value.length()))), "value", value);
        }
        BigDecimal number = CalcNumbers.literal(ReadKeyBindings.numericLiteral(text).toString());
        return object("kind", "literal", "type", object("kind", "decimal"), "value", CanonicalJson.decimal(number));
    }

    private Map<String, Object> pool() {
        var indexes = new LinkedHashMap<String, Object>();
        for (var index : table.getAppIndexes()) indexes.put(index.getName(), object("unique", index.isUnique(),
                "columns", indexFields(index).stream().map(field -> object("field", field, "direction", "ASC")).toList()));
        Object sequence = null;
        var serials = table.getRecordAutos().entrySet().stream().filter(entry -> entry.getValue().kind().equals("serial")).toList();
        if (serials.size() > 1) add(declaration, "POOL_SCHEMA", "A pool can have at most one sequence field.");
        if (serials.size() == 1) {
            var auto = serials.getFirst();
            var rule = domain.getRuleBlock().getSerialRules().get(auto.getValue().source());
            if (rule != null) sequence = object("field", auto.getKey(), "partition", rule.getScope());
        }
        return object("format", "spp-pool/1", "name", declaration.pool(), "entity", table.getEntity().getName(),
                "sequenceDomain", repository.getConfiguration().getOrDefault("sequenceDomain", declaration.pool()),
                "fields", fields(table.getEntity(), new HashSet<>(), true), "primaryKey", keys(table),
                "indexes", indexes, "sequence", sequence);
    }

    private Map<String, Object> fields(SppClass cls, Set<String> visiting, boolean pool) {
        var result = new LinkedHashMap<String, Object>();
        for (var field : cls.getSppFieldList()) {
            if (field.isSyntheticRolePerformer() || field.isSystemResult()) continue;
            String storage = field.isQuantum() ? "quantum" : "ordinary";
            Map<String, Object> type;
            if (pool && field.getType() instanceof SppClass target && target.getType() == IConstance.CompilationUnitType.entity
                    && field.getArrayDimension() == 0 && association(field.getName())) {
                storage = "association";
                type = object("kind", "association", "entity", target.getName(), "key", keys(tableFor(target.getName())));
            } else {
                type = type(field, visiting);
                if (pool && !Set.of("decimal", "integer", "boolean", "enum", "string").contains(type.get("kind")))
                    add(declaration, "POOL_SCHEMA", "Unsupported pool field " + cls.getName() + "." + field.getName());
            }
            var descriptor = object("type", type, "nullable", !field.isQuantum() && !isPrimitive(field.getType().getName())
                    && (!pool || !keys(table).contains(field.getName())), "storage", storage);
            if (field.isQuantum()) {
                if (!type.containsKey("precision") || !type.get("kind").equals("decimal"))
                    add(declaration, "POOL_SCHEMA", "Quantum field " + cls.getName() + "." + field.getName() + " requires fixed decimal precision/scale.");
                descriptor.put("attributeType", cls.getName() + "." + field.getName());
            }
            result.put(field.getName(), descriptor);
        }
        return result;
    }

    private Map<String, Object> type(SppParameter parameter, Set<String> visiting) {
        Map<String, Object> type = scalarType(parameter, visiting);
        return parameter.getArrayDimension() == 0 ? type : object("kind", "collection", "element", type);
    }

    private Map<String, Object> scalarType(SppParameter variable, Set<String> visiting) {
        var type = variable.getType();
        String name = type.getName();
        if (NumericBinding.isNumeric(name)) {
            if (variable.getNumericAdapter() != null || variable.getDeclaredRoundingMode() != null
                    || !Set.of("long", "java.math.BigDecimal").contains(variable.getJavaType()))
                add(declaration, "POOL_SCHEMA", "Unsupported numeric representation for " + variable.getName());
            if ("long".equals(name) && "long".equals(variable.getJavaType())) return object("kind", "integer");
            if (!Set.of("decimal", "BigDecimal", "java.math.BigDecimal").contains(name)
                    || "long".equals(variable.getJavaType()))
                add(declaration, "POOL_SCHEMA", "Hosted numbers must be decimal or signed 64-bit integers (long).");
            int[] spec = NumericBinding.dimensions(variable.getDeclaredNumericSpecification());
            if (spec != null && (spec[0] > CalcNumbers.LIMIT || Math.abs((long) spec[1]) > CalcNumbers.LIMIT))
                add(declaration, "POOL_SCHEMA", "Numeric field " + variable.getName() + " exceeds the hosted precision/scale budget.");
            return spec == null ? object("kind", "decimal") : object("kind", "decimal", "precision", spec[0], "scale", spec[1]);
        }
        if (name.equals("boolean")) return object("kind", "boolean");
        if (name.equals("String")) {
            Integer length = variable instanceof SppField field ? field.getDefaultStringLength() : null;
            return object("kind", "string", "length", length == null ? 255 : length);
        }
        if (type instanceof SppEnum enumeration) return enumType(enumeration);
        if (type instanceof SppClass cls && cls.getType() != null) {
            var stored = tableFor(name);
            var model = stored != null && sameFields(cls, stored.getEntity()) ? stored.getEntity() : cls;
            String wireName = model.getName();
            if (!visiting.add(wireName)) return object("kind", "record", "name", wireName);
            var fields = fields(model, visiting, false);
            visiting.remove(wireName);
            return object("kind", "record", "name", wireName, "fields", fields);
        }
        add(declaration, "POOL_SCHEMA", "Unsupported hosted type " + name);
        return object("kind", "null");
    }

    private static boolean sameFields(SppClass role, SppClass entity) {
        if (role == entity) return true;
        var fields = role.getSppFieldList().stream().filter(field -> !field.isSyntheticRolePerformer()).toList();
        return fields.size() == entity.getSppFieldList().size() && fields.stream().allMatch(field -> {
            var source = entity.getField(field.getName());
            return source != null && source.getType().getName().equals(field.getType().getName())
                    && source.getArrayDimension() == field.getArrayDimension() && source.isQuantum() == field.isQuantum();
        });
    }

    private static Map<String, Object> enumType(SppEnum enumeration) {
        return object("kind", "enum", "name", enumeration.getName(), "members", enumeration.getItems().stream()
                .map(SppEnumItem::getWireValue).filter(Objects::nonNull).toList());
    }

    private static boolean isPrimitive(String name) {
        return Set.of("boolean", "short", "int", "long").contains(name);
    }

    private List<SppLocalVar> parameters() {
        return service.getServiceBody().getSppLocalVarList();
    }

    private boolean association(String field) {
        return table != null && table.getForeignKeys().stream().anyMatch(key -> key.getKeys().stream()
                .anyMatch(reference -> field.equals(reference.getObjectPath())));
    }

    private boolean belongsToPool(SppCompilationUnit type) {
        return table != null && tableFor(type.getName()) == table;
    }

    private AppTable tableFor(String type) {
        AppTable explicit = tables.get(type);
        if (explicit != null) return explicit;
        for (var unit : domain.getMapsOfClass().values()) {
            if (unit instanceof SppRoleMapper mapper && mapper.getRole() != null && mapper.getRole().getName().equals(type)
                    && mapper.getEntities().size() == 1)
                return tables.get(mapper.getEntities().getFirst().getName());
        }
        return null;
    }

    private static List<String> keys(AppTable table) {
        return table == null ? List.of() : table.getPrimaryKeys().stream().map(SppFieldReference::getObjectPath).toList();
    }

    private static List<String> indexFields(AppIndex index) {
        return index.getPaths().stream().map(RepositoryHydrationRule::objectIdPath).toList();
    }

    private static int parameterIndex(SppService service, String name) {
        var parameters = service.getServiceBody().getSppLocalVarList();
        for (int i = 0; i < parameters.size(); i++) if (parameters.get(i).getName().equals(name)) return i;
        return -1;
    }

    private void add(Object at, String code, String detail) {
        error(domain, errors, at, code, detail);
    }

    private static void error(SppDomain domain, List<String> errors, Object at, String code, String detail) {
        var source = domain.sourceOf(at);
        String fallback = at instanceof SppServiceCall call ? call.sourceLocation : null;
        String location = source == null ? Objects.toString(fallback, domain.getName()) : source.file() + ":" + source.line() + ":" + source.column();
        var problem = new PushdownException(code, location, detail);
        errors.add(problem.getMessage());
        if (source != null) com.servpp.lang.lint.CompilerDiagnostics.error(problem.code(), new java.io.File(source.file()),
                source.line(), source.column(), detail, "See the APP pushdown rules in OPEX2SPP V0.9.");
    }
}
