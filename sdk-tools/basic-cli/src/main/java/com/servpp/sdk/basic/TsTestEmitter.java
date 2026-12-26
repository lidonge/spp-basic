package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.servpp.service.repository.CompositeObjectId;
import com.servpp.lang.antlr.SppTestParser.*;
import com.servpp.lang.models.*;
import com.servpp.lang.models.app.InterfaceDeclarations;
import com.servpp.lang.test.SppTestCompiler;
import com.servpp.sdk.CompilationException;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

import static com.servpp.sdk.basic.TsNestEmitter.*;

final class TsTestEmitter {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private final SppDomain domain;
    private final TsRepository repository;
    private final boolean qualified;
    private final TsScenarios scenarios;
    private Map<String, String> caseBindings = Map.of();
    private final Set<String> externalImports = new TreeSet<>();
    private final Map<String, SppScenario> scenariosByName = new HashMap<>();
    private Map<String, FixtureContext> fixtures = Map.of();
    private String suiteFile = "";
    private SpringTestEmitter.UnitTestKeys unitKeys;
    /** The variables holding the participants of the unit test being emitted, by name and wire name (lower case). */
    private Map<String, String> unitParticipants;
    /** The formal parameters behind {@link #unitParticipants}, to know the type of the field an assertion reads. */
    private Map<String, SppLocalVar> unitFormals;
    // The unit test being emitted dispatches to a plan of more than one transfer; a suite with such a test checks
    // expected transfers against the planned legs net per position, as native journals them.
    private boolean listPlan;
    private SppService unitService;
    private boolean plannedTransfers;
    private boolean negativeTransfer;
    private boolean compositeKeys;

    TsTestEmitter(SppDomain domain, TsRepository repository, TsScenarios scenarios, boolean multiple) {
        this.domain = domain;
        this.repository = repository;
        this.scenarios = scenarios;
        this.qualified = multiple || !domain.getRuleBlock().getApplicationDeployments().isEmpty();
        for (var scenario : scenarios.all()) scenariosByName.put(scenario.getFuncName(), scenario);
    }

    record SuiteSource(String name, SuiteContext suite) { }

    static boolean hasProviderFakes(List<SuiteSource> suites) {
        return suites.stream().map(SuiteSource::suite).anyMatch(suite ->
                suite.fixture().stream().anyMatch(fixture -> hasFake(fixture.statement()))
                        || suite.test().stream().anyMatch(test -> hasFake(test.statement())));
    }

    private static boolean hasFake(List<StatementContext> statements) {
        return statements.stream().anyMatch(FakeContext.class::isInstance);
    }

