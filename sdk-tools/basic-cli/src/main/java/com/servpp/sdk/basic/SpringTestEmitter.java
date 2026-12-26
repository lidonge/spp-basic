package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.servpp.lang.antlr.SppTestParser.*;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.app.expr.EnumValue;
import com.servpp.sdk.CompilationException;
import com.servpp.service.repository.CompositeObjectId;
import com.servpp.service.repository.TableOps;
import com.servpp.service.test.SppTestPlatformKeys;
import org.antlr.v4.runtime.ParserRuleContext;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.servpp.sdk.basic.SpringDomainEmitter.line;
import static com.servpp.sdk.basic.SpringDomainEmitter.upper;
import static com.servpp.sdk.basic.SpringDomainEmitter.typeWords;
import static com.servpp.sdk.basic.SpringProjectEmitter.unsupported;

final class SpringTestEmitter {
    private final SpringProjectEmitter project;
    private final SpringDomainEmitter emitter;
    private final SppDomain domain;
    private final String pkg;
    private final Map<String, SpringDomainEmitter.Table> tables;
    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, FixtureContext> fixtures = new LinkedHashMap<>();
    private String file;
    private boolean unitComparisons;
    private boolean unitAfter;

    /** One balance on a participant path, with the properties that identify its actual row in this target. */
    record UnitPosition(String attribute, List<String> keys) {
        static UnitPosition find(Map<String, UnitPosition> positions, SppLocalVar formal, String path) {
            if (positions == null) return null;
            String canonical = formal.getName() + "." + path.replaceAll("\\[\\d+\\]", "");
            return positions.get(canonical);
        }
    }

    /** A trailing each can iterate a collection parameter or a directly named collection on a participant. */
    static boolean unitCollection(SppService service, String path) {
        String[] parts = path.split("\\.");
        var formal = service.getLocalVar(parts[0]);
        if (formal == null) return false;
        if (parts.length == 1) return formal.isParticipantCollection();
        return parts.length == 2 && formal.getArrayDimension() == 0 && formal.getType() instanceof SppClass type
                && type.getField(parts[1]) != null && type.getField(parts[1]).getArrayDimension() == 1;
    }
    private Map<String, JsonNode> caseValues = Map.of();
    private record Entry(SpringDomainEmitter target, String domain, String name) { }
    private final Set<Entry> privateScenarios = new LinkedHashSet<>();

    SpringTestEmitter(SpringProjectEmitter project, SpringDomainEmitter emitter, SppDomain domain, String pkg,
                      Map<String, SpringDomainEmitter.Table> tables) {
        this.project = project;
        this.emitter = emitter;
        this.domain = domain;
        this.pkg = pkg;
        this.tables = tables;
    }

