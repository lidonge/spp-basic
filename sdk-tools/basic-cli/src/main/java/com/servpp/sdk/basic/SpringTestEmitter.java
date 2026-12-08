package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.servpp.lang.antlr.SppTestParser.*;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.app.expr.EnumValue;
import com.servpp.sdk.CompilationException;
import org.antlr.v4.runtime.ParserRuleContext;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.servpp.sdk.basic.SpringDomainEmitter.line;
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
        if (!suite.ID(0).getText().equals(domain.getName()) || suite.STRING() != null)
            throw limitation(suite, "external test domains or datasources");
        if (suite.ID().size() == 2 && !project.applicationContains(suite.ID(1).getText(), domain.getName()))
            throw limitation(suite, "unknown test application");
        for (var fixture : suite.fixture()) fixtures.put(fixture.ID().getText(), fixture);
        String className = "Scenario" + index + "Test";
        var java = new StringBuilder("package ").append(pkg).append(";\n\n").append("""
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

                @SpringBootTest(properties = "spp.web-startup.enabled=false")
                @AutoConfigureMockMvc
                @DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
                """);
        java.append("class ").append(className).append(" {\n");
        line(java, 1, "@Autowired MockMvc http;");
        line(java, 1, "@Autowired ObjectMapper json;");
        line(java, 1, "@Autowired JdbcTemplate db;");
        int count = 0;
        boolean dynamicRequests = false;
        for (var test : suite.test()) {
            String scenario;
            try {
                if (test.getStart().getText().equals("unit")) throw limitation(test, "unit tests");
                scenario = scenario(test.qualified());
            } catch (CompilationException failure) {
                project.reportUnsupported(file, failure);
                continue;
            }
            java.append('\n');
            line(java, 1, "@Test");
            line(java, 1, "@DisplayName(" + quote(readString(test.STRING().getText())) + ")");
            line(java, 1, "void scenario" + ++count + "() throws Exception {");
            line(java, 2, "org.springframework.test.web.servlet.MvcResult response = null;");
            var steps = new ArrayList<StatementContext>();
            flatten(test.statement(), steps, new HashSet<>());
            boolean journal = steps.stream().anyMatch(step -> step instanceof JournalContext || step instanceof TransferContext);
            if (journal && project.hasTransfers()) line(java, 2, "long journalStart = 0;");
            String locale = "en-US";
            boolean projected = false;
            for (var statement : steps) {
                try {
                    switch (statement) {
                        case LocaleContext next -> locale = readString(next.STRING().getText());
                        case RequestContext request -> {
                            String name = request.qualified() == null ? scenario : scenario(request.qualified());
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
                        case CompareContext compare -> compare(java, compare, projected);
                        case JournalContext expected -> emitJournalCount(java, expected);
                        case TransferContext transfer -> emitTransferAssertion(java, transfer);
                        default -> throw limitation(statement, "test statement " + statement.getStart().getText());
                    }
                } catch (CompilationException failure) {
                    project.reportUnsupported(file + " " + test.STRING().getText(), failure);
                }
            }
            line(java, 1, "}");
        }
        java.append("""

                    private JsonNode body(org.springframework.test.web.servlet.MvcResult result) throws Exception {
                        return json.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                                .readTree(result.getResponse().getContentAsString());
                    }

                    private static void compare(JsonNode actual, String operator, JsonNode expected) {
                        assertFalse(actual.isMissingNode(), "Expected a value at the asserted path");
                        boolean numeric = actual.isNumber() && expected.isNumber();
                        int order = numeric ? actual.decimalValue().compareTo(expected.decimalValue()) : 0;
                        boolean equal = numeric ? order == 0 : actual.equals(expected);
                        boolean match = switch (operator) {
                            case "==" -> equal;
                            case "!=" -> !equal;
                            case "<" -> numeric && order < 0;
                            case ">" -> numeric && order > 0;
                            case "<=" -> numeric && order <= 0;
                            case ">=" -> numeric && order >= 0;
                            default -> throw new IllegalArgumentException(operator);
                        };
                        assertTrue(match, () -> actual + " " + operator + " " + expected);
                    }

                    private JsonNode expected(String value) throws Exception {
                        return json.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                                .readTree(value);
                    }
                """);
        java.append("""

                    private JsonNode replyValue(org.springframework.test.web.servlet.MvcResult response, String path)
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
        if (dynamicRequests) java.append("""

                    private void replaceValue(JsonNode payload, String path, JsonNode value) {
                        var pointer = com.fasterxml.jackson.core.JsonPointer.compile(path);
                        JsonNode parent = payload.at(pointer.head());
                        if (parent instanceof com.fasterxml.jackson.databind.node.ArrayNode array)
                            array.set(pointer.last().getMatchingIndex(), value);
                        else ((com.fasterxml.jackson.databind.node.ObjectNode) parent)
                                .set(pointer.last().getMatchingProperty(), value);
                    }
                """);
        java.append("}\n");
        project.write("src/test/java/" + pkg.replace('.', '/') + "/" + className + ".java", java.toString());
        return count;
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

    private boolean emitRequest(StringBuilder java, String name, String locale, RequestContext request,
                                boolean previousProjected, Map<JsonNode, String> replyValues)
            throws IOException, CompilationException {
        var operation = emitter.webOperation(name);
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

    private String scenario(QualifiedContext reference) throws CompilationException {
        String name = reference.getText();
        String prefix = domain.getName() + ".";
        if (name.startsWith(prefix)) name = name.substring(prefix.length());
        if (!domain.getRuleBlock().getWebServiceNames().contains(name))
            throw limitation(reference, "test scenario without APP web exposure " + name);
        return name;
    }

    private void seed(StringBuilder java, GivenContext given) throws IOException, CompilationException {
        var table = table(given.identifier().getText(), given);
        if (given.key() == null) throw limitation(given, "seed without a key");
        var facts = object(given.object());
        var names = new ArrayList<String>();
        var args = new ArrayList<String>();
        names.add(table.key().name());
        args.add(bind(table.key(), key(given.key()), given));
        for (var field : facts.properties()) {
            var column = table.column(field.getKey());
            if (column == null || column == table.key())
                throw limitation(given, "seed field " + field.getKey());
            names.add(column.name());
            args.add(bind(column, field.getValue(), given));
        }
        String sql = "INSERT INTO " + table.name() + " (" + String.join(", ", names) + ") VALUES ("
                + names.stream().map(n -> "?").collect(Collectors.joining(", ")) + ")";
        line(java, 2, "db.update(" + quote(sql) + ", " + String.join(", ", args) + ");");
    }

    private void compare(StringBuilder java, CompareContext compare, boolean projected) throws IOException, CompilationException {
        var reference = compare.reference();
        String subject = reference.identifier().getText();
        String path = reference.path().getText();
        String actual;
        if ("reply".equals(subject) && reference.key() == null) {
            String pointer = path.replace(".", "/").replace("[", "/").replace("]", "");
            actual = "replyValue(response, " + quote((projected ? "/" : "/participants/") + pointer) + ")";
        } else if (reference.key() != null) {
            var table = table(subject, compare);
            var column = table.column(path);
            if (column == null) throw limitation(compare, "nested or unknown database field " + path);
            String sql = "SELECT " + column.name() + " FROM " + table.name() + " WHERE " + table.key().name() + " = ?";
            actual = "json.valueToTree(db.queryForObject(" + quote(sql) + ", Object.class, "
                    + bind(table.key(), key(reference.key()), compare) + "))";
        } else {
            throw limitation(compare, "test comparison scope " + subject);
        }
        line(java, 2, "compare(" + actual + ", " + quote(compare.OP().getText()) + ", expected("
                + quote(value(compare.value()).toString()) + "));");
    }

    private SpringDomainEmitter.Table table(String name, ParserRuleContext location) throws CompilationException {
        var table = tables.get(name);
        if (table == null || table.keys().size() != 1) throw limitation(location, "fixture table without a single key " + name);
        return table;
    }

    private String bind(SpringDomainEmitter.Column column, JsonNode node, ParserRuleContext location) throws CompilationException {
        if (node.isNull()) return "null";
        if (node.isTextual() && column.type().equals("DATE"))
            return "java.time.LocalDate.parse(" + quote(node.asText()) + ")";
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
        if (value.identifier() != null) return json.getNodeFactory().textNode(value.getText());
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
}
