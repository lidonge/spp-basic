package com.servpp.sdk.testgen;

import com.servpp.generator.GeneratorUtil;
import com.servpp.lang.SppCompiler;
import com.servpp.lang.antlr.SppParser;
import com.servpp.lang.general.IConstance;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppCompilationUnit;
import com.servpp.lang.models.SppConstant;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppEnum;
import com.servpp.lang.models.SppEnumItem;
import com.servpp.lang.models.SppField;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.SppServiceCall;
import com.servpp.lang.models.ServiceBaseBody;
import com.servpp.lang.models.IServiceBodyStatement;
import com.servpp.lang.models.app.RepositoryHydrationRule;
import com.servpp.lang.models.app.SppFieldReference;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The compiled model of one domain, as the generator sees it: participant types and fields come from the compiler's
 * {@link SppProject} (roles resolved through their players, constants, enums); rule bodies come from the same parse
 * trees the compiler reads, so every generated test and every mutant is anchored to a real source position.
 */
final class Model {
    enum Kind { INT, DECIMAL, STRING, BOOLEAN, ENUM, DATE, OBJECT, OTHER }

    /** A participant or field type, flattened for test generation. */
    record Type(Kind kind, int scale, List<String> enumItems, String enumName, boolean quantum, int array, SppCompilationUnit unit) {
        boolean numeric() { return kind == Kind.INT || kind == Kind.DECIMAL; }
    }

    record Param(String name, String typeName, Type type) { }

    /** One atomic service: kind, participants, and its source (file + parse tree). */
    record Service(String name, String kind, List<Param> params, Path file, SppParser.AtomicserviceContext tree) {
        boolean scalarParams() { return params.stream().allMatch(p -> p.type().array() == 0 && p.type().kind() == Kind.OBJECT); }
        Param param(String name) {
            for (Param p : params) if (p.name().equals(name)) return p;
            return null;
        }
    }

    /** One scenario: its participants and the atomic calls in document order (calls after an {@code if} are not listed). */
    record Scenario(String name, List<Param> params, List<String> steps, List<SppServiceCall> calls) {
        Param param(String name) {
            for (Param p : params) if (p.name().equals(name)) return p;
            return null;
        }
    }

    record SourceFile(Path path, String text, SppParser.ProgramContext tree) { }
    record Entity(SppClass type, List<String> keys, boolean generatedKey) { }

    final SppProject project;
    final SppDomain domain;
    final Path sourceRoot;
    final Map<String, Service> services = new LinkedHashMap<>();
    final Map<String, Scenario> scenarios = new LinkedHashMap<>();
    final List<SourceFile> files = new ArrayList<>();
    final Map<String, String> constants = new LinkedHashMap<>();
    final Map<String, Entity> entities = new LinkedHashMap<>();

    private Model(SppProject project, SppDomain domain, Path sourceRoot) {
        this.project = project;
        this.domain = domain;
        this.sourceRoot = sourceRoot;
    }

    static Model load(Path sourceRoot, String domainName) throws Exception {
        return load(sourceRoot, domainName, null);
    }

    static Model load(Path sourceRoot, String domainName, String environment) throws Exception {
        boolean selectEnvironment = environment != null && !environment.isBlank();
        String previous = selectEnvironment ? System.setProperty("spp.environment", environment) : null;
        SppProject project;
        try {
            project = GeneratorUtil.compileProject(sourceRoot.toFile(), null);
        } finally {
            if (selectEnvironment) {
                if (previous == null) System.clearProperty("spp.environment");
                else System.setProperty("spp.environment", previous);
            }
        }
        SppDomain domain = project.getDomain(domainName);
        if (domain == null) throw new IllegalArgumentException("No domain " + domainName + " under " + sourceRoot);
        var model = new Model(project, domain, sourceRoot);
        model.index();
        model.indexEntities();
        return model;
    }