    static String fixtureDefaults(Map<String, SppDomain> domains) throws CompilationException {
        var imports = new StringBuilder();
        var dispatch = new StringBuilder();
        String requestContextPath = null;
        var models = new LinkedHashMap<String, Object>();
        var scenarios = new LinkedHashMap<String, Object>();
        for (var domain : domains.values()) {
            String owner = domain.getName();
            String path = "../src/" + (domains.size() > 1 ? "domains/" + owner + "/" : "");
            imports.append("import * as model_").append(owner).append(" from '").append(path).append("model';\n")
                    .append("import { Service as Service_").append(owner).append(" } from '").append(path).append("service';\n");
            dispatch.append("  if (domain === ").append(quote(owner)).append(") {\n")
                    .append("    const service = new Service_").append(owner).append("(db);\n")
                    .append("    switch (scenario) {\n");
            var types = new TreeMap<String, Map<String, Object>>();
            var entries = new TreeMap<String, Map<String, String>>();
            for (var unit : domain.getMapsOfClass().values()) {
                if (!unit.isReal()) continue;
                if (unit instanceof SppScenario scenario) {
                    var params = new LinkedHashMap<String, String>();
                    for (var param : TsScenarios.parameters(scenario)) {
                        if (param.getType() instanceof SppClass type && type.getType() != null)
                            params.put(param.getParticipantWireName(), type.getName() + (param.getArrayDimension() == 1 ? "[]" : ""));
                    }
                    entries.put(scenario.getFuncName(), params);
                    dispatch.append("      case ").append(quote(scenario.getFuncName())).append(": {\n")
                            .append("        const participants = {\n");
                    var args = new ArrayList<String>();
                    for (var param : TsScenarios.parameters(scenario)) {
                        String wire = quote(param.getParticipantWireName());
                        dispatch.append("          ").append(wire).append(": ")
                                .append(decode(param, "facts[" + wire + "]", "model_" + owner + ".")).append(",\n");
                        args.add("participants[" + wire + "]");
                    }
                    boolean coordinated = TsRequests.coordinated(scenario);
                    if (coordinated) {
                        if (requestContextPath == null) requestContextPath = path + "requests";
                        args.add("request");
                    }
                    dispatch.append("        };\n        return { participants, execute: (")
                            .append(coordinated ? "request?: RequestContext" : "").append(") => service.")
                            .append(scenario.getFuncName()).append("(").append(String.join(", ", args)).append(") };\n")
                            .append("      }\n");
                } else if (unit instanceof SppClass type && !(unit instanceof SppService) && type.getType() != null) {
                    var facts = new LinkedHashMap<String, Object>();
                    for (var field : type.getSppFieldList()) {
                        if (field.getType() instanceof SppClass nested && nested.getType() != null) {
                            if (field.getArrayDimension() <= 1)
                                facts.put(field.getName(), List.of(nested.getName() + (field.getArrayDimension() == 1 ? "[]" : "")));
                        } else if (field.getArrayDimension() == 0) {
                            Object fallback = switch (field.getType().getName()) {
                                case "int", "long", "decimal", "BigDecimal" -> field.isNullableNumeric() ? null : 0;
                                case "String" -> "";
                                case "boolean" -> false;
                                default -> field.getType() instanceof SppEnum enumeration && !enumeration.getItems().isEmpty()
                                        ? enumeration.getItems().getFirst().getWireValue() : null;
                            };
                            if (fallback != null) facts.put(field.getName(), fallback);
                        }
                    }
                    types.put(type.getName(), facts);
                }
            }
            models.put(domain.getName(), types);
            scenarios.put(domain.getName(), entries);
            dispatch.append("    }\n  }\n");
        }
        if (requestContextPath != null)
            imports.append("import type { RequestContext } from ").append(quote(requestContextPath)).append(";\n");
        return imports + """
                import type { Kysely } from 'kysely';
                import type { Database } from '../src/repository';
                import { inputObject, type Input } from '../src/wire';

                type Default = string | number | boolean | readonly [string];
                const models: Record<string, Record<string, Record<string, Default>>> = %s;
                const scenarios: Record<string, Record<string, Record<string, string>>> = %s;

                export function defaultFixture(domain: string, type: string, value: unknown): unknown {
                  if (type.endsWith('[]')) {
                    if (value === undefined) return [];
                    if (!Array.isArray(value)) return value;
                    return value.map(item => defaultFixture(domain, type.slice(0, -2), item));
                  }
                  const source = inputObject(value);
                  const fields = { ...source };
                  for (const [key, fallback] of Object.entries(models[domain][type] ?? {})) {
                    if (Array.isArray(fallback)) {
                      if (source[key] != null) fields[key] = defaultFixture(domain, fallback[0], source[key]);
                    } else if (!Object.hasOwn(source, key)) fields[key] = fallback;
                  }
                  return fields;
                }

                export function defaultParticipants(domain: string, scenario: string, input: Input): Input {
                  const facts = { ...input };
                  for (const [name, type] of Object.entries(scenarios[domain][scenario] ?? {}))
                    facts[name] = defaultFixture(domain, type, input[name]);
                  return facts;
                }

                export function bindFixture(db: Kysely<Database>, domain: string, scenario: string, input: Input): {
                  participants: Record<string, unknown>;
                  execute: (request?: %s) => Promise<Record<string, unknown>>;
                } {
                  const facts = defaultParticipants(domain, scenario, input);
                %s
                  throw new Error('Unknown scenario ' + domain + '.' + scenario);
                }
                """.formatted(json(models), json(scenarios), requestContextPath == null ? "never" : "RequestContext", dispatch);
    }

    static List<SuiteSource> readSuites(Path tests, Set<String> domains) throws IOException, CompilationException {
        try (var files = Files.walk(tests)) {
            var inputs = new ArrayList<SuiteSource>();
            var datasources = new HashSet<String>();
            for (var file : files.filter(path -> path.toString().endsWith(".spptest")).sorted().toList()) {
                String name = file.getFileName().toString();
                String source = Files.readString(file);
                SuiteContext suite;
                try {
                    SppTestCompiler.compile(name, source);
                    suite = SppTestCompiler.parse(name, source);
                } catch (IllegalArgumentException invalid) {
                    throw new CompilationException("INVALID_SPPTEST", invalid.getMessage());
                }
                if (!domains.contains(suite.ID(0).getText())) throw unsupported("external test domain in " + name);
                if (suite.STRING() != null) datasources.add(suite.STRING().getText());
                inputs.add(new SuiteSource(name, suite));
            }
            if (datasources.size() > 1) throw unsupported("multiple .spptest datasources");
            return inputs;
        }
    }

