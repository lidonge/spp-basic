package com.servpp.sdk.basic;

import com.servpp.generator.GeneratorUtil;
import com.servpp.lang.antlr.SppTestParser.*;
import com.servpp.lang.models.*;
import com.servpp.lang.models.app.InterfaceDeclarations;
import com.servpp.lang.models.app.expr.*;
import com.servpp.lang.test.SppTestCompiler;
import org.antlr.v4.runtime.tree.ParseTree;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/** Counts resolved constructs and runs the Spring lowerers with diagnostic collection enabled. */
public final class SpringInventory {
    private final Map<String, Integer> counts = new TreeMap<>();

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Pass the examples/demos directory");
        var demos = Path.of(args[0]);
        var results = new TreeMap<String, Map<String, Integer>>();
        for (String demo : List.of("petstore", "bank-deposit")) {
            var root = demos.resolve(demo).resolve("src");
            var source = root.resolve("main/spp");
            var tests = root.resolve("test/spp");
            if (!Files.isDirectory(tests)) tests = source;
            var project = GeneratorUtil.compileProject(source.toFile(), null);
            var inventory = new SpringInventory();
            project.getSppDomainMap().values().forEach(inventory::domain);
            try (var files = Files.walk(tests)) {
                for (Path file : files.filter(path -> path.toString().endsWith(".spptest")).sorted().toList()) {
                    var suite = SppTestCompiler.parse(file.getFileName().toString(), Files.readString(file));
                    inventory.test(suite);
                }
            }
            var diagnostics = new TreeMap<String, Integer>();
            new SpringProjectEmitter(null, "com.example.inventory", "com.example",
                    diagnostic -> diagnostics.merge(diagnostic, 1, Integer::sum))
                    .emit(project, tests, new TreeMap<>());
            System.out.println("## " + demo + " lowering diagnostics");
            diagnostics.forEach((message, count) -> System.out.println(count + " " + message));
            results.put(demo, inventory.counts);
        }
        System.out.println("| Construct | Petstore | Bank Deposit |");
        System.out.println("| --- | ---: | ---: |");
        var constructs = new TreeSet<String>();
        results.values().forEach(rows -> constructs.addAll(rows.keySet()));
        for (String construct : constructs) {
            System.out.printf("| `%s` | %d | %d |%n", construct.replace("|", "\\|"),
                    results.get("petstore").getOrDefault(construct, 0),
                    results.get("bank-deposit").getOrDefault(construct, 0));
        }
    }

    private void count(String construct) {
        counts.merge(construct, 1, Integer::sum);
    }

    private void domain(SppDomain domain) {
        var app = domain.getRuleBlock();
        app.getApplicationDeployments().forEach((name, domains) -> count("APP application"));
        app.getPhysicalConfiguration().forEach((name, value) -> count("PHY " + name));
        app.getDeploymentEnvironments().forEach((name, environments) ->
                environments.values().forEach(env -> count("APP deployment environment")));
        app.getRequestPolicies().forEach((name, policy) -> count("APP request policy"));
        app.getAppPhysicalBackends().forEach(backend -> count("APP physical backend"));
        app.getAppRepositoryAdapters().forEach(adapter -> count("APP repository adapter"));
        app.getAppQuantumStores().forEach(store -> count("APP quantum store"));
        app.getAppQuantumStoreAdapters().forEach(adapter -> count("APP quantum store adapter"));
        app.getLocalServiceBindings().forEach(binding -> count("APP local service binding"));
        app.getRolePlays().forEach(play -> count("APP role provider play"));
        app.getHeaders().forEach(header -> count("APP header"));
        app.getWebServiceNames().forEach(name -> count("APP web entry"));
        app.getWebStartupNames().forEach(name -> count("APP startup"));
        app.getAllTables().values().forEach(table -> {
            count("APP table");
            table.getPrimaryKeys().forEach(key -> count("APP primary key"));
            if (table.getPrimaryKeys().size() > 1) count("APP composite primary key");
            if (table.isIndependentIdentity()) count("APP independent identity");
            if (table.getPerformerTable() != null)
                count(table.getPerformerTable().isBlank() ? "APP inline performer" : "APP performer relationship table");
            table.getForeignKeys().forEach(key -> count("APP foreign key"));
            table.getAppIndexes().forEach(index -> count("APP index"));
            table.getAppColumns().forEach(column -> count("APP column mapping"));
            table.getMappedStorageModes().forEach((name, mode) -> count("APP mapped storage " + mode));
        });
        app.getAppMappers().forEach(mapper -> count("APP mapper"));
        app.getNumericBindings().forEach(binding -> count("PHY numeric binding"));
        domain.getPrefabs().forEach(prefab -> {
            count("Prefab");
            expression(prefab.getReturnExpression());
        });
        for (var unit : domain.getMapsOfClass().values()) {
            if (unit instanceof SppRoleMapper take) {
                count("Take mapping");
                if (take.isMapSame()) count("Take mapsame");
                if (take.isTakeAll()) count("Take takeall");
                if (take.getValueProjection()) count("Take value projection");
            }
            if (!unit.isReal() || unit instanceof SppClass model && model.isSystemBuiltin()) continue;
            if (unit instanceof SppService service) service(service);
            else {
                String kind = unit instanceof SppRoleMapper ? "take"
                        : unit.getType() == null ? unit.getClass().getSimpleName() : unit.getType().toString();
                count("Declaration " + kind);
                if (unit instanceof SppClass model) {
                    model.getSppFieldList().forEach(field -> {
                        if (field.isStoredArray()) count("Field stored collection");
                        if (field.isSnapshotStorageFact()) count("Field snapshot");
                        if (field.isBorrowedStorageFact()) count("Field borrowed storage");
                        if (field.isPerformerRelation()) count("Field performer relation");
                        String type = field.getType() instanceof SppEnum ? "enum"
                                : field.getType() instanceof SppClass participant && participant.getType() != null
                                ? "participant" : field.getType().getName();
                        count("Field " + (field.isQuantum() ? "quantum " : "")
                                + (field.getArrayDimension() == 0 ? "scalar " : "collection ") + type);
                    });
                }
            }
        }
    }

    private void service(SppService service) {
        if (service instanceof SppScenario scenario) {
            count("Scenario " + scenario.getScenarioType() + (scenario.isReadonly() ? " readonly" : ""));
            if (scenario.isUsesSystemResult()) count("Scenario system result");
            statements(scenario.getServiceBody().getSppServiceCallList());
            var domain = service.getDeclaringDomain();
            var operation = InterfaceDeclarations.operation(scenario);
            if (operation != null) {
                count("APP REST projection");
                operation.request().forEach(field -> count("APP REST input " + field.kind()));
            }
            domain.getRuleBlock().getReplyFormats().bindings(domain, scenario).forEach(binding -> count("APP reply format"));
        } else {
            count("Atomic " + serviceKind(service));
            if (service.getDeclaredJavaStatements() != null) atomic(service.getDeclaredJavaStatements());
        }
        for (var formal : service.getServiceBody().getSppLocalVarList())
            count(formal.getArrayDimension() == 0 ? "Scalar formal" : "Collection formal");
        service.getTechnicalBindings().forEach(binding -> count("APP technical hook " + binding.phase()));
        service.getRoleHydrations().forEach(hydration -> count("Role hydration"));
        service.getOwnedRoleWrites().forEach(write -> count("Owned role write"));
        var scope = service.getScopeItem();
        if (scope == null) return;
        if (!scope.getIdempotencyKeyPaths().isEmpty()) count("APP idempotency key");
        if (scope.isBusinessManagedIdempotency()) count("APP business-managed idempotency");
        if (scope.getDuplicateWindow() != null) count("APP duplicate window");
        if (scope.isRepositoryReadLocked()) count("Repository read lock");
        scope.getObjectSnapshotRules().forEach(rule -> count("APP object snapshot rule"));
        scope.getPersistenceVersions().forEach(version -> count("APP persistence version rule"));
        scope.getBusinessNumbers().forEach(number -> count("APP business number"));
        scope.getPersistenceRules().forEach(rule -> count("Repository write " + rule.operation()));
        scope.getRepositoryHydrationRules().forEach(rule -> {
            count(rule.queryForm() ? "Repository query"
                    : "SPP_KEY_PARTICIPANT".equals(rule.sourceHint()) ? "Repository inferred key-participant query"
                    : "Repository hydration");
            for (var key : rule.keyTargets())
                count("Repository predicate " + key.op() + (key.getRepositoryObjectIdPath().contains(".") ? " nested" : ""));
        });
    }

    private static String serviceKind(SppService service) {
        if (service.getLocalServiceProvider() != null) return serviceKind(service.getLocalServiceProvider());
        if (service.isDeclaredQuantumService()) return "quantum";
        if (service.isImplicitParticipantCrud()) {
            return service.getPersistenceOperation() == null ? "find" : service.getPersistenceOperation();
        }
        return String.valueOf(service.getServiceType());
    }

    private void statements(List<IServiceBodyStatement> statements) {
        if (statements == null) return;
        for (var statement : statements) {
            switch (statement) {
                case SppServiceCall call -> {
                    var callee = call.getCallee();
                    if (callee != null) {
                        String shape = call.getSppParameterList().stream().anyMatch(p -> p.getArrayDimension() != 0)
                                ? " collection" : " scalar";
                        String kind = serviceKind(callee);
                        count("Call " + kind + shape + (callee.hasLocalServiceBinding() ? " cross-domain" : ""));
                    } else count("Call " + (call.getIdentityTarget() == null ? "unresolved" : "identify"));
                    call.getSharedPlayerBindings().forEach((index, role) -> count("Call role adapter"));
                    call.getReadKeys().forEach(key -> count("Call read key"));
                    call.getQuantumBounds().forEach(bound -> count("Call quantum bound"));
                    if (call.getResultTarget() != null) count("Call result target");
                    if (call.isBreaksTransaction()) count("Call break transaction");
                    if (call.getGuardStatements() != null) count("Call guard");
                    statements(call.getGuardStatements());
                }
                case TransactionBlock block -> {
                    count("Transaction " + block.getPropagation());
                    if (block.isParallelOrdinaryUpdates()) count("Transaction parallel update plan");
                    statements(block.getSppServiceCallList());
                }
                case ConditionalBlock block -> {
                    count("Scenario conditional");
                    expression(block.getCondition());
                    statements(block.getThenStatements());
                    statements(block.getElseStatements());
                }
                case TryBlock block -> {
                    count("Scenario try/catch");
                    statements(block.getTryStatements());
                    statements(block.getCatchStatements());
                }
                case TransactionFailureBlock block -> {
                    count("Scenario transaction failure handler");
                    statements(block.getExecuteCallList());
                }
                case ExecuteBlock block -> {
                    count("Execution block " + block.getScenarioType());
                    statements(block.getSppServiceCallList());
                }
                default -> count("Scenario node " + statement.getClass().getSimpleName());
            }
        }
    }

    private void atomic(List<IJavaStatement> statements) {
        for (var statement : statements) {
            count("Atomic node " + statement.getClass().getSimpleName());
            switch (statement) {
                case CalculationControl control -> {
                    count("Calculation " + control.kind + (control.appendTarget == null ? "" : " append"));
                    expression(control.condition);
                    control.pickKeys.forEach(key -> expression(key.value()));
                    atomic(control.children());
                }
                case CalculationRule rule -> {
                    expression(rule.getCondition());
                    atomic(rule.getWhenTrue());
                    atomic(rule.getWhenFalse());
                }
                case RequireStatement require -> {
                    expression(require.getCondition());
                    expression(require.getRejectionCode());
                }
                case QuantumTransferStatement transfer -> {
                    expression(transfer.source());
                    expression(transfer.destination());
                    expression(transfer.amount());
                }
                case CalculationServiceCall call -> call.resolvedArguments.forEach(this::expression);
                case IExpression expression -> expression(expression);
                default -> { }
            }
        }
    }

    private void expression(IExpression expression) {
        if (expression == null) return;
        count("Expression " + expression.getClass().getSimpleName());
        switch (expression) {
            case OperationExpression operation -> {
                if (operation.getOperation() != null) count("Operator " + operation.getOperation().getOperator());
                expression(operation.getLeft());
                expression(operation.getRight());
            }
            case CalculationReference reference -> {
                if (reference.local) count("Reference local");
                if (reference.getValue().indexOf('.') != reference.getValue().lastIndexOf('.'))
                    count("Reference nested");
                if (reference.collectionMember != null) count("Reference collection " + reference.collectionMember);
                if (reference.dateMember != null) count("Reference date " + reference.dateMember);
            }
            case CalculationFunction call -> {
                count("Function " + call.getName());
                call.getArguments().forEach(this::expression);
            }
            case ConditionalExpression conditional -> {
                expression(conditional.getCondition());
                expression(conditional.getWhenTrue());
                expression(conditional.getWhenFalse());
            }
            case ParticipantConstruction construction -> construction.getElements().forEach(this::expression);
            case ArrayExpression array -> {
                expression(array.source);
                expression(array.condition);
            }
            default -> { }
        }
    }

    private void test(ParseTree node) {
        if (node instanceof SuiteContext || node instanceof TestContext || node instanceof FixtureContext
                || node instanceof StatementContext || node instanceof ReplyValueContext
                || node instanceof ObjectContext || node instanceof ArrayContext || node instanceof ReferenceContext)
            count(".spptest " + node.getClass().getSimpleName().replace("Context", ""));
        if (node instanceof TestContext test) {
            boolean unit = "unit".equals(test.getStart().getText());
            count(unit ? ".spptest unit declaration" : ".spptest scenario declaration");
            if (test.cases() != null) count(".spptest case table");
            int cases = test.cases() == null ? 1 : test.cases().row().size();
            counts.merge(".spptest executable case", cases, Integer::sum);
        }
        if (node instanceof CompareContext compare)
            count(compare.reference().key() == null ? ".spptest reply comparison" : ".spptest database comparison");
        for (int i = 0; i < node.getChildCount(); i++) test(node.getChild(i));
    }
}