    private void index() throws IOException {
        for (SppConstant constant : domain.getConstants().values()) constants.put(constant.getName(), constant.getLiteral());
        Map<String, SppParser.AtomicserviceContext> trees = new LinkedHashMap<>();
        Map<String, Path> owners = new LinkedHashMap<>();
        var names = new com.servpp.lang.ParticipantNames();
        try (Stream<Path> walk = Files.walk(sourceRoot)) {
            for (Path path : walk.filter(p -> p.toString().endsWith(".spp")).sorted().toList()) {
                String text = Files.readString(path);
                if (!text.matches("(?s)\\s*(//[^\\n]*\\n\\s*)*domain\\s+" + domain.getName() + "\\s*;.*")) continue;
                SppParser.ProgramContext tree = new SppCompiler(path.toFile(), new SppProject()).parse();
                files.add(new SourceFile(path, text, tree));
                names.add(tree);
                for (var unit : tree.compilationUnits().compilationUnit()) {
                    if (unit.atomicservice() == null || unit.atomicservice().calculationBody() == null) continue;
                    String name = unit.atomicservice().serviceDefinition().Identifier().getText();
                    trees.put(name, unit.atomicservice());
                    owners.put(name, path);
                }
            }
        }
        Map<String, SppParser.ScenarioContext> scenarioTrees = new LinkedHashMap<>();
        for (var file : files)
            for (var unit : file.tree().compilationUnits().compilationUnit())
                if (unit.scenario() != null && unit.scenario().scenarioDeclaration() != null)
                    scenarioTrees.put(unit.scenario().serviceDefinition().Identifier().getText(), unit.scenario());
        for (SppCompilationUnit unit : domain.getMapsOfClass().values()) {
            if (unit instanceof SppService scenario && unit.getType() == IConstance.CompilationUnitType.scenario) {
                var tree = scenarioTrees.get(scenario.getFuncName());
                if (tree == null) continue;
                var declared = com.servpp.lang.ParticipantNames.parameters(tree.serviceDefinition());
                var locals = scenario.getServiceBody().getSppLocalVarList();
                if (declared.size() != locals.size()) continue;
                var params = new ArrayList<Param>();
                for (int index = 0; index < locals.size(); index++) {
                    SppLocalVar local = locals.get(index);
                    String shortName = names.name(domain.getName(), com.servpp.lang.ParticipantNames.shape(declared.get(index)));
                    params.add(new Param(shortName, local.getType().getName(), type(local)));
                }
                var steps = new ArrayList<String>();
                boolean[] conditional = {false};
                collectSteps(tree.scenarioDeclaration().executegroup(), steps, conditional);
                var calls = new ArrayList<SppServiceCall>();
                collectCalls(scenario.getServiceBody().getSppServiceCallList(), calls);
                scenarios.put(scenario.getFuncName(), new Scenario(scenario.getFuncName(), params, steps, calls));
                continue;
            }
            if (!(unit instanceof SppService service) || unit.getType() != IConstance.CompilationUnitType.atomicservice) continue;
            var tree = trees.get(service.getFuncName());
            if (tree == null) continue;
            var params = new ArrayList<Param>();
            var declared = com.servpp.lang.ParticipantNames.parameters(tree.serviceDefinition());
            var locals = service.getServiceBody().getSppLocalVarList();
            if (declared.size() != locals.size()) continue;
            for (int index = 0; index < locals.size(); index++) {
                SppLocalVar local = locals.get(index);
                String shortName = names.name(domain.getName(), com.servpp.lang.ParticipantNames.shape(declared.get(index)));
                params.add(new Param(shortName, local.getType().getName(), type(local)));
            }
            String kind = service.isQuantumService() ? "quantum" : String.valueOf(service.getServiceType());
            services.put(service.getFuncName(), new Service(service.getFuncName(), kind, params, owners.get(service.getFuncName()), tree));
        }
    }

    private static void collectCalls(List<IServiceBodyStatement> statements, List<SppServiceCall> calls) {
        if (statements == null) return;
        for (var statement : statements) {
            if (statement instanceof SppServiceCall call) calls.add(call);
            if (statement instanceof ServiceBaseBody body) collectCalls(body.getSppServiceCallList(), calls);
        }
    }

    private void indexEntities() {
        for (var unit : domain.getMapsOfClass().values()) {
            if (!(unit instanceof SppService service) || service.getScopeItem() == null
                    || service.getServiceBody() == null) continue;
            var scope = service.getScopeItem();
            if (service.getPersistenceProjection(0) != null
                    || scope.getPersistenceVersions().stream().anyMatch(v -> v.proposed().argumentIndex() == 0)) continue;
            for (var write : scope.getPersistenceRules()) {
                if (write.argumentIndex() != 0 || !List.of("insert", "insertIfAbsent").contains(write.operation())
                        || !(domain.getSppClass(write.objectType()) instanceof SppClass type)
                        || type.getSppFieldList().isEmpty()) continue;
                // The resolved write carries APP DDL keys and the key segments of legacy persistence rules.
                if (write.keys().stream().anyMatch(key -> !key.getObjectType().equals(write.objectType()))) continue;
                var keys = write.keys().stream().map(RepositoryHydrationRule.KeyTarget::getObjectIdPath).toList();
                boolean generated = keys.equals(List.of("@generatedIdentity"));
                if (generated) {
                    var table = domain.resolveAppTable(type.getName());
                    if (table == null) continue;
                    keys = table.getPrimaryKeys().stream().map(SppFieldReference::getObjectPath).toList();
                }
                if (keys.stream().anyMatch(key -> key.contains("@") && !key.equals("@singleton"))) continue;
                entities.putIfAbsent(type.getName(), new Entity(type, keys, generated));
            }
        }
    }