    int emit(List<SuiteSource> inputs, TsNestEmitter project) throws IOException, CompilationException {
        int count = 0;
        int index = 0;
        for (var input : inputs) {
            var suite = input.suite();
            if (!suite.ID(0).getText().equals(domain.getName())) continue;
            String name = input.name();
            suiteFile = name;
            fixtures = new HashMap<>();
            for (var fixture : suite.fixture()) fixtures.put(fixture.ID().getText(), fixture);
            externalImports.clear();
            plannedTransfers = false;
            negativeTransfer = false;
            compositeKeys = false;
            var ts = new StringBuilder();
            var common = suite.test().stream().map(test -> test.qualified().getText()).distinct().toList();
            QualifiedContext fixtureDefault = common.size() == 1 ? suite.test().getFirst().qualified() : null;
            // Unit fixtures expand in the test's own participant and plan context. Only scenarios call fixture functions.
            var used = new HashSet<String>();
            for (var test : suite.test()) {
                if (!"unit".equals(test.getStart().getText())) collectFixtures(test.statement(), used);
            }
            for (var fixture : suite.fixture()) {
                if (!used.contains(fixture.ID().getText())) continue;
                ts.append("async function fixture_").append(fixture.ID().getText()).append("(t: TestCase) {\n");
                emitSteps(ts, fixture.statement(), fixtureDefault);
                ts.append("}\n\n");
            }
            for (var test : suite.test()) {
                if (test.cases() == null) {
                    emitTest(ts, test, test.STRING().getText());
                    count++;
                    continue;
                }
                int rowNumber = 0;
                var names = test.cases().ID();
                for (var row : test.cases().row()) {
                    if (row.value().size() != names.size()) throw unsupported("mismatched test cases " + test.STRING().getText());
                    var values = new HashMap<String, String>();
                    for (int indexOfValue = 0; indexOfValue < names.size(); indexOfValue++)
                        values.put(names.get(indexOfValue).getText(), value(row.value(indexOfValue), false));
                    caseBindings = values;
                    try {
                        emitTest(ts, test, quote(testName(test) + " [" + (++rowNumber) + "]"));
                    } finally {
                        caseBindings = Map.of();
                    }
                    count++;
                }
            }
            var imports = new StringBuilder();
            for (String owner : externalImports) {
                String root = "../src/domains/" + owner + "/";
                imports.append("import * as model_").append(owner).append(" from '").append(root).append("model';\n")
                        .append("import * as repository_").append(owner).append(" from '").append(root).append("repository';\n");
            }
            if (domain.usesDateTime())
                imports.append("import { instantText } from '").append(project.sourceImport()).append("datetimes';\n");
            if (compositeKeys)
                imports.append("import { compositeKey, type KeyPart } from '").append(project.sourceImport()).append("settlement';\n");
            imports.append("""
                    import { %stest } from 'vitest';
                    import { databaseCase, type TestCase } from './database-case';
                    import { decimal%s } from '%sdecimal';
                    import * as model from '%smodel';
                    import * as repository from '%srepository';
                    import * as rules from '%srules';

                    """.formatted(plannedTransfers || negativeTransfer ? "expect, " : "", plannedTransfers ? ", type Decimal" : "",
                            project.sourceImport(), project.sourceImport(), project.sourceImport(), project.sourceImport()));
            if (plannedTransfers) {
                imports.append("""
                        type Planned = ReadonlyArray<{ source: string; sourceKey: string; destination: string; destinationKey: string; amount: Decimal }>;

                        // The net movement of one position over the planned legs; undefined when no leg names it.
                        function plannedPosition(moves: Planned, attribute: string, key: string) {
                          let net: Decimal | undefined;
                          for (const move of moves) {
                            if (move.destination === attribute && move.destinationKey === key) net = (net ?? decimal(0)).plus(move.amount);
                            if (move.source === attribute && move.sourceKey === key) net = (net ?? decimal(0)).minus(move.amount);
                          }
                          return net;
                        }

                        function plannedTransfer(moves: Planned | undefined, source: string, sourceKey: string,
                                                 destination: string, destinationKey: string, amount: Decimal) {
                          const debit = moves && plannedPosition(moves, source, sourceKey);
                          const credit = moves && plannedPosition(moves, destination, destinationKey);
                          return debit !== undefined && credit !== undefined && debit.eq(amount.negated()) && credit.eq(amount);
                        }

                        function plannedAfter(given: unknown, moves: Planned | undefined, attribute: string, key: unknown) {
                          const value = decimal(given as string | number | Decimal | null);
                          if (!moves?.length) return value;
                          const net = plannedPosition(moves, attribute, String(key));
                          if (net === undefined || key == null || !String(key).trim())
                            throw new Error("Cannot determine unit balance ownership for " + attribute + "[" + key + "]");
                          return value.plus(net);
                        }

                        """);
            }
            project.write("test/suite-" + domain.getName() + "-" + (++index) + "-" + name.replaceAll("[^A-Za-z0-9_-]", "-") + ".test.ts",
                    imports.append(ts).toString());
        }
        return count;
    }

    private void collectFixtures(List<StatementContext> steps, Set<String> used) {
        for (var step : steps) {
            if (step instanceof UseContext use && used.add(use.ID().getText())) {
                var fixture = fixtures.get(use.ID().getText());
                if (fixture != null) collectFixtures(fixture.statement(), used);
            }
        }
    }

    private void emitTest(StringBuilder ts, TestContext test, String name) throws CompilationException {
        ts.append("test(").append(name).append(", async () => {\n")
                .append("  await databaseCase(async (t) => {\n");
        var body = new StringBuilder();
        if ("unit".equals(test.getStart().getText())) emitUnit(body, test);
        else emitSteps(body, test.statement(), test.qualified());
        ts.append(body.toString().indent(2)).append("  }, ")
                .append(scenarios.anyQuantum()).append(", ").append(quote(domain.getName())).append(");\n});\n\n");
    }

    private static String testName(TestContext test) throws CompilationException {
        try {
            return JSON.readValue(test.STRING().getText(), String.class);
        } catch (IOException invalid) {
            throw unsupported("invalid test name");
        }
    }