    int emit(Path source, SuiteContext suite, int index) throws IOException, CompilationException {
        file = source.getFileName().toString();
        if (!suite.ID(0).getText().equals(domain.getName()))
            throw limitation(suite, "external test domain");
        // A native test datasource property names the case's fixture store. The emitted
        // test uses its own case-local Spring datasource for the same seed and assertions.
        if (suite.STRING() != null && !readString(suite.STRING().getText()).matches("[A-Za-z][A-Za-z0-9_.-]*"))
            throw limitation(suite, "external test datasource");
        if (suite.ID().size() == 2 && !project.applicationContains(suite.ID(1).getText(), domain.getName()))
            throw limitation(suite, "unknown test application");
        for (var fixture : suite.fixture()) fixtures.put(fixture.ID().getText(), fixture);
        String suiteName = typeWords(file.substring(0, file.lastIndexOf('.')));
        if (suiteName.isEmpty()) suiteName = "Scenario";
        String fixtureClass = suiteName + "TestFixture";
        if (project.hasTestJavaFile(pkg, fixtureClass)) {
            suiteName += index;
            fixtureClass = suiteName + "TestFixture";
        }
        String imports = """
                import java.math.BigDecimal;
                import com.fasterxml.jackson.databind.JsonNode;
                import com.fasterxml.jackson.databind.ObjectMapper;
                import org.junit.jupiter.api.DisplayName;
                import org.junit.jupiter.api.Test;
                import org.springframework.http.HttpMethod;
                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
                import org.springframework.boot.test.context.SpringBootTest;
                import org.springframework.jdbc.core.JdbcTemplate;
                import org.springframework.test.annotation.DirtiesContext;
                import org.springframework.test.web.servlet.MockMvc;

                import static org.junit.jupiter.api.Assertions.*;
                import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

                """;
        boolean fakes = suite.fixture().stream().flatMap(fixture -> fixture.statement().stream()).anyMatch(FakeContext.class::isInstance)
                || suite.test().stream().flatMap(test -> test.statement().stream()).anyMatch(FakeContext.class::isInstance);
        if (fakes) project.emitTestFakes();
        var fixtureCode = new StringBuilder(imports);
        line(fixtureCode, 0, "abstract class " + fixtureClass + " {");
        line(fixtureCode, 1, "@Autowired MockMvc http;");
        line(fixtureCode, 1, "@Autowired ObjectMapper json;");
        line(fixtureCode, 1, "@Autowired JdbcTemplate db;");
        if (project.proceeding)
            line(fixtureCode, 1, "@Autowired java.util.List<com.servpp.service.technical.ProceedingService.Host> hooks;");
        if (fakes) line(fixtureCode, 1, "@Autowired " + project.basePackage() + ".ProviderFakes fakes;");
        boolean units = suite.test().stream().anyMatch(test -> test.getStart().getText().equals("unit"));
        if (units) {
            line(fixtureCode, 1, "@Autowired org.springframework.context.ApplicationContext context;");
            line(fixtureCode, 1, "@Autowired org.springframework.transaction.PlatformTransactionManager tx;");
        }
        int count = 0;
        boolean dynamicRequests = false;
        var testClasses = new LinkedHashMap<String, String>();
        tests:
        for (var test : suite.test()) {
            String location = file + " " + test.STRING().getText();
            String displayName = readString(test.STRING().getText());
            String stem = typeWords(displayName);
            if (stem.length() > 70) stem = stem.substring(0, 70);
            if (stem.isEmpty()) stem = "Case";
            String testName = suiteName + stem + "Test";
            for (int suffix = 2; testClasses.containsKey(testName); suffix++)
                testName = suiteName + stem + suffix + "Test";
            var java = new StringBuilder();
            Entry scenario;
            var steps = new ArrayList<StatementContext>();
            try {
                if (test.getStart().getText().equals("unit")) {
                    int priorCount = count;
                    count = emitUnit(java, test, count);
                    if (count > priorCount) testClasses.put(testName, java.toString());
                    continue;
                }
                scenario = scenario(test.qualified());
                flatten(test.statement(), steps, new HashSet<>());
            } catch (CompilationException failure) {
                if (!project.skipUnsupportedTest(location, failure)) project.reportUnsupported(file, failure);
                continue;
            }
            java.append('\n');
            line(java, 1, "@Test");
            line(java, 1, "@DisplayName(" + quote(displayName) + ")");
            line(java, 1, "void verifiesScenario() throws Exception {");
            line(java, 2, "org.springframework.test.web.servlet.MvcResult response = null;");
            boolean journal = steps.stream().anyMatch(step -> step instanceof JournalContext || step instanceof TransferContext);
            if (journal && project.hasTransfers()) line(java, 2, "long journalStart = 0;");
            String locale = "en-US";
            boolean projected = false;
            for (var statement : steps) {
                try {
                    switch (statement) {
                        case LocaleContext next -> locale = readString(next.STRING().getText());
                        case RequestContext request -> {
                            if (request.alias != null) throw limitation(request, "named replies");
                            Entry name = request.qualified() == null ? scenario : scenario(request.qualified());
                            if (journal && project.hasTransfers())
                                line(java, 2, "journalStart = db.queryForObject("
                                        + quote("SELECT COALESCE(MAX(\"ID\"), 0) FROM " + SpringProjectEmitter.JOURNAL) + ", Long.class);");
                            var replyValues = new IdentityHashMap<JsonNode, String>();
                            projected = emitRequest(java, name, locale, request, projected, replyValues);
                            dynamicRequests |= !replyValues.isEmpty();
                        }
                        case AcceptedContext ignored -> line(java, 2, "assertEquals(200, response.getResponse().getStatus());");
                        case RejectedContext rejected -> {
                            if (projected)
                                line(java, 2, "assertTrue(response.getResponse().getStatus() >= 400);");
                            else line(java, 2, "assertEquals(400, response.getResponse().getStatus());");
                            if (rejected.ID() != null)
                                line(java, 2, "assertEquals(" + quote(rejected.ID().getText()) + ", body(response).path("
                                        + quote(projected ? "code" : "error") + ").asText());");
                        }
                        case GivenContext given -> seed(java, given);
                        case FakeContext fake -> emitFake(java, fake);
                        case CompareContext compare -> compare(java, compare, projected);
                        case JournalContext expected -> emitJournalCount(java, expected);
                        case TransferContext transfer -> emitTransferAssertion(java, transfer);
                        default -> throw limitation(statement, "test statement " + statement.getStart().getText());
                    }
                } catch (CompilationException failure) {
                    if (project.skipUnsupportedTest(location, failure)) continue tests;
                    project.reportUnsupported(location, failure);
                }
            }
            line(java, 1, "}");
            testClasses.put(testName, java.toString());
            count++;
        }
        fixtureCode.append("""

                    protected JsonNode body(org.springframework.test.web.servlet.MvcResult result) throws Exception {
                        return json.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                                .readTree(result.getResponse().getContentAsString());
                    }

                    protected static void compare(JsonNode actual, String operator, JsonNode expected) {
                        boolean missing = actual.isMissingNode() || actual.isNull();
                        Integer order = null;
                        if (expected.isNull() && missing) order = 0;
                        else if (!missing && expected.isNumber()) {
                            try {
                                if (actual.isNumber() || actual.isTextual())
                                    order = new BigDecimal(actual.asText()).compareTo(expected.decimalValue());
                            } catch (NumberFormatException ignored) {
                                // The native comparison treats nonnumeric values as different.
                            }
                        } else if (!missing && expected.isBoolean() && actual.isBoolean())
                            order = Boolean.compare(actual.asBoolean(), expected.asBoolean());
                        else if (!missing && !expected.isNull() && !expected.isBoolean())
                            order = (actual.isValueNode() ? actual.asText() : actual.toString())
                                    .compareTo(expected.isValueNode() ? expected.asText() : expected.toString());
                        boolean match = switch (operator) {
                            case "==" -> order != null && order == 0;
                            case "!=" -> order == null || order != 0;
                            case "<" -> order != null && order < 0;
                            case ">" -> order != null && order > 0;
                            case "<=" -> order != null && order <= 0;
                            case ">=" -> order != null && order >= 0;
                            default -> throw new IllegalArgumentException(operator);
                        };
                        assertTrue(match, () -> actual + " " + operator + " " + expected);
                    }

                    protected JsonNode expected(String value) throws Exception {
                        return json.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                                .readTree(value);
                    }
                """);
        fixtureCode.append("""

                    protected JsonNode replyValue(org.springframework.test.web.servlet.MvcResult response, String path)
                            throws Exception {
                        assertNotNull(response, "No previous reply for " + path);
                        JsonNode value = body(response);
                        for (var pointer = com.fasterxml.jackson.core.JsonPointer.compile(path);
                             !pointer.matches(); pointer = pointer.tail()) {
                            String member = pointer.getMatchingProperty();
                            if (value.isNull()) break;
                            if (value.isArray() && "size".equals(member))
                                value = json.getNodeFactory().numberNode(value.size());
                            else if (value.isArray()) value = value.path(pointer.getMatchingIndex());
                            else value = value.path(member);
                        }
                        assertFalse(value.isMissingNode(), "No previous reply value at " + path);
                        return value;
                    }
                """);
        if (unitComparisons) fixtureCode.append("""

                    protected JsonNode unitValue(Object argument, String path) {
                        JsonNode value = json.valueToTree(argument);
                        for (var pointer = com.fasterxml.jackson.core.JsonPointer.compile(path);
                             !pointer.matches() && !value.isNull() && !value.isMissingNode(); pointer = pointer.tail()) {
                            String member = pointer.getMatchingProperty();
                            if (value.isArray() && "size".equals(member))
                                value = json.getNodeFactory().numberNode(value.size());
                            else if (value.isArray()) value = value.path(pointer.getMatchingIndex());
                            else value = value.properties().stream()
                                    .filter(field -> field.getKey().equalsIgnoreCase(member))
                                    .map(java.util.Map.Entry::getValue).findFirst()
                                    .orElse(json.getNodeFactory().missingNode());
                        }
                        return value;
                    }
                """);
        if (unitAfter) fixtureCode.append("""

                    protected JsonNode unitAfter(JsonNode given, BigDecimal moved) {
                        BigDecimal value = given.isNumber() || given.isTextual() ? new BigDecimal(given.asText()) : BigDecimal.ZERO;
                        return json.getNodeFactory().numberNode(value.add(moved));
                    }
                """);
        if (dynamicRequests) fixtureCode.append("""

                    protected void replaceValue(JsonNode payload, String path, JsonNode value) {
                        var pointer = com.fasterxml.jackson.core.JsonPointer.compile(path);
                        JsonNode parent = payload.at(pointer.head());
                        if (parent instanceof com.fasterxml.jackson.databind.node.ArrayNode array)
                            array.set(pointer.last().getMatchingIndex(), value);
                        else ((com.fasterxml.jackson.databind.node.ObjectNode) parent)
                                .set(pointer.last().getMatchingProperty(), value);
                    }
                """);
        String testImports = project.testServiceImports();
        boolean hasConfiguration = fakes || !privateScenarios.isEmpty() || !testImports.isEmpty();
        if (hasConfiguration) emitConfiguration(fixtureCode, fakes, testImports);
        fixtureCode.append("}\n");
        project.testJavaFile(pkg, fixtureClass, fixtureCode.toString());
        String configuration = project.basePackage() + ".Application.class";
        if (hasConfiguration) configuration += ", " + fixtureClass + ".TestBeans.class";
        for (var testClass : testClasses.entrySet()) {
            var java = new StringBuilder(imports);
            line(java, 0, "@SpringBootTest(classes = {" + configuration + "}, properties = {\"spp.web-startup.enabled=false\", \"spp.web.envelope-enabled=true\"})");
            line(java, 0, "@AutoConfigureMockMvc");
            if (project.usesReadCache()) line(java, 0, "@org.junit.jupiter.api.extension.ExtendWith(" + project.basePackage() + ".SppCacheAudit.class)");
            line(java, 0, "@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)");
            line(java, 0, "class " + testClass.getKey() + " extends " + fixtureClass + " {");
            java.append(testClass.getValue()).append("}\n");
            project.testJavaFile(pkg, testClass.getKey(), java.toString());
        }
        return count;
    }