    SppService provider(String qualifiedName) {
        String[] parts = qualifiedName.split("\\.", 2);
        if (parts.length != 2) return null;
        var owner = project.getDomain(parts[0]);
        if (owner == null) return null;
        return owner.getMapsOfClass().values().stream()
                .filter(SppService.class::isInstance).map(SppService.class::cast)
                .filter(service -> parts[1].equals(service.getFuncName())).findFirst().orElse(null);
    }

    /** Atomic calls in document order; an {@code if} ends the unconditional prefix (nothing after it is listed). */
    private static boolean collectSteps(org.antlr.v4.runtime.tree.ParseTree node, List<String> steps, boolean[] conditional) {
        for (int index = 0; index < node.getChildCount(); index++) {
            var child = node.getChild(index);
            // A loop body runs zero or more times, so like an if it ends the unconditional prefix.
            if (child instanceof SppParser.ScenarioIfContext || child instanceof SppParser.ScenarioLoopContext) {
                conditional[0] = true;
                return false;
            }
            if (child instanceof SppParser.AtomiccallContext call) {
                steps.add(call.Identifier() != null ? call.Identifier().getText() : "identify");
                continue;
            }
            if (child instanceof org.antlr.v4.runtime.tree.TerminalNode) continue;
            if (!collectSteps(child, steps, conditional)) return false;
        }
        return true;
    }

    /** Items of the domain's rejection-code enum (empty when it has none). */
    List<String> rejectionCodes() {
        return rejectionItems().stream().map(SppEnumItem::getName).toList();
    }

    String rejectionMember(String wireValue) {
        return rejectionItems().stream().filter(item -> wireValue.equals(item.getWireValue()))
                .map(SppEnumItem::getName).findFirst().orElse(wireValue);
    }

    private List<SppEnumItem> rejectionItems() {
        var enumeration = domain.getSppClass("RejectionCode");
        if (!(enumeration instanceof SppEnum e)) return List.of();
        return e.getItems().stream().filter(i -> i.getFallback() == null).toList();
    }

    static Type type(SppLocalVar variable) {
        SppCompilationUnit unit = variable.getType();
        int array = variable.getArrayDimension();
        boolean quantum = variable.isQuantum();
        if (unit instanceof SppEnum enumeration) {
            var items = enumeration.getItems().stream().filter(i -> i.getFallback() == null).map(SppEnumItem::getName).toList();
            return new Type(Kind.ENUM, 0, items, unit.getName(), quantum, array, unit);
        }
        if (unit instanceof SppClass && unit.getType() != null) return new Type(Kind.OBJECT, 0, List.of(), null, quantum, array, unit);
        String name = unit.getName();
        Integer scale = variable.getDeclaredNumericScale();
        Kind kind = switch (name) {
            case "int", "long", "short" -> Kind.INT;
            case "decimal", "BigDecimal", "java.math.BigDecimal" -> Kind.DECIMAL;
            case "String" -> Kind.STRING;
            case "boolean" -> Kind.BOOLEAN;
            case "Date" -> Kind.DATE;
            default -> name.startsWith("decimal") ? Kind.DECIMAL : Kind.OTHER;
        };
        if (kind == Kind.DECIMAL && scale == null) scale = 2;
        return new Type(kind, scale == null ? 0 : scale, List.of(), null, quantum, array, unit);
    }

    /** Resolves {@code participant.field.field} against a service's participants; null when unknown. */
    Type resolve(Service service, String path) {
        String[] parts = path.split("\\.");
        Param param = service.param(parts[0]);
        if (param == null) return null;
        Type current = param.type();
        for (int index = 1; index < parts.length; index++) {
            if (current.kind() != Kind.OBJECT || current.array() != 0 || !(current.unit() instanceof SppClass owner)) return null;
            SppField field = fieldOf(owner, parts[index]);
            if (field == null) return null;
            current = type(field);
        }
        return current;
    }

    static SppField fieldOf(SppClass owner, String name) {
        SppField field = owner.getSppFieldMap().get(name);
        if (field != null) return field;
        for (SppField candidate : owner.getSppFieldList()) if (candidate.getName().equalsIgnoreCase(name)) return candidate;
        return null;
    }

    /** Scalar fields of a participant type (no arrays, no nested participants), in declaration order. */
    static List<Map.Entry<String, Type>> scalarFields(SppClass owner) {
        var result = new ArrayList<Map.Entry<String, Type>>();
        for (SppField field : owner.getSppFieldList()) {
            Type type = type(field);
            if (type.array() != 0 || type.kind() == Kind.OBJECT || type.kind() == Kind.OTHER) continue;
            result.add(Map.entry(field.getName(), type));
        }
        return result;
    }

    boolean isEnumName(String name) {
        return domain.getSppClass(name) instanceof SppEnum;
    }

    File sourceRootFile() { return sourceRoot.toFile(); }
}