    private void emitUnit(StringBuilder ts, TestContext test) throws CompilationException {
        String name = test.qualified().identifier().getLast().getText();
        var service = domain.getMapsOfClass().values().stream()
                .filter(SppService.class::isInstance).map(SppService.class::cast)
                .filter(candidate -> name.equals(candidate.getFuncName()) && !(candidate instanceof SppScenario))
                .findFirst().orElseThrow(() -> unsupported("unknown atomic test service " + name));
        SpringTestEmitter.UnitTestKeys technicalKeys;
        try {
            technicalKeys = SpringTestEmitter.UnitTestKeys.allocate(domain, service);
        } catch (IllegalArgumentException refused) {
            throw unsupported(refused.getMessage() + " in test " + test.STRING().getText() + at(test));
        }
        var statements = new ArrayList<StatementContext>();
        expand(test.statement(), statements, new HashSet<>());
        var givenObjects = new HashMap<String, ObjectContext>();
        var given = new LinkedHashMap<String, String>();
        var givenArrays = new HashSet<String>();
        var givenName = new HashMap<String, String>();
        var assertions = new ArrayList<StatementContext>();
        for (var statement : statements) {
            if (statement instanceof GivenContext input && input.key() == null) {
                String participant = input.identifier().getText().toLowerCase(Locale.ROOT);
                givenName.put(participant, input.identifier().getText());
                if (input.array() != null) {
                    if (given.containsKey(participant)) throw unsupported("repeated given " + input.identifier().getText());
                    var items = new ArrayList<String>();
                    for (var item : input.array().value()) {
                        if (item.object() == null) throw unsupported("A given array holds objects");
                        items.add(value(item, false));
                    }
                    given.put(participant, "[" + String.join(",", items) + "]");
                    givenArrays.add(participant);
                } else {
                    if (givenArrays.contains(participant)) throw unsupported("repeated given " + input.identifier().getText());
                    given.put(participant, object(input.object()));
                    givenObjects.put(participant, input.object());
                }
            } else assertions.add(statement);
        }
        if (!technicalKeys.isEmpty()) {
            try {
                technicalKeys.map(service, statements, new SpringTestEmitter.UnitTestKeys.Target() {
                    @Override public String identity(SpringTestEmitter.UnitTestKeys.Keyed keyed) {
                        SpringDomainEmitter.Table table;
                        try {
                            table = repository.playerTable((SppClass) keyed.parameter().getType());
                        } catch (CompilationException unmapped) {
                            return null;
                        }
                        if (table == null || table.keys().size() != 1) return null;
                        String property = table.keys().getFirst().property();
                        return property.contains(".") || ((SppClass) keyed.parameter().getType()).getField(property) == null
                                ? null : property;
                    }

                    @Override public String given(SpringTestEmitter.UnitTestKeys.Keyed keyed, String field) {
                        var formal = keyed.parameter();
                        var object = givenObjects.get(formal.getName().toLowerCase(Locale.ROOT));
                        if (object == null && formal.getParticipantWireName() != null)
                            object = givenObjects.get(formal.getParticipantWireName().toLowerCase(Locale.ROOT));
                        if (object == null) return null;
                        try {
                            String value = fields(object).get(field);
                            return value == null ? null : JSON.readTree(value).asText();
                        } catch (CompilationException | IOException unreadable) {
                            return null;
                        }
                    }
                }, test.STRING().getText());
            } catch (IllegalArgumentException refused) {
                throw unsupported(refused.getMessage() + at(test));
            }
        }
        var args = new ArrayList<String>();
        for (var formal : TsScenarios.parameters(service)) {
            String participantKey = given.containsKey(formal.getName().toLowerCase(Locale.ROOT)) || formal.getParticipantWireName() == null
                    ? formal.getName().toLowerCase(Locale.ROOT) : formal.getParticipantWireName().toLowerCase(Locale.ROOT);
            String payload = given.remove(participantKey);
            boolean givenArray = givenArrays.remove(participantKey);
            // A collection the test does not give starts empty (an output collection the rule fills).
            if (payload == null && formal.getArrayDimension() != 0) {
                payload = "[]";
                givenArray = true;
            }
            if (givenArray && formal.getArrayDimension() == 0)
                throw unsupported("participant " + givenName.get(participantKey) + " is not a collection");
            if (payload != null && !givenArray && formal.getArrayDimension() != 0)
                throw unsupported("participant " + givenName.get(participantKey) + " is a collection: use [ ... ]");
            if (givenArray) {
                args.add(decode(formal, "t.payload(" + quote(payload) + ")", "model."));
                continue;
            }
            var defaults = new LinkedHashMap<String, String>();
            if (formal.getArrayDimension() == 0 && formal.getType() instanceof SppClass participant) {
                for (var field : participant.getSppFieldList()) {
                    if (field.getArrayDimension() != 0) continue;
                    String value = switch (field.getType().getName()) {
                        case "int", "long", "decimal", "BigDecimal" -> field.isNullableNumeric() ? null : "0";
                        case "boolean" -> "false";
                        case "String" -> quote("");
                        default -> null;
                    };
                    if (value != null) defaults.put(field.getName(), value);
                }
                var technical = technicalKeys.mapped(formal);
                if (technical != null && technical.injected()) defaults.put(technical.identity(), quote(technical.keyed().key()));
            }
            String input = "t.payload(" + quote(object(defaults)) + ")";
            if (payload != null) input = "Object.assign(" + input + " as object, t.payload(" + quote(payload) + "))";
            args.add(decode(formal, input, "model."));
        }
        if (!given.isEmpty()) throw unsupported("unknown atomic test participants on " + name);
        // An assertion on a participant reads the participant after the rule ran (as the Spring target does), so the
        // arguments are named; only a test with such an assertion pays for the block that scopes the names.
        var participantVariables = new HashMap<String, String>();
        var participantFormals = new HashMap<String, SppLocalVar>();
        if (assertions.stream().anyMatch(step -> step instanceof CompareContext compare && compare.reference().key() == null
                && !"reply".equals(compare.reference().identifier().getText()))) {
            var formals = TsScenarios.parameters(service);
            ts.append("  {\n");
            for (int index = 0; index < formals.size(); index++) {
                var formal = formals.get(index);
                String variable = "$p" + index;
                ts.append("  const ").append(variable).append(" = ").append(args.get(index)).append(";\n");
                args.set(index, variable);
                participantVariables.put(formal.getName().toLowerCase(Locale.ROOT), variable);
                participantFormals.put(formal.getName().toLowerCase(Locale.ROOT), formal);
                if (formal.getParticipantWireName() != null) {
                    participantVariables.putIfAbsent(formal.getParticipantWireName().toLowerCase(Locale.ROOT), variable);
                    participantFormals.putIfAbsent(formal.getParticipantWireName().toLowerCase(Locale.ROOT), formal);
                }
            }
        }
        String invocation;
        if (service.isImplicitParticipantCrud() && "insert".equals(service.getPersistenceOperation())
                && args.size() == 1 && TsScenarios.parameters(service).getFirst().getArrayDimension() == 0) {
            String model = service.getImplicitCrudTarget().getName();
            if (repository.table(model) == null) throw unsupported("atomic test storage on " + name);
            invocation = "await t.db.transaction().execute((trx) => repository.insert" + model + "(trx, " + args.getFirst() + "))";
        } else {
            scenarios.registerUnit(service);
            invocation = "rules." + name + "(" + String.join(", ", args) + ")";
        }
        listPlan = scenarios.listPlan(service);
        unitService = service;
        if (scenarios.unitPlan(service) != null) {
            ts.append("  let $moves: ReturnType<typeof rules.").append(name).append("> | undefined;\n");
            invocation = "($moves = " + invocation + ")";
            plannedTransfers = true;
        }
        ts.append("  await t.unit(async () => { return ").append(invocation).append("; });\n");
        unitKeys = technicalKeys;
        unitParticipants = participantVariables;
        unitFormals = participantFormals;
        try {
            emitSteps(ts, assertions, null);
        } finally {
            unitKeys = null;
            unitParticipants = null;
            unitFormals = null;
            listPlan = false;
            unitService = null;
        }
        if (!participantVariables.isEmpty()) ts.append("  }\n");
    }