    private void emitConfiguration(StringBuilder java, boolean fakes, String testImports) throws CompilationException {
        line(java, 1, "@org.springframework.boot.test.context.TestConfiguration");
        if (!testImports.isEmpty())
            line(java, 1, "@org.springframework.context.annotation.Import({" + testImports + "})");
        line(java, 1, "static class TestBeans {");
        if (fakes)
            line(java, 2, "@org.springframework.context.annotation.Bean " + project.basePackage()
                    + ".ProviderFakes providerFakes(ObjectMapper json) { return new " + project.basePackage()
                    + ".ProviderFakes(json, " + quote(domain.getName()) + "); }");
        if (!privateScenarios.isEmpty())
            line(java, 2, "@org.springframework.context.annotation.Bean TestScenarioEndpoint testScenarioEndpoint("
                    + "org.springframework.context.ApplicationContext context) { return new TestScenarioEndpoint(context); }");
        line(java, 1, "}");
        if (privateScenarios.isEmpty()) return;
        line(java, 1, "@org.springframework.boot.test.context.TestComponent");
        line(java, 1, "@org.springframework.web.bind.annotation.RestController");
        line(java, 1, "static class TestScenarioEndpoint {");
        line(java, 2, "private final org.springframework.context.ApplicationContext context;");
        line(java, 2, "TestScenarioEndpoint(org.springframework.context.ApplicationContext context) { this.context = context; }");
        for (var entry : privateScenarios) {
            String name = entry.name();
            String service = project.basePackage() + "." + entry.domain() + "." + SpringDomainEmitter.scenarioClass(name);
            var scenario = entry.target().namedScenario(name);
            String request = service + "." + upper(name) + "Request";
            line(java, 2, "@org.springframework.web.bind.annotation.PostMapping(" + quote(entry.target().webPath(name, null)) + ")");
            line(java, 2, "java.util.Map<String, Object> " + entry.domain() + "_" + name + "(@org.springframework.web.bind.annotation.RequestBody "
                    + request + " request) {");
            String args = scenario.getServiceBody().getSppLocalVarList().stream()
                    .map(participant -> "request." + participant.getParticipantWireName() + "()")
                    .collect(Collectors.joining(", "));
            line(java, 3, "return java.util.Map.of(\"participants\", context.getBean(" + service + ".class)." + name + "(" + args + "), \"replayed\", false);");
            line(java, 2, "}");
        }
        line(java, 1, "}");
    }

    private void emitFake(StringBuilder java, FakeContext fake) throws CompilationException, IOException {
        String qualified = fake.qualified().getText();
        String[] parts = qualified.split("\\.", 2);
        var target = parts.length == 2 ? project.providerDomain(parts[0]) : null;
        if (target == null || domain.getName().equals(parts[0]) || target.unitService(parts[1]) == null
                || !project.sharesApplication(domain.getName(), parts[0]))
            throw limitation(fake, "unknown cross-domain fake " + qualified);
        var body = object(fake.object());
        boolean quantum = target.unitService(parts[1]).isDeclaredQuantumService();
        if (quantum != body.has("transfers") || quantum && (!body.path("transfers").isArray() || body.size() != 1))
            throw limitation(fake, "unsupported fake result for " + qualified);
        line(java, 2, "fakes.reply(" + quote(qualified) + ", " + quote(body.toString()) + ");");
    }

    private int emitUnit(StringBuilder java, TestContext test, int count) throws IOException, CompilationException {
        String name = localName(test.qualified());
        var service = emitter.unitService(name);
        if (service == null || emitter.unitOwner(service) == null)
            throw limitation(test, "unit dispatch for " + name);
        UnitTestKeys technicalKeys;
        try {
            technicalKeys = UnitTestKeys.allocate(domain, service);
        } catch (IllegalArgumentException refused) {
            throw limitation(test, refused.getMessage() + " in test " + test.STRING().getText());
        }
        var formals = service.getServiceBody().getSppLocalVarList();
        for (var formal : formals) {
            if (formal.getArrayDimension() > 1 || !(formal.getType() instanceof SppClass model) || model.getType() == null)
                throw limitation(test, "unsupported unit participant type for " + formal.getName());
        }
        var steps = new ArrayList<StatementContext>();
        flatten(test.statement(), steps, new HashSet<>());
        var cases = test.cases();
        if (cases == null) {
            emitUnitCase(java, test, service, technicalKeys, steps, 0, "");
            count++;
        } else {
            int index = 0;
            for (var row : cases.row()) {
                var bindings = new LinkedHashMap<String, JsonNode>();
                for (int column = 0; column < cases.ID().size(); column++)
                    bindings.put(cases.ID(column).getText(), value(row.value(column)));
                caseValues = bindings;
                try {
                    index++;
                    emitUnitCase(java, test, service, technicalKeys, steps, index, " [" + index + "]");
                    count++;
                } finally {
                    caseValues = Map.of();
                }
            }
        }
        return count;
    }

    /** The unit-test defaults of a participant: zero, false and the empty text for the unset plain facts. */
    private com.fasterxml.jackson.databind.node.ObjectNode unitDefaults(SppClass participant) {
        var input = json.createObjectNode();
        for (var field : participant.getSppFieldList()) {
            if (field.getArrayDimension() != 0) continue;
            switch (field.getType().getName()) {
                case "int", "long", "decimal", "BigDecimal" -> input.put(field.getName(), 0);
                case "boolean" -> input.put(field.getName(), false);
                case "String" -> input.put(field.getName(), "");
                default -> { }
            }
        }
        return input;
    }

    private JsonNode array(ArrayContext array) throws IOException, CompilationException {
        var values = json.createArrayNode();
        for (var item : array.value()) {
            if (item.object() == null) throw limitation(item, "A given array holds objects");
            values.add(value(item));
        }
        return values;
    }

    private int unitParticipant(List<SppLocalVar> parameters, String name, ParserRuleContext location)
            throws CompilationException {
        int match = -1;
        for (int i = 0; i < parameters.size(); i++) {
            var parameter = parameters.get(i);
            if (parameter.getName().equalsIgnoreCase(name) || parameter.getParticipantWireName().equalsIgnoreCase(name)) {
                if (match >= 0) throw limitation(location, "ambiguous unit participant " + name);
                match = i;
            }
        }
        if (match < 0) throw limitation(location, "unknown unit participant " + name);
        return match;
    }

