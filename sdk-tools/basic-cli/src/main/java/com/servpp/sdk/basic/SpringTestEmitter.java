package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.servpp.lang.antlr.SppTestParser.*;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.app.expr.EnumValue;
import com.servpp.lang.test.SppTestCompiler;
import com.servpp.sdk.CompilationException;
import org.antlr.v4.runtime.ParserRuleContext;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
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

    int emit(Path source, int index) throws IOException, CompilationException {
        file = source.getFileName().toString();
        SuiteContext suite;
        try {
            String text = Files.readString(source);
            SppTestCompiler.compile(file, text); // Reuse the native suite's structural validation.
            suite = SppTestCompiler.parse(file, text);
        } catch (IllegalArgumentException invalid) {
            throw new CompilationException("INVALID_SPPTEST", invalid.getMessage());
        }
        if (!suite.ID(0).getText().equals(domain.getName()) || suite.STRING() != null)
            throw limitation(suite, "external test domains or datasources");
        if (suite.ID().size() == 2 && !domain.getRuleBlock().getApplicationDeployments().containsKey(suite.ID(1).getText()))
            throw limitation(suite, "unknown test application");
        for (var fixture : suite.fixture()) fixtures.put(fixture.ID().getText(), fixture);
        String className = "Scenario" + index + "Test";
        var java = new StringBuilder("package ").append(pkg).append(";\n\n").append("""
                import java.math.BigDecimal;
                import com.fasterxml.jackson.databind.JsonNode;
                import com.fasterxml.jackson.databind.ObjectMapper;
                import org.junit.jupiter.api.DisplayName;
                import org.junit.jupiter.api.Test;
                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
                import org.springframework.boot.test.context.SpringBootTest;
                import org.springframework.jdbc.core.JdbcTemplate;
                import org.springframework.test.annotation.DirtiesContext;
                import org.springframework.test.web.servlet.MockMvc;

                import static org.junit.jupiter.api.Assertions.*;
                import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

                @SpringBootTest
                @AutoConfigureMockMvc
                @DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
                """);
        java.append("class ").append(className).append(" {\n");
        line(java, 1, "@Autowired MockMvc http;");
        line(java, 1, "@Autowired ObjectMapper json;");
        line(java, 1, "@Autowired JdbcTemplate db;");
        int count = 0;
        for (var test : suite.test()) {
            if (test.getStart().getText().equals("unit")) throw limitation(test, "unit tests");
            String scenario = scenario(test.qualified());
            java.append('\n');
            line(java, 1, "@Test");
            line(java, 1, "@DisplayName(" + quote(readString(test.STRING().getText())) + ")");
            line(java, 1, "void scenario" + ++count + "() throws Exception {");
            line(java, 2, "org.springframework.test.web.servlet.MvcResult response = null;");
            var steps = new ArrayList<StatementContext>();
            flatten(test.statement(), steps, new HashSet<>());
            String locale = "en-US";
            for (var statement : steps) {
                switch (statement) {
                    case LocaleContext next -> locale = readString(next.STRING().getText());
                    case RequestContext request -> {
                        String name = request.qualified() == null ? scenario : scenario(request.qualified());
                        line(java, 2, "response = http.perform(post(" + quote("/api/" + emitter.route(name)) + ")");
                        line(java, 3, ".contentType(\"application/json\").header(\"Accept-Language\", " + quote(locale) + ")");
                        line(java, 3, ".content(" + quote(object(request.object()).toString()) + ")).andReturn();");
                    }
                    case AcceptedContext ignored -> line(java, 2, "assertEquals(200, response.getResponse().getStatus());");
                    case RejectedContext rejected -> {
                        line(java, 2, "assertEquals(400, response.getResponse().getStatus());");
                        if (rejected.ID() != null)
                            line(java, 2, "assertEquals(" + quote(rejected.ID().getText()) + ", body(response).path(\"error\").asText());");
                    }
                    case GivenContext given -> seed(java, given);
                    case CompareContext compare -> compare(java, compare);
                    default -> throw limitation(statement, "test statement " + statement.getStart().getText());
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
                }
                """);
        project.write("src/test/java/" + pkg.replace('.', '/') + "/" + className + ".java", java.toString());
        return count;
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

    private void compare(StringBuilder java, CompareContext compare) throws IOException, CompilationException {
        var reference = compare.reference();
        String subject = reference.identifier().getText();
        String path = reference.path().getText();
        String actual;
        if ("reply".equals(subject) && reference.key() == null) {
            String pointer = path.replace(".", "/").replace("[", "/").replace("]", "");
            actual = "body(response).at(" + quote("/participants/" + pointer) + ")";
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
        if (table == null) throw limitation(location, "fixture table " + name);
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
        var node = json.createObjectNode();
        for (var field : object.field()) {
            String name = field.STRING() == null ? field.identifier().getText() : readString(field.STRING().getText());
            node.set(name, value(field.value()));
        }
        return node;
    }

    private JsonNode value(ValueContext value) throws IOException, CompilationException {
        if (value.replyValue() != null) throw limitation(value, "reply-dependent test values");
        if (value.object() != null) return object(value.object());
        if (value.array() != null) {
            var values = json.createArrayNode();
            for (var item : value.array().value()) values.add(value(item));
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