    private void expand(List<StatementContext> statements, List<StatementContext> steps, Set<String> active)
            throws CompilationException {
        for (var statement : statements) {
            if (statement instanceof UseContext use) {
                String name = use.ID().getText();
                var fixture = fixtures.get(name);
                if (fixture == null || !active.add(name)) throw unsupported("invalid fixture " + name + at(use));
                expand(fixture.statement(), steps, active);
                active.remove(name);
            } else {
                steps.add(statement);
            }
        }
    }

    private String at(org.antlr.v4.runtime.ParserRuleContext location) {
        return " at " + suiteFile + ":" + location.getStart().getLine();
    }

    private void emitSteps(StringBuilder ts, List<StatementContext> steps, QualifiedContext defaultScenario)
            throws CompilationException {
        for (var step : steps) {
            String action = switch (step) {
                case FakeContext fake -> "t.fake(" + quote(fake.qualified().getText()) + ", t.payload("
                        + quote(object(fake.object())) + "))";
                case LocaleContext locale -> "t.locale(" + locale.STRING().getText() + ")";
                case UseContext use -> "await fixture_" + use.ID().getText() + "(t)";
                case RequestContext request -> {
                    if (request.alias != null) throw unsupported("named replies");
                    String name = route(request.qualified() == null ? defaultScenario : request.qualified());
                    yield request(name, request.object());
                }
                case AcceptedContext ignored -> "t.accepted()";
                case RejectedContext rejected -> "t.rejected("
                        + (rejected.ID() == null ? "" : quote(rejected.ID().getText())) + ")";
                case CompareContext assertion -> assertion(assertion);
                case GivenContext given -> seed(given);
                case JournalContext journal when unitService != null && scenarios.unitPlan(unitService) != null -> "expect($moves !== undefined && $moves.length > 0 ? 1 : 0, "
                        + "\"journal count\").toBe(" + journal.NUMBER().getText() + ")";
                case JournalContext journal -> "await t.journal(" + journal.NUMBER().getText() + ")";
                case TransferContext transfer -> transfer(transfer);
                default -> throw unsupported("test statement " + step.getStart().getText()
                        + " at line " + step.getStart().getLine());
            };
            ts.append("  ").append(action).append(";\n");
        }
    }