    private void emitUnitCase(StringBuilder java, TestContext test, SppService service, UnitTestKeys technicalKeys,
                              List<StatementContext> steps, int row, String suffix) throws IOException, CompilationException {
        var parameters = service.getServiceBody().getSppLocalVarList();
        var bodies = new LinkedHashMap<String, JsonNode>();
        for (var step : steps) {
            if (!(step instanceof GivenContext given)) continue;
            String supplied = given.identifier().getText();
            var parameter = parameters.get(unitParticipant(parameters, supplied, given));
            if (given.array() != null) {
                if (!parameter.isParticipantCollection())
                    throw limitation(given, "participant " + supplied + " is not a collection");
                if (given.key() != null || bodies.putIfAbsent(parameter.getName(), array(given.array())) != null)
                    throw limitation(given, "repeated given " + supplied);
                continue;
            }
            if (parameter.isParticipantCollection())
                throw limitation(given, "participant " + supplied + " is a collection: use [ ... ]");
            if (given.key() != null || bodies.putIfAbsent(parameter.getName(), object(given.object())) != null)
                throw limitation(given, "unresolved or repeated unit participant " + supplied);
        }
        if (!technicalKeys.isEmpty()) {
            try {
                technicalKeys.map(service, steps, new UnitTestKeys.Target() {
                    @Override public String identity(UnitTestKeys.Keyed keyed) {
                        var table = tables.get(keyed.type());
                        if (table == null || table.keys().size() != 1) return null;
                        String property = table.key().property();
                        return property.contains(".") || ((SppClass) keyed.parameter().getType()).getField(property) == null
                                ? null : property;
                    }

                    @Override public String given(UnitTestKeys.Keyed keyed, String field) {
                        var body = bodies.get(keyed.parameter().getName());
                        var value = body == null ? null : body.get(field);
                        return value == null ? null : value.isNull() ? "null" : value.asText();
                    }
                }, test.STRING().getText() + suffix);
            } catch (IllegalArgumentException refused) {
                throw limitation(test, refused.getMessage());
            }
        }
        var javaCase = new StringBuilder();
        line(javaCase, 1, "@Test");
        line(javaCase, 1, "@DisplayName(" + quote(readString(test.STRING().getText()) + suffix) + ")");
        String method = row == 0 ? "verifiesRule" : "verifiesRuleCase" + row;
        line(javaCase, 1, "void " + method + "() throws Exception {");
        var args = new ArrayList<String>();
        for (var parameter : parameters) {
            String variable = "argument" + args.size();
            args.add(variable);
            if (parameter.isParticipantCollection()) {
                line(javaCase, 2, "var " + variable + " = new java.util.ArrayList<" + parameter.getType().getName() + ">();");
                if (bodies.get(parameter.getName()) instanceof com.fasterxml.jackson.databind.node.ArrayNode elements)
                    for (var element : elements) {
                        var item = unitDefaults((SppClass) parameter.getType());
                        if (element instanceof com.fasterxml.jackson.databind.node.ObjectNode given) item.setAll(given);
                        line(javaCase, 2, variable + ".add(json.readValue(" + quote(item.toString()) + ", "
                                + parameter.getType().getName() + ".class));");
                    }
                continue;
            }
            var input = unitDefaults((SppClass) parameter.getType());
            if (bodies.get(parameter.getName()) instanceof com.fasterxml.jackson.databind.node.ObjectNode given)
                input.setAll(given);
            var technical = technicalKeys.mapped(parameter);
            if (technical != null && technical.injected()) input.put(technical.identity(), technical.keyed().key());
            String payload = input.toString();
            line(javaCase, 2, "var " + variable + " = json.readValue(" + quote(payload) + ", " + parameter.getType().getName()
                    + ".class);");
        }
        boolean needsWork = emitter.unitNeedsWork(service);
        if (needsWork) line(javaCase, 2, "var work = new " + project.basePackage() + ".UnitOfWork();");
        String arguments = String.join(", ", args);
        String owner = emitter.unitOwner(service);
        String unit = owner.endsWith("Rules") ? owner : "context.getBean(" + owner + ".class)";
        String trace = emitter.unitNeedsTrace(service)
                ? "context.getBean(" + project.basePackage() + ".InvocationTrace.class), " : "";
        String prefix = trace + (needsWork ? "work, " : "");
        String invoke = unit + "." + service.getFuncName() + "("
                + (arguments.isEmpty() && !prefix.isEmpty() ? prefix.substring(0, prefix.length() - 2) : prefix + arguments)
                + ")";
        if (service.isImplicitParticipantCrud()) {
            invoke = "new org.springframework.transaction.support.TransactionTemplate(tx).executeWithoutResult(status -> " + unit + "."
                    + service.getFuncName() + "(work, true, "
                    + arguments + "))";
        }
        var positions = service.isDeclaredQuantumService() ? emitter.unitPlan(service) : null;
        boolean listPlan = service.isDeclaredQuantumService() && !emitter.singleTransfer(service);
        if (listPlan) {
            line(javaCase, 2, "java.util.List<" + owner + ".Move> moves = null;");
            invoke = "moves = " + invoke;
        } else if (service.isDeclaredQuantumService()) {
            line(javaCase, 2, owner + ".Move move = null;");
            invoke = "move = " + invoke;
        }
        String business = project.basePackage() + ".BusinessException";
        line(javaCase, 2, business + " rejected = null;");
        line(javaCase, 2, "try { " + invoke + "; } catch (" + business + " failure) { rejected = failure; }");
        for (var step : steps) {
            switch (step) {
                case GivenContext ignored -> { }
                case AcceptedContext ignored -> line(javaCase, 2, "assertNull(rejected);");
                case RejectedContext rejected -> {
                    line(javaCase, 2, "assertNotNull(rejected);");
                    if (rejected.ID() != null)
                        line(javaCase, 2, "assertEquals(" + quote(rejected.ID().getText()) + ", rejected.getMessage());");
                }
                case TransferContext transfer when service.isDeclaredQuantumService() && value(transfer.value()).isNumber()
                        && value(transfer.value()).decimalValue().signum() < 0 ->
                    line(javaCase, 2, "fail(\"Invalid transfer amount\");");
                case TransferContext transfer when listPlan -> {
                    var from = transfer.reference(0);
                    var to = transfer.reference(1);
                    if (from.key() == null || to.key() == null || !value(transfer.value()).isNumber())
                        throw limitation(transfer, "nonliteral unit transfer");
                    String fromKey = planKey(javaCase, technicalKeys, from);
                    String toKey = planKey(javaCase, technicalKeys, to);
                    if (fromKey == null || toKey == null) continue;
                    String source = from.identifier().getText() + "." + from.path().getText();
                    String destination = to.identifier().getText() + "." + to.path().getText();
                    String amount = value(transfer.value()).asText();
                    line(javaCase, 2, "assertNotNull(moves);");
                    line(javaCase, 2, "assertTrue(" + owner + ".moved(moves, " + quote(source) + ", " + quote(fromKey) + ", "
                            + quote(destination) + ", " + quote(toKey) + ", new BigDecimal(" + quote(amount) + ")), "
                            + quote("expect transfer " + source + "[" + fromKey + "] -> " + destination + "[" + toKey + "] : "
                            + amount + "; planned: ") + " + moves);");
                }
                case JournalContext expected when !listPlan && service.isDeclaredQuantumService() ->
                    line(javaCase, 2, "assertEquals(" + Long.parseLong(expected.NUMBER().getText()) + "L, move == null ? 0L : 1L);");
                case JournalContext expected when listPlan -> line(javaCase, 2, "assertEquals("
                        + Long.parseLong(expected.NUMBER().getText()) + "L, moves == null || moves.isEmpty() ? 0L : 1L);");
                case TransferContext transfer when service.isDeclaredQuantumService() -> {
                    var from = transfer.reference(0);
                    var to = transfer.reference(1);
                    if (from.key() == null || to.key() == null || !value(transfer.value()).isNumber())
                        throw limitation(transfer, "nonliteral unit transfer");
                    line(javaCase, 2, "assertNotNull(move);");
                    line(javaCase, 2, "assertEquals(" + quote(from.identifier().getText() + "." + from.path().getText()) + ", move.from());");
                    emitMoveKey(javaCase, technicalKeys, from, "fromKey");
                    line(javaCase, 2, "assertEquals(" + quote(to.identifier().getText() + "." + to.path().getText()) + ", move.to());");
                    emitMoveKey(javaCase, technicalKeys, to, "toKey");
                    line(javaCase, 2, "assertEquals(0, new BigDecimal(" + quote(value(transfer.value()).asText())
                            + ").compareTo(move.amount()));");
                }
                case CompareContext comparison when comparison.reference().key() != null -> compare(javaCase, comparison, false);
                case CompareContext comparison -> {
                    var reference = comparison.reference();
                    int index = unitParticipant(parameters, reference.identifier().getText(), reference);
                    unitComparisons = true;
                    String actual = "unitValue(" + args.get(index) + ", "
                            + quote("/" + pointer(reference.path().getText())) + ")";
                    // A balance the update moves reads as after the update, as on native: the given value plus its movement.
                    String path = reference.path().getText();
                    var position = UnitPosition.find(positions, parameters.get(index), path);
                    if (position != null) {
                        String fieldPrefix = path.substring(0, path.lastIndexOf('.') + 1);
                        String keys = position.keys().stream().map(key -> "unitValue(" + args.get(index) + ", "
                                + quote("/" + pointer(fieldPrefix + key)) + ").asText()").collect(Collectors.joining(", "));
                        String rowKey = position.keys().size() == 1 ? keys
                                : project.basePackage() + ".SppScalarSettlement.compositeKey(" + keys + ")";
                        String moves = listPlan ? "moves" : "move == null ? null : java.util.List.of(move)";
                        actual = "unitAfter(" + actual + ", " + owner + ".net(" + moves + ", "
                                + quote(position.attribute()) + ", " + rowKey + "))";
                        unitAfter = true;
                    }
                    emitComparison(javaCase, comparison, actual);
                }
                default -> throw limitation(step, "unit test statement " + step.getStart().getText());
            }
        }
        line(javaCase, 1, "}");
        java.append('\n').append(javaCase);
    }

    /**
     * The key assertion of one leg of a unit transfer. A leg of a keyed participant names its test key: it is checked
     * against the key the participant really has in the test; a test key no participant has fails when the test runs.
     */
    private void emitMoveKey(StringBuilder java, UnitTestKeys keys, ReferenceContext side, String accessor) throws IOException {
        String written = key(side.key()).asText();
        var leg = keys.leg(side.identifier().getText(), written);
        if (leg == null) line(java, 2, "assertEquals(" + quote(written) + ", move." + accessor + "());");
        else if (leg.missing() != null) line(java, 2, "fail(" + quote(leg.missing()) + ");");
        else line(java, 2, "assertEquals(" + quote(leg.real()) + ", move." + accessor + "(), " + quote(leg.display()) + ");");
    }

    /**
     * The key a leg of a unit plan names, as {@link #emitMoveKey}: a test key resolves to the key the participant really
     * has; a test key no participant has emits the failure and yields null.
     */
    private String planKey(StringBuilder java, UnitTestKeys keys, ReferenceContext side) throws IOException {
        String written = key(side.key()).asText();
        var leg = keys.leg(side.identifier().getText(), written);
        if (leg == null) return written;
        if (leg.missing() == null) return leg.real();
        line(java, 2, "fail(" + quote(leg.missing()) + ");");
        return null;
    }

    private void emitJournalCount(StringBuilder java, JournalContext expected) {
        String count = project.hasTransfers() ? "db.queryForObject("
                + quote("SELECT COUNT(*) FROM " + SpringProjectEmitter.JOURNAL + " WHERE \"ID\" > ?")
                + ", Long.class, journalStart)" : "0L";
        line(java, 2, "assertEquals(" + Long.parseLong(expected.NUMBER().getText()) + "L, " + count + ");");
    }

    private void emitTransferAssertion(StringBuilder java, TransferContext transfer) throws IOException, CompilationException {
        var source = transfer.reference(0);
        var destination = transfer.reference(1);
        var amount = value(transfer.value());
        if (!project.hasTransfers() || source.key() == null || destination.key() == null || !amount.isNumber())
            throw limitation(transfer, "nonliteral transfer assertion or an application without transfers");
        String sql = "SELECT \"AMOUNT\" FROM " + SpringProjectEmitter.JOURNAL + " WHERE \"ID\" > ?"
                + " AND UPPER(\"SOURCE_ATTRIBUTE\") = UPPER(?) AND \"SOURCE_KEY\" = ?"
                + " AND UPPER(\"DESTINATION_ATTRIBUTE\") = UPPER(?) AND \"DESTINATION_KEY\" = ?";
        line(java, 2, "assertTrue(db.queryForList(" + quote(sql) + ", String.class, journalStart,");
        line(java, 3, quote(source.identifier().getText() + "." + source.path().getText()) + ", " + quote(key(source.key()).asText()) + ",");
        line(java, 3, quote(destination.identifier().getText() + "." + destination.path().getText()) + ", "
                + quote(key(destination.key()).asText()) + ")");
        line(java, 3, ".stream().map(BigDecimal::new).anyMatch(amount -> amount.compareTo(new BigDecimal("
                + quote(amount.asText()) + ")) == 0));");
    }

    private boolean emitRequest(StringBuilder java, Entry entry, String locale, RequestContext request,
                                boolean previousProjected, Map<JsonNode, String> replyValues)
            throws IOException, CompilationException {
        var emitter = entry.target();
        String name = entry.name();
        // The test-only endpoint binds the scenario's participants directly.
        var operation = emitter.isWebScenario(name) ? emitter.webOperation(name) : null;
        var participants = object(request.object(), replyValues);
        String previousRoot = previousProjected ? "" : "/participants";
        String method = "POST";
        String path = emitter.webPath(name, operation);
        var body = participants;
        var query = new LinkedHashMap<String, String>();
        var pathValues = new ArrayList<String>();
        if (operation != null) {
            method = Objects.toString(operation.method(), "PUT");
            body = json.createObjectNode();
            var pathParameters = new LinkedHashMap<String, String>();
            for (var input : operation.request()) {
                var binding = emitter.webBinding(name, input.participant(), input.field());
                var value = participants.path(binding.participant().getParticipantWireName()).path(binding.field().getName());
                if (value.isMissingNode() || value.isNull()) continue;
                switch (input.kind()) {
                    case "path" -> pathParameters.put(input.name(), requestParameter(value, replyValues, previousRoot));
                    case "query" -> query.put(input.name(), requestParameter(value, replyValues, previousRoot));
                    case "body" -> {
                        int dot = input.name().lastIndexOf('.');
                        var parent = dot < 0 ? body : body.withObject(SpringDomainEmitter.jsonPointer(input.name().substring(0, dot)));
                        parent.set(input.name().substring(dot + 1), value);
                    }
                    case "generate" -> { }
                    default -> throw limitation(request, "REST request source " + input.kind());
                }
            }
            var placeholders = Pattern.compile("\\{([^}]+)}").matcher(path);
            while (placeholders.find()) {
                String value = pathParameters.get(placeholders.group(1));
                if (value == null) throw limitation(request, "missing REST path value " + placeholders.group(1));
                pathValues.add(", " + value);
            }
        }
        boolean computed = !replyValues.isEmpty();
        line(java, 2, "{");
        String payload = quote(body.toString());
        if (computed) {
            line(java, 3, "JsonNode payload = expected(" + payload + ");");
            emitReplyValues(java, body, "", replyValues, previousRoot);
            payload = "payload.toString()";
        }
        line(java, 3, "response = http.perform(request(HttpMethod." + method + ", " + quote(path) + String.join("", pathValues) + ")");
        for (var parameter : query.entrySet())
            line(java, 4, ".queryParam(" + quote(parameter.getKey()) + ", " + parameter.getValue() + ")");
        line(java, 4, ".contentType(\"application/json\").header(\"Accept-Language\", " + quote(locale) + ")");
        line(java, 4, ".content(" + payload + ")).andReturn();");
        if (project.proceeding) line(java, 3, "hooks.forEach(hook -> hook.awaitProceed());");
        line(java, 2, "}");
        return operation != null;
    }