    private String request(String route, ObjectContext input) throws CompilationException {
        String name = route.substring(route.lastIndexOf('.') + 1);
        var owner = foreignOwner(route);
        var scenario = owner == null ? scenariosByName.get(name) : foreignScenario(owner, name);
        var ownerDomain = owner == null ? domain : owner;
        var declaration = InterfaceDeclarations.operation(scenario);
        String payload = quote(object(input));
        if (declaration == null || !declaration.hasRequestMapping()
                || !ownerDomain.getRuleBlock().getWebServiceNames().contains(name))
            return "await t.request(" + quote(route) + ", " + payload + ")";
        var bindings = new ArrayList<List<String>>();
        for (var entry : declaration.request()) {
            var participant = TsController.projectionParticipant(scenario, entry.participant(), entry.field());
            bindings.add(List.of(entry.kind(), entry.name(), participant.getParticipantWireName(), entry.field()));
        }
        return "await t.requestProjected(" + quote(Objects.requireNonNullElse(declaration.method(), "PUT")) + ", "
                + quote("/" + ownerDomain.getName() + "/" + declaration.path()) + ", " + payload + ", " + json(bindings) + ")";
    }

    private String route(QualifiedContext input) throws CompilationException {
        if (input == null) throw unsupported("fixture request without a scenario name");
        String name = input.getText();
        String domainPrefix = domain.getName() + ".";
        if (name.startsWith(domainPrefix)) name = name.substring(domainPrefix.length());
        if (!scenariosByName.containsKey(name)) {
            // A suite may drive a scenario of another domain of the same application.
            var other = foreignOwner(input.getText());
            if (other != null && foreignScenario(other, input.getText().substring(input.getText().lastIndexOf('.') + 1)) != null)
                return input.getText();
            throw unsupported("unknown test scenario " + name);
        }
        return qualified ? domainPrefix + name : name;
    }

    private SppDomain foreignOwner(String route) {
        int dot = route.lastIndexOf('.');
        if (dot < 0 || domain.getProject() == null) return null;
        String prefix = route.substring(0, dot);
        return prefix.equals(domain.getName()) ? null : domain.getProject().getDomain(prefix);
    }

    private static SppScenario foreignScenario(SppDomain owner, String name) {
        return owner.getMapsOfClass().values().stream().filter(SppScenario.class::isInstance).map(SppScenario.class::cast)
                .filter(candidate -> name.equals(candidate.getFuncName())).findFirst().orElse(null);
    }

    private record TestTable(SpringDomainEmitter.Table table, String model, String repository) { }

    private TestTable testTable(String participant) {
        var direct = repository.table(participant);
        if (direct != null) return new TestTable(direct, "model", "repository");
        var unit = domain.getSppClass(participant);
        var external = unit instanceof SppClass reference ? scenarios.externalRepository(reference) : null;
        String owner;
        String type;
        if (external != null) {
            owner = external.domainName();
            type = ((SppClass) unit).getReferenceSource().split("\\.", 2)[1];
        } else {
            // A role played by another domain, or a table of another domain named by a cross-domain suite.
            var play = domain.getRuleBlock().getRolePlays().stream()
                    .filter(candidate -> candidate.role().equals(participant)).findFirst().orElse(null);
            owner = play != null ? play.providerDomain() : scenarios.ownerOfTable(participant);
            type = play != null ? play.providerType() : participant;
            external = owner == null ? null : scenarios.externalRepository(owner);
            if (external == null) return null;
        }
        var table = external.table(type);
        if (table == null) return null;
        externalImports.add(owner);
        return new TestTable(table, "model_" + owner, "repository_" + owner);
    }

    private String transfer(TransferContext transfer) throws CompilationException {
        if (!scenarios.anyQuantum()) throw unsupported("transfer test without quantum storage");
        var legs = new ArrayList<String>();
        String missing = null;
        for (var leg : transfer.reference()) {
            String model = leg.identifier().getText();
            String field = leg.path().getText();
            var binding = testTable(model);
            var column = binding == null ? null : binding.table().column(field);
            if (column == null || !column.field().isQuantum() || leg.key() == null)
                throw unsupported("transfer assertion on " + leg.getText());
            legs.add(quote(binding.table().model().getName() + "." + field));
            String written = leg.key().STRING() == null ? leg.key().getText() : readKey(leg.key());
            var technical = unitKeys == null ? null : unitKeys.leg(model, written);
            if (technical == null) legs.add(key(leg.key()));
            else if (technical.missing() == null) legs.add(quote(technical.real()));
            else if (missing == null) missing = "t.compare(" + quote(model + " " + written) + ", \"==\", "
                    + quote(technical.missing()) + ")";
        }
        // A test key no participant has fails when the test runs (as the native runner fails it).
        if (missing != null) return missing;
        if (unitService != null && transfer.value().NUMBER() != null
                && new java.math.BigDecimal(transfer.value().NUMBER().getText()).signum() < 0) {
            negativeTransfer = true;
            return "expect.fail(\"Invalid transfer amount\")";
        }
        if (listPlan) return "expect(plannedTransfer($moves, " + String.join(", ", legs) + ", " + value(transfer.value(), true)
                + "), " + quote(transfer.getText()) + " + \": \" + JSON.stringify($moves)).toBe(true)";
        return "await t.transfer(" + String.join(", ", legs) + ", " + value(transfer.value(), true) + ")";
    }