    private static String requestParameter(JsonNode value, Map<JsonNode, String> replyValues, String previousRoot) {
        String path = replyValues.get(value);
        return path == null ? quote(value.asText()) : "replyValue(response, "
                + quote(previousRoot + path) + ").asText()";
    }

    private static void emitReplyValues(StringBuilder java, JsonNode value, String target,
                                        Map<JsonNode, String> replyValues, String previousRoot) {
        String origin = replyValues.get(value);
        if (origin != null) {
            line(java, 3, "replaceValue(payload, " + quote(target) + ", replyValue(response, "
                    + quote(previousRoot + origin) + "));");
            return;
        }
        value.properties().forEach(field -> emitReplyValues(java, field.getValue(),
                target + "/" + field.getKey().replace("~", "~0").replace("/", "~1"), replyValues, previousRoot));
        if (value.isArray()) {
            for (int index = 0; index < value.size(); index++)
                emitReplyValues(java, value.get(index), target + "/" + index, replyValues, previousRoot);
        }
    }

    private void flatten(List<StatementContext> statements, List<StatementContext> steps, Set<String> active)
            throws CompilationException {
        for (var statement : statements) {
            if (statement instanceof UseContext use) {
                String name = use.ID().getText();
                var fixture = fixtures.get(name);
                if (fixture == null || !active.add(name)) throw limitation(use, "invalid fixture " + name);
                flatten(fixture.statement(), steps, active);
                active.remove(name);
            } else {
                steps.add(statement);
            }
        }
    }

    private Entry scenario(QualifiedContext reference) throws CompilationException {
        String[] parts = reference.getText().split("\\.", 2);
        String owner = parts.length == 1 ? domain.getName() : parts[0];
        String name = parts[parts.length - 1];
        var target = project.providerDomain(owner);
        if (target == null || target != emitter && !project.sharesApplication(domain.getName(), owner))
            throw limitation(reference, "scenario outside the test application " + reference.getText());
        var entry = new Entry(target, owner, name);
        if (!target.isWebScenario(name)) {
            if (target.namedScenario(name) == null)
                throw limitation(reference, "unknown test scenario " + name);
            privateScenarios.add(entry);
        }
        return entry;
    }

    private String localName(QualifiedContext reference) {
        String name = reference.getText();
        String prefix = domain.getName() + ".";
        return name.startsWith(prefix) ? name.substring(prefix.length()) : name;
    }

    private void seed(StringBuilder java, GivenContext given) throws IOException, CompilationException {
        if (given.array() != null) throw limitation(given, "Functional given takes one object per key");
        var table = table(given.identifier().getText(), given);
        var facts = object(given.object());
        var keys = given.key() == null ? List.<JsonNode>of() : keyParts(table, given.key(), given);
        var fields = new LinkedHashMap<String, JsonNode>();
        flattenSeed("", facts, fields, SpringDomainEmitter.fixtureSnapshots(table).keySet());
        var names = new ArrayList<String>();
        var args = new ArrayList<String>();
        for (int index = 0; index < table.keys().size(); index++) {
            var column = table.keys().get(index);
            var supplied = fields.remove(column.property());
            var key = keys.isEmpty() ? supplied : keys.get(index);
            if (key == null || key.isNull())
                throw limitation(given, "missing fixture key " + column.property());
            if (supplied != null && !bindKey(column, supplied, given).equals(bindKey(column, key, given)))
                throw limitation(given, "fixture key mismatch for " + column.property());
            names.add(column.name());
            args.add(bindKey(column, key, given));
        }
        // A later given replaces the whole fixture row, including facts omitted in the new image.
        String where = names.stream().map(name -> name + " = ?").collect(Collectors.joining(" AND "));
        line(java, 2, "db.update(" + quote("DELETE FROM " + table.name() + " WHERE " + where)
                + ", " + String.join(", ", args) + ");");
        resetReadCache(java);
        var snapshots = SpringDomainEmitter.fixtureSnapshots(table);
        for (var field : fields.entrySet()) {
            String snapshot = snapshots.get(field.getKey());
            if (snapshot != null) {
                names.add(snapshot);
                args.add(quote(field.getValue().toString()));
            } else {
                var column = table.column(field.getKey());
                if (column == null) throw limitation(given, "seed field " + field.getKey());
                names.add(column.name());
                String argument = bind(column, field.getValue(), given);
                if (SpringDomainEmitter.encodesJdbcText(table, column))
                    argument = project.basePackage() + ".SppJdbcText.encode(" + argument + ")";
                args.add(argument);
            }
        }
        String sql = "INSERT INTO " + table.name() + " (" + String.join(", ", names) + ") VALUES ("
                + names.stream().map(n -> "?").collect(Collectors.joining(", ")) + ")";
        line(java, 2, "db.update(" + quote(sql) + ", " + String.join(", ", args) + ");");
        resetReadCache(java);
    }

    /** The test changed the database by hand, so the shared read cache (readCache: caffeine) must not keep older rows. */
    private void resetReadCache(StringBuilder java) {
        if (project.usesReadCache()) line(java, 2, project.basePackage() + ".SppReadCache.reset();");
    }

    private static void flattenSeed(String root, JsonNode object, Map<String, JsonNode> fields, Set<String> snapshots) {
        for (var field : object.properties()) {
            String path = root.isEmpty() ? field.getKey() : root + "." + field.getKey();
            if (field.getValue().isObject() && !snapshots.contains(path))
                flattenSeed(path, field.getValue(), fields, snapshots);
            else fields.put(path, field.getValue());
        }
    }

    private void compare(StringBuilder java, CompareContext compare, boolean projected) throws IOException, CompilationException {
        var reference = compare.reference();
        String subject = reference.identifier().getText();
        String path = reference.path().getText();
        String actual;
        if ("reply".equals(subject) && reference.key() == null) {
            actual = "replyValue(response, " + quote((projected ? "/" : "/participants/") + pointer(path)) + ")";
        } else if (reference.key() != null) {
            var table = table(subject, compare);
            var column = table.column(path);
            if (column == null) throw limitation(compare, "nested or unknown database field " + path);
            var keys = keyParts(table, reference.key(), compare);
            var args = new ArrayList<String>();
            for (int index = 0; index < table.keys().size(); index++)
                args.add(bindKey(table.keys().get(index), keys.get(index), compare));
            String where = table.keys().stream().map(key -> key.name() + " = ?").collect(Collectors.joining(" AND "));
            String sql = "SELECT " + column.name() + " FROM " + table.name() + " WHERE " + where;
            boolean encoded = SpringDomainEmitter.encodesJdbcText(table, column);
            String row = "db.queryForObject(" + quote(sql) + ", " + (encoded ? "String" : "Object") + ".class, "
                    + String.join(", ", args) + ")";
            if (encoded) row = project.basePackage() + ".SppJdbcText.decode(" + row + ")";
            if (instant(column))
                // a DateTime column reads at its offset and compares as the canonical UTC text
                row = "java.util.Optional.ofNullable(db.queryForObject(" + quote(sql) + ", java.time.OffsetDateTime.class, "
                        + String.join(", ", args) + ")).map(java.time.OffsetDateTime::toInstant).map("
                        + project.basePackage() + ".SppDateTimes::text).orElse(null)";
            actual = "json.valueToTree(" + row + ")";
        } else {
            throw limitation(compare, "test comparison scope " + subject);
        }
        emitComparison(java, compare, actual);
    }

    private static boolean instant(SpringDomainEmitter.Column column) {
        return column.field().getArrayDimension() == 0 && "DateTime".equals(column.field().getType().getName());
    }

    private static String pointer(String path) {
        return path.replace(".", "/").replace("[", "/").replace("]", "");
    }

    private void emitComparison(StringBuilder java, CompareContext compare, String actual) throws IOException, CompilationException {
        line(java, 2, "compare(" + actual + ", " + quote(compare.OP().getText()) + ", expected("
                + quote(value(compare.value()).toString()) + "));");
    }

    private SpringDomainEmitter.Table table(String name, ParserRuleContext location) throws CompilationException {
        var table = tables.get(name);
        if (table == null) table = project.fixtureTable(name);
        if (table == null || table.keys().isEmpty()) throw limitation(location, "fixture table without a key " + name);
        return table;
    }

    private List<JsonNode> keyParts(SpringDomainEmitter.Table table, KeyContext source, ParserRuleContext location)
            throws IOException, CompilationException {
        var key = key(source);
        if (table.keys().size() == 1) return List.of(key);
        var parts = CompositeObjectId.decode(key.asText(), table.keys().size());
        if (parts.isEmpty()) throw limitation(location, "fixture key without " + table.keys().size() + " composite parts");
        return parts.stream().<JsonNode>map(json.getNodeFactory()::textNode).toList();
    }

    private String bindKey(SpringDomainEmitter.Column column, JsonNode key, ParserRuleContext location)
            throws CompilationException {
        if (com.servpp.lang.models.app.NumericBinding.isNumeric(column.field().getType().getName())) {
            try {
                return "new BigDecimal(" + quote(new BigDecimal(key.asText()).stripTrailingZeros().toPlainString()) + ")";
            } catch (NumberFormatException invalid) {
                throw limitation(location, "invalid numeric fixture key " + column.property());
            }
        }
        return bind(column, key, location);
    }

    private String bind(SpringDomainEmitter.Column column, JsonNode node, ParserRuleContext location) throws CompilationException {
        if (node.isNull()) return "null";
        if (node.isTextual() && column.type().equals("DATE"))
            return "java.time.LocalDate.parse(" + quote(node.asText()) + ")";
        if (node.isTextual() && instant(column))
            return "java.time.OffsetDateTime.ofInstant(" + project.basePackage() + ".SppDateTimes.parse(" + quote(node.asText())
                    + "), java.time.ZoneOffset.UTC)";
        if (node.isTextual()) return quote(node.asText());
        if (node.isNumber()) return "new BigDecimal(" + quote(node.asText()) + ")";
        if (node.isBoolean()) return node.asText();
        throw limitation(location, "non-scalar JDBC seed or key value");
    }

    private JsonNode key(KeyContext key) throws IOException {
        if (key.STRING() != null) return json.readTree(key.STRING().getText());
        if (key.NUMBER() != null) return json.getNodeFactory().numberNode(new BigDecimal(key.NUMBER().getText()));
        return json.getNodeFactory().textNode(key.getText());
    }

    private com.fasterxml.jackson.databind.node.ObjectNode object(ObjectContext object) throws IOException, CompilationException {
        return object(object, null);
    }

    private com.fasterxml.jackson.databind.node.ObjectNode object(ObjectContext object, Map<JsonNode, String> replyValues)
            throws IOException, CompilationException {
        var node = json.createObjectNode();
        for (var field : object.field()) {
            String name = field.STRING() == null ? field.identifier().getText() : readString(field.STRING().getText());
            node.set(name, value(field.value(), replyValues));
        }
        return node;
    }

    private JsonNode value(ValueContext value) throws IOException, CompilationException {
        return value(value, null);
    }

    private JsonNode value(ValueContext value, Map<JsonNode, String> replyValues) throws IOException, CompilationException {
        if (value.replyValue() != null) {
            if (value.replyValue().alias != null) throw limitation(value, "named replies");
            if (replyValues == null) throw limitation(value, "reply-dependent values outside a test request");
            var placeholder = new com.fasterxml.jackson.databind.node.TextNode("");
            String path = value.replyValue().path().getText().replace(".", "/").replace("[", "/").replace("]", "");
            replyValues.put(placeholder, "/" + path);
            return placeholder;
        }
        if (value.object() != null) return object(value.object(), replyValues);
        if (value.array() != null) {
            var values = json.createArrayNode();
            for (var item : value.array().value()) values.add(value(item, replyValues));
            return values;
        }
        if (value.identifier() != null)
            return caseValues.getOrDefault(value.getText(), json.getNodeFactory().textNode(value.getText()));
        if (value.NUMBER() != null) return json.getNodeFactory().numberNode(new BigDecimal(value.getText()));
        return json.readTree(value.getText());
    }

    private String readString(String value) throws IOException {
        return json.readValue(value, String.class);
    }

    private static String quote(String value) {
        return EnumValue.javaLiteral(value);
    }

    private CompilationException limitation(ParserRuleContext location, String construct) {
        return unsupported(construct + " at " + file + ":" + location.getStart().getLine());
    }

    /**
     * The test keys of the quantum participants of a unit test, shared by the Spring and TypeScript test emitters. The
     * rule is the native runner's ({@code SppTestRun.assignPlatformKeys}, {@link SppTestPlatformKeys}): a participant
     * whose APP table has exactly one technical (platform) primary key gets {@code T1, T2, ...} in the order of the
     * service signature (a number for a numeric column, the bare number when the column is too short), one sequence per
     * test. A target keys such a participant by its performer identity, so a transfer leg that names the test key is
     * checked against the identity the participant really has in the test: the identity the test gives, else the test
     * key written into the identity field (left unset, as on native, when the test or the service reads that field).
     */
    static final class UnitTestKeys {
        static final String RULE = "unit test technical key";

        /** A participant the runner keys: its signature parameter, business type and test key. */
        record Keyed(SppLocalVar parameter, String type, String key) { }

        /** A keyed participant on one target: the identity field, whether the test key is written into it, the real key. */
        record Mapped(Keyed keyed, String identity, boolean injected, String real) { }

        /** The target side of the rule: the production key field of a keyed participant and the value a test gives it. */
        interface Target {
            /** The single identity field the target keys the participant by, or null when it has none. */
            String identity(Keyed keyed);

            /** The text value the test gives the field of the participant, or null when the test leaves it out. */
            String given(Keyed keyed, String field);
        }

        private final List<Keyed> keyed;
        private final Map<String, Mapped> mapped = new LinkedHashMap<>();

        private UnitTestKeys(List<Keyed> keyed) {
            this.keyed = keyed;
        }

        /**
         * The native runner keys participants only when the generated service implements
         * {@code QuantumServiceMetadataProvider} ({@code SppTestRun.run}); the native emitter adds that interface exactly
         * under this condition ({@code QuantumEmit.getQuantumServiceMetadataInterface}).
         */
        static boolean keysParticipants(SppService service) {
            return service.quantumParticipantGraph || !service.getQuantumServiceAttributes().isEmpty();
        }