    private String seed(GivenContext given) throws CompilationException {
        if (given.array() != null) throw unsupported("Functional given takes one object per key");
        String model = given.identifier().getText();
        var binding = testTable(model);
        if (binding == null) throw unsupported("test seed without a table for " + model);
        String payload = fixtureKey(binding.table(), given.key(), object(given.object()));
        String name = binding.table().model().getName();
        // A seed replaces a row an earlier fixture may have written.
        String row = binding.model() + ".read" + name + "(t.payload(" + quote(payload) + "))";
        return "{ const $row = " + row + "; await " + binding.repository() + ".delete" + name
                + "(t.db, $row).catch(() => undefined); await " + binding.repository() + ".insert" + name + "(t.db, $row); }";
    }

    private String assertion(CompareContext assertion) throws CompilationException {
        var reference = assertion.reference();
        String subject = reference.identifier().getText();
        String path = reference.path().getText();
        String actual;
        if (subject.equals("reply") && reference.key() == null) {
            actual = "t.reply(" + quote(path) + ")";
        } else if (reference.key() == null && unitParticipants != null) {
            String variable = unitParticipants.get(subject.toLowerCase(Locale.ROOT));
            if (variable == null) throw unsupported("unknown unit participant " + subject);
            actual = "t.participant(" + variable + ", " + quote(path) + ")";
            // a DateTime is compared in its text form, as the native and Spring targets compare it (the model holds epoch milliseconds)
            var formal = unitFormals.get(subject.toLowerCase(Locale.ROOT));
            if (readsDateTime(formal, path))
                actual = "((value) => value == null ? value : instantText(value as number))(" + actual + ")";
            // A balance the update moves reads as after the update, as on native: the given value plus its movement.
            var position = SpringTestEmitter.UnitPosition.find(scenarios.unitPlan(unitService), formal, path);
            if (position != null) {
                String prefix = path.substring(0, path.lastIndexOf('.') + 1);
                String keys = position.keys().stream().map(key -> "t.participant(" + variable + ", "
                        + quote(prefix + key) + ")").collect(java.util.stream.Collectors.joining(", "));
                if (position.keys().size() != 1) compositeKeys = true;
                String row = position.keys().size() == 1 ? keys : "compositeKey([" + keys + "] as KeyPart[])";
                actual = "plannedAfter(" + actual + ", $moves, " + quote(position.attribute()) + ", " + row + ")";
            }
        } else {
            var binding = testTable(subject);
            if (binding == null || binding.table().column(path) == null || reference.key() == null)
                throw unsupported("test assertion on " + reference.getText());
            String payload = fixtureKey(binding.table(), reference.key(), "{}");
            String name = binding.table().model().getName();
            actual = "await t.stored(" + binding.model() + ".read" + name + "(t.payload(" + quote(payload)
                    + ")), " + binding.repository() + ".find" + name + ", " + quote(path) + ")";
            var column = binding.table().column(path);
            // a stored DateTime is compared in its text form, as the reply carries it
            if (column.field() != null && column.field().getType() != null && "DateTime".equals(column.field().getType().getName()))
                actual = "((value) => value == null ? value : instantText(value as number))(" + actual + ")";
        }
        return "t.compare(" + actual + ", " + quote(assertion.OP().getText())
                + ", " + value(assertion.value(), true) + ")";
    }

    /** Whether the participant path ends at one DateTime (a field of a nested participant, a collection member or an element of a DateTime[] field too). */
    private static boolean readsDateTime(SppLocalVar formal, String path) {
        Object type = formal.getType();
        int dimension = formal.getArrayDimension();
        boolean date = false;
        boolean dateType = false;
        var parts = java.util.regex.Pattern.compile("[A-Za-z0-9_$]+").matcher(path);
        while (parts.find()) {
            String part = parts.group();
            date = false;
            if (dimension > 0) {
                if (!Character.isDigit(part.charAt(0))) return false;
                dimension--;
                // an element of a DateTime[] field is a DateTime once every index is given
                date = dimension == 0 && dateType;
            } else if (type instanceof SppClass model) {
                var field = model.getSppFieldList().stream().filter(candidate -> candidate.getName().equalsIgnoreCase(part))
                        .findFirst().orElse(null);
                if (field == null) return false;
                type = field.getType();
                dimension = field.getArrayDimension();
                dateType = type != null && "DateTime".equals(field.getType().getName());
                date = dimension == 0 && dateType;
            } else return false;
        }
        return date;
    }