        /** The test keys of a unit test of the service, in signature order; collection participants get none. */
        static UnitTestKeys allocate(SppDomain domain, SppService service) {
            var result = new ArrayList<Keyed>();
            if (!keysParticipants(service)) return new UnitTestKeys(result);
            var keys = new SppTestPlatformKeys();
            for (var parameter : service.getServiceBody().getSppLocalVarList()) {
                if (parameter.getArrayDimension() != 0 || parameter.isParticipantCollection()
                        || !(parameter.getType() instanceof SppClass type) || type.getType() == null) continue;
                var columns = platformKeyColumns(domain, type.getName());
                if (columns.size() != 1) continue;
                String key = keys.next(columns.getFirst());
                if (key == null)
                    throw new IllegalArgumentException(RULE + ": the platform key column " + columns.getFirst().column()
                            + " of " + type.getName() + " is too short for a test key");
                result.add(new Keyed(parameter, type.getName(), key));
            }
            return new UnitTestKeys(result);
        }

        /**
         * The platform key columns the generated native table of the business type reports
         * ({@code TableOps.platformKeyColumns}): the APP-only primary key columns (as {@code IScopeHandler.platformPrimaryKeys})
         * of a table without object-backed primary keys ({@code RepositoryTableGenerator}: only a single primary key is a
         * platform key). A text column holds as many characters as its declared length, else the generator's default
         * varchar length; any other column holds numbers.
         */
        static List<TableOps.PlatformKey> platformKeyColumns(SppDomain domain, String type) {
            var table = appTable(domain, type);
            if (table == null || !table.getPrimaryKeys().isEmpty()) return List.of();
            var columns = table.getAppColumns().stream()
                    .filter(column -> column.isPrimaryKey() && !column.isObjectBacked())
                    .filter(column -> column.getName() != null && !column.getName().isBlank()).toList();
            if (columns.size() != 1) return List.of();
            var column = columns.getFirst();
            boolean text = column.getType() != null && "String".equals(column.getType().getName());
            int length = !text ? Integer.MAX_VALUE
                    : column.getPrecision() > 0 ? column.getPrecision() : new com.servpp.generator.db.DbTableConfig().getVarchar_precision();
            return List.of(new TableOps.PlatformKey(column.getName(), !text, length));
        }

        /** The APP table of a business type: of the domain itself, else of another domain of the application. */
        private static com.servpp.lang.models.app.AppTable appTable(SppDomain domain, String type) {
            var own = appTable(domain.getRuleBlock().getAppTables(), type);
            if (own != null || domain.getProject() == null) return own;
            for (var other : domain.getProject().getSppDomainMap().values()) {
                if (other == domain) continue;
                var table = appTable(other.getRuleBlock().getAppTables(), type);
                if (table != null) return table;
            }
            return null;
        }

        private static com.servpp.lang.models.app.AppTable appTable(List<com.servpp.lang.models.app.AppTables> groups, String type) {
            if (groups == null) return null;
            for (var group : groups)
                for (var table : group.getAppTableList())
                    if (table.getEntity() != null && type.equals(table.getEntity().getName())) return table;
            return null;
        }

        boolean isEmpty() {
            return keyed.isEmpty();
        }

        /** Whether the runner keys a participant of the business type in this test. */
        boolean keyedType(String type) {
            return keyed.stream().anyMatch(participant -> participant.type().equals(type));
        }

        /**
         * Maps the keyed participants of the business types the transfer legs of the test name. A participant the test
         * gives an identity keeps it; otherwise the test key is written into its identity field, unless the test or the
         * service reads that field (native leaves it unset, so the target does too). Two participants of one type cannot
         * meet here (SPP_DUPLICATE_PARTICIPANT_TYPE), so two keyed participants never share a key on the target either.
         */
        void map(SppService service, List<StatementContext> steps, Target target, String test) {
            mapped.clear();
            if (keyed.isEmpty()) return;
            var legTypes = new HashSet<String>();
            var reads = new ArrayList<ReferenceContext>();
            for (var step : steps) {
                if (step instanceof TransferContext transfer)
                    for (var leg : transfer.reference()) legTypes.add(leg.identifier().getText());
                if (step instanceof CompareContext compare && compare.reference().key() == null) reads.add(compare.reference());
            }
            Set<String> serviceReads = null;
            for (var participant : keyed) {
                if (!legTypes.contains(participant.type())) continue;
                String identity = target.identity(participant);
                if (identity == null)
                    throw new IllegalArgumentException(RULE + ": test " + test + " names " + participant.type()
                            + " by its test key " + participant.key() + ", but this target keys " + participant.type()
                            + " by no single identity field");
                String given = target.given(participant, identity);
                if (given != null) {
                    mapped.put(participant.parameter().getName(), new Mapped(participant, identity, false, given));
                    continue;
                }
                if (serviceReads == null) serviceReads = references(service);
                String path = participant.parameter().getName() + "." + identity;
                boolean read = serviceReads.stream().anyMatch(value -> value.equals(path) || value.startsWith(path + "."))
                        || reads.stream().anyMatch(reference -> names(participant.parameter(), reference.identifier().getText())
                                && reference.path().identifier(0).getText().equals(identity));
                mapped.put(participant.parameter().getName(), new Mapped(participant, identity, !read, read ? "" : participant.key()));
            }
        }

        /** The participant mapping of a keyed participant, or null. */
        Mapped mapped(SppLocalVar parameter) {
            return mapped.get(parameter.getName());
        }

        /** How a transfer leg names its participant: untouched (null), or the real key / the reason it names none. */
        record Leg(String real, String missing, String display) { }

        Leg leg(String type, String written) {
            var candidates = mapped.values().stream().filter(entry -> entry.keyed().type().equals(type)).toList();
            if (candidates.isEmpty()) return null;
            for (var candidate : candidates)
                if (candidate.keyed().key().equals(written))
                    return new Leg(candidate.real(), null, type + " " + written + (candidate.real().equals(written) ? ""
                            : " (row key \"" + candidate.real() + "\")"));
            String assigned = candidates.stream().map(entry -> entry.keyed().key()).collect(Collectors.joining(", "));
            return new Leg(null, RULE + ": no " + type + " participant has the test key " + written + "; the runner keys "
                    + type + " as " + assigned, null);
        }

        private static boolean names(SppLocalVar parameter, String name) {
            return parameter.getName().equalsIgnoreCase(name)
                    || parameter.getParticipantWireName() != null && parameter.getParticipantWireName().equalsIgnoreCase(name);
        }

        /** The participant paths the resolved statements of the service read or write. */
        private static Set<String> references(SppService service) {
            var values = new HashSet<String>();
            collect(service.getDeclaredJavaStatements(), values, Collections.newSetFromMap(new IdentityHashMap<>()));
            return values;
        }

        private static void collect(Object node, Set<String> values, Set<Object> seen) {
            if (node == null || !seen.add(node)) return;
            if (node instanceof com.servpp.lang.models.app.expr.Reference reference && reference.getValue() != null)
                values.add(reference.getValue());
            if (node instanceof Collection<?> items) {
                for (var item : items) collect(item, values, seen);
                return;
            }
            if (node instanceof Map<?, ?> entries) {
                for (var item : entries.values()) collect(item, values, seen);
                return;
            }
            if (node.getClass().isArray() && !node.getClass().getComponentType().isPrimitive()) {
                for (var item : (Object[]) node) collect(item, values, seen);
                return;
            }
            if (!node.getClass().getPackageName().equals("com.servpp.lang.models.app.expr")) return;
            for (Class<?> type = node.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
                for (var field : type.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                    try {
                        field.setAccessible(true);
                        collect(field.get(node), values, seen);
                    } catch (ReflectiveOperationException | RuntimeException unreadable) {
                        // A field the walk cannot open holds no participant path of the S++ statements.
                    }
                }
            }
        }
    }
}