    private static String fixtureKey(SpringDomainEmitter.Table table, KeyContext declared, String payload)
            throws CompilationException {
        try {
            var facts = (ObjectNode) JSON.readTree(payload);
            var keys = table.keys();
            List<JsonNode> keyValues = List.of();
            if (declared != null) {
                var key = JSON.readTree(key(declared));
                if (keys.size() == 1) keyValues = List.of(key);
                else {
                    var parts = CompositeObjectId.decode(key.asText(), keys.size());
                    // A label that is no encoded composite id only names the row; its key facts are then in the payload.
                    if (!parts.isEmpty())
                        keyValues = parts.stream().<JsonNode>map(JSON.getNodeFactory()::textNode).toList();
                    else if (!keys.stream().allMatch(column -> payloadHas(facts, column.property())))
                        throw unsupported("test fixture key without " + keys.size() + " parts for " + table.name());
                }
            }
            for (int index = 0; index < keys.size(); index++) {
                var column = keys.get(index);
                String[] parts = column.property().split("\\.");
                var owner = facts;
                for (int segment = 0; segment < parts.length - 1; segment++)
                    owner = owner.withObjectProperty(parts[segment]);
                String field = parts[parts.length - 1];
                var supplied = owner.get(field);
                var effective = keyValues.isEmpty() ? supplied : keyValues.get(index);
                if ("BOOLEAN".equals(column.type()) && effective != null && effective.isTextual()) {
                    effective = switch (effective.asText()) {
                        case "true" -> JSON.getNodeFactory().booleanNode(true);
                        case "false" -> JSON.getNodeFactory().booleanNode(false);
                        default -> throw unsupported("invalid boolean test fixture key " + column.property() + " for " + table.name());
                    };
                }
                if (effective == null || effective.isNull())
                    throw unsupported("missing test fixture key " + column.property() + " for " + table.name());
                if (supplied != null && !equivalentKey(column, supplied, effective))
                    throw unsupported("contradictory test fixture key " + column.property() + " for " + table.name());
                owner.set(field, effective);
            }
            return JSON.writeValueAsString(facts);
        } catch (IOException | IllegalArgumentException invalid) {
            throw unsupported("invalid test fixture key or payload for " + table.name());
        }
    }

    private static boolean payloadHas(ObjectNode facts, String property) {
        JsonNode node = facts;
        for (String part : property.split("\\.")) node = node == null ? null : node.get(part);
        return node != null && !node.isNull();
    }

    private static boolean equivalentKey(SpringDomainEmitter.Column column, JsonNode first, JsonNode second) {
        if (TsExpressions.numeric(column.field()))
            return new BigDecimal(first.asText()).compareTo(new BigDecimal(second.asText())) == 0;
        return first.equals(second);
    }

    private String object(ObjectContext object) throws CompilationException {
        return object(fields(object));
    }

    private static String object(Map<String, String> values) {
        return values.entrySet().stream().map(field -> quote(field.getKey()) + ":" + field.getValue())
                .collect(Collectors.joining(",", "{", "}"));
    }

    private Map<String, String> fields(ObjectContext object) throws CompilationException {
        var fields = new LinkedHashMap<String, String>();
        for (var field : object.field()) {
            String key = field.STRING() != null ? field.STRING().getText() : quote(field.identifier().getText());
            try {
                key = JSON.readValue(key, String.class);
            } catch (IOException invalid) {
                throw unsupported("invalid test object field " + key);
            }
            fields.put(key, value(field.value(), false));
        }
        return fields;
    }

    private String value(ValueContext input, boolean comparison) throws CompilationException {
        if (input.replyValue() != null) {
            if (input.replyValue().alias != null) throw unsupported("named replies");
            String path = input.replyValue().path().getText();
            return comparison ? "t.reply(" + quote(path) + ")" : json(Map.of("$sppPreviousReply", path));
        }
        if (input.identifier() != null && caseBindings.containsKey(input.getText())) {
            // A number a case row binds compares as a decimal, as a number written in place does.
            String bound = caseBindings.get(input.getText());
            return comparison && bound.matches("-?[0-9]+([.][0-9]+)?") ? "decimal(" + quote(bound) + ")" : bound;
        }
        if (input.array() != null) {
            if (comparison) throw unsupported("array value in a test comparison");
            var items = new ArrayList<String>();
            for (var item : input.array().value()) items.add(value(item, false));
            return "[" + String.join(",", items) + "]";
        }
        if (input.object() != null) return object(input.object());
        if (input.NUMBER() != null && comparison) return "decimal(" + quote(input.getText()) + ")";
        if (input.identifier() != null) return quote(input.getText());
        return input.getText();
    }

    private static String readKey(KeyContext key) throws CompilationException {
        try {
            return JSON.readValue(key.STRING().getText(), String.class);
        } catch (IOException invalid) {
            throw unsupported("invalid test key " + key.getText());
        }
    }

    private static String key(KeyContext key) {
        if (key.NUMBER() != null) return quote(key.getText());
        return key.STRING() == null ? quote(key.getText()) : key.getText();
    }
}
