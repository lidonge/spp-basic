package com.servpp.lang.test;

import com.servpp.lang.antlr.SppTestLexer;
import com.servpp.lang.antlr.SppTestParser;
import com.servpp.lang.antlr.SppTestParser.*;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/** Compiles a .spptest file into a JUnit Jupiter class. */
public final class SppTestCompiler {
    public static final String PACKAGE = "com.servpp.spptest.generated";

    public record GeneratedTest(String className, String javaSource) { }

    private final String file;
    private final Map<String, FixtureContext> fixtures = new LinkedHashMap<>();
    private final StringBuilder java = new StringBuilder();
    private final HashSet<String> replyNames = new HashSet<>();
    private String domain;
    private String application;
    private String datasource;

    private SppTestCompiler(String file) {
        this.file = file;
    }

    public static GeneratedTest compile(String file, String source) {
        return new SppTestCompiler(file).generate(parse(file, source));
    }

    /** Parse one suite for a test backend. */
    public static SuiteContext parse(String file, String source) {
        var errorListener = new BaseErrorListener() {
            @Override public void syntaxError(Recognizer<?, ?> recognizer, Object symbol, int line, int column,
                                              String message, RecognitionException cause) {
                throw new IllegalArgumentException(file + ":" + line + ":" + (column + 1) + ": " + message);
            }
        };
        var lexer = new SppTestLexer(CharStreams.fromString(source));
        lexer.removeErrorListeners();
        lexer.addErrorListener(errorListener);
        var parser = new SppTestParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners();
        parser.addErrorListener(errorListener);
        return parser.suite();
    }

    private GeneratedTest generate(SuiteContext suite) {
        domain = quote(suite.ID(0).getText());
        application = suite.ID().size() > 1 ? quote(suite.ID(1).getText()) : "null";
        datasource = suite.STRING() == null ? "null" : literal(suite.STRING().getText());
        for (var fixture : suite.fixture()) {
            if (fixtures.putIfAbsent(fixture.ID().getText(), fixture) != null)
                throw error(fixture, "Duplicate fixture " + fixture.ID().getText());
        }
        if (suite.test().isEmpty()) throw error(suite, "Expected at least one test");
        String className = "SppTest_" + digest(file) + "Test";
        java.append("package ").append(PACKAGE).append(";\n")
                .append("import org.junit.jupiter.api.*;\n")
                .append("import com.servpp.service.test.*;\n")
                .append("import static com.servpp.service.test.SppTestRun.*;\n")
                .append("@org.junit.jupiter.api.parallel.Isolated\n")
                .append("public class ").append(className).append(" {\n");
        int method = 0;
        for (var test : suite.test()) generateTest(test, ++method);
        java.append("}\n");
        return new GeneratedTest(className, java.toString());
    }

    private void generateTest(TestContext test, int method) {
        boolean unit = test.getStart().getText().equals("unit");
        String kind = quote(unit ? "unit" : "functional");
        String name = literal(test.STRING().getText());
        String service = quote(test.qualified().getText());
        var statements = new ArrayList<StatementContext>();
        for (var statement : test.statement()) expand(statement, statements, new HashSet<>());
        validate(test, unit, statements);

        CasesContext cases = test.cases();
        if (cases == null) {
            startMethod(method, 0, kind, name, name);
            body(test, unit, name, name, 0, service, statements, Map.of());
            return;
        }
        var columns = cases.ID().stream().map(node -> node.getText()).toList();
        if (new HashSet<>(columns).size() != columns.size()) throw error(cases, "Duplicate case column");
        int index = 0;
        for (var row : cases.row()) {
            if (columns.size() != row.value().size()) throw error(row, "Expected " + columns.size() + " case values");
            var parameters = new LinkedHashMap<String, String>();
            for (int column = 0; column < columns.size(); column++)
                parameters.put(columns.get(column), value(row.value(column), Map.of()));
            ++index;
            String display = name + " + " + quote(" [case " + index + ", line " + row.getStart().getLine() + "]");
            startMethod(method, index, kind, name, display);
            body(test, true, display, name, index, service, statements, parameters);
        }
    }

    private void startMethod(int method, int row, String kind, String name, String display) {
        // Annotation values are Java constant expressions even for case display names.
        java.append("    @Test @Tag(").append(kind).append(") @DisplayName(").append(display).append(")\n")
                .append("    void test").append(method).append('_').append(row).append("() {\n")
                .append("        Assumptions.assumeTrue(SppTestFilter.selected(").append(kind).append(", ")
                .append(quote(file)).append(", ").append(name).append("));\n");
    }

    private void body(TestContext test, boolean unit, String display, String name, int row, String service,
                      List<StatementContext> statements, Map<String, String> parameters) {
        java.append("        try (var t = SppTestRun.").append(unit ? "unit" : "functional")
                .append('(').append(quote(file)).append(", ").append(display).append(", ").append(domain)
                .append(", ").append(application).append(", ").append(datasource)
                .append(unit ? ", " + service : "").append(", ").append(test.getStart().getLine()).append(")) {\n");
        if (row > 0) java.append("            t.traceCase(").append(name).append(", ").append(row).append(");\n");
        if (!unit) java.append("            t.scenario(").append(service).append(");\n");
        if (!unit && statements.stream().anyMatch(statement -> statement instanceof RequestContext request
                && request.qualified() != null && request.qualified().identifier().size() > 1
                && !quote(request.qualified().identifier(0).getText()).equals(domain)))
            java.append("            t.journey();\n");
        replyNames.clear();
        for (var statement : statements) {
            java.append("            t.at(").append(statement.getStart().getLine()).append(").")
                    .append(statement(statement, service, parameters)).append(";\n");
        }
        java.append("            t.finish();\n        }\n    }\n");
    }

    private void expand(StatementContext statement, List<StatementContext> statements, HashSet<String> active) {
        if (!(statement instanceof UseContext use)) {
            statements.add(statement);
            return;
        }
        String name = use.ID().getText();
        FixtureContext fixture = fixtures.get(name);
        if (fixture == null) throw error(use, "Unknown fixture " + name);
        if (!active.add(name)) throw error(use, "Recursive fixture " + name);
        for (var nested : fixture.statement()) expand(nested, statements, active);
        active.remove(name);
    }

    private void validate(TestContext test, boolean unit, List<StatementContext> statements) {
        if (!unit && test.cases() != null) throw error(test.cases(), "Cases are available in unit tests");
        boolean request = false;
        boolean expect = false;
        var givenForms = new HashMap<String, Boolean>();
        for (var statement : statements) {
            switch (statement) {
                case LocaleContext ignored -> { }
                case GivenContext given -> {
                    if (unit && (given.key() != null || expect))
                        throw error(given, "Unit tests set participants before expectations using given <participant> { ... }");
                    if (!unit && given.key() == null)
                        throw error(given, "Functional tests seed data using given <entity> <key> { ... }");
                    if (given.array() != null) {
                        if (!unit) throw error(given, "Functional given takes one object per key");
                        for (var element : given.array().value())
                            if (element.object() == null) throw error(element, "A given array holds objects");
                    }
                    if (unit) {
                        String participant = given.identifier().getText().toLowerCase(Locale.ROOT);
                        boolean array = given.array() != null;
                        Boolean previous = givenForms.put(participant, array);
                        // An object given of the same name merges field by field; an array is never merged.
                        if (previous != null && (array || previous))
                            throw error(given, "repeated given " + given.identifier().getText());
                    }
                }
                case RequestContext ignored -> {
                    if (unit) throw error(statement, "Unit tests invoke their atomic service automatically");
                    request = true;
                }
                case FakeContext ignored -> {
                    if (unit) throw error(statement, "Cross-domain fakes are available in functional tests");
                }
                default -> {
                    if (!unit && !request) throw error(statement, "An expectation must follow a scenario request");
                    expect = true;
                }
            }
        }
        if (!expect) throw error(test, "Expected at least one expectation");
    }

    private String statement(StatementContext statement, String service, Map<String, String> parameters) {
        return switch (statement) {
            case LocaleContext locale -> call("locale", literal(locale.STRING().getText()));
            case GivenContext given -> given.array() != null
                    ? call("givenParticipant", quote(given.identifier().getText()), array(given.array(), parameters))
                    : given.key() == null
                    ? call("givenParticipant", quote(given.identifier().getText()), object(given.object(), parameters))
                    : call("given", quote(given.identifier().getText()), key(given.key()), object(given.object(), parameters));
            case FakeContext fake -> {
                if (fake.qualified().identifier().size() != 2)
                    throw error(fake, "Expected fake <domain>.<service>");
                yield call("fake", quote(fake.qualified().getText()), object(fake.object(), parameters));
            }
            case RequestContext request -> {
                String target = request.qualified() == null ? service : quote(request.qualified().getText());
                String payload = object(request.object(), parameters);
                if (request.alias == null) yield call("request", target, payload);
                String alias = request.alias.getText();
                if (!replyNames.add(alias)) throw error(request, "Duplicate reply " + alias);
                yield call("request", target, payload, quote(alias));
            }
            case AcceptedContext ignored -> call("expectAccepted");
            case RejectedContext rejected -> call("expectRejected",
                    rejected.ID() == null ? "null" : quote(rejected.ID().getText()));
            case JournalContext journal -> {
                try {
                    int count = Integer.parseInt(journal.NUMBER().getText());
                    if (count < 0) throw new NumberFormatException();
                    yield call("expectJournalCount", Integer.toString(count));
                } catch (NumberFormatException bad) {
                    throw error(journal, "Expected a non-negative journal count");
                }
            }
            case TransferContext transfer -> call("expectTransfer",
                    reference(transfer.reference(0)), reference(transfer.reference(1)), value(transfer.value(), parameters));
            case CompareContext compare -> call("expectValue", reference(compare.reference()),
                    quote(compare.OP().getText()), value(compare.value(), parameters));
            default -> throw new IllegalStateException("Unexpected test statement " + statement.getText());
        };
    }

    private String reference(ReferenceContext reference) {
        if ("reply".equals(reference.identifier().getText()) && reference.key() != null
                && !replyNames.contains(reference.key().getText()))
            throw error(reference, "Unknown reply " + reference.key().getText());
        return String.join(", ", quote(reference.identifier().getText()), key(reference.key()),
                quote(path(reference.path())));
    }

    private String path(PathContext path) {
        for (var index : path.NUMBER()) {
            try {
                if (Integer.parseInt(index.getText()) < 0) throw new NumberFormatException();
            } catch (NumberFormatException failure) {
                throw error(path, "Expected a non-negative collection index");
            }
        }
        return path.getText().replace('[', '.').replace("]", "");
    }

    private String key(KeyContext key) {
        if (key == null) return "null";
        return key.STRING() == null ? quote(key.getText()) : literal(key.getText());
    }

    private String object(ObjectContext object, Map<String, String> parameters) {
        var fields = new LinkedHashMap<String, String>();
        for (var field : object.field()) {
            String name = field.STRING() == null ? field.identifier().getText() : unquote(field.STRING().getText());
            if (fields.putIfAbsent(name, value(field.value(), parameters)) != null)
                throw error(field, "Duplicate field " + name);
        }
        return "obj(" + fields.entrySet().stream().map(entry -> quote(entry.getKey()) + ", " + entry.getValue())
                .collect(Collectors.joining(", ")) + ")";
    }

    private String value(ValueContext value, Map<String, String> parameters) {
        String text = value.getText();
        if (value.replyValue() != null) {
            var reply = value.replyValue();
            String path = quote(path(reply.path()));
            if (reply.alias == null) return call("t.replyValue", path);
            String alias = reply.alias.getText();
            if (!replyNames.contains(alias)) throw error(reply, "Unknown reply " + alias);
            return call("t.replyValue", quote(alias), path);
        }
        if (value.STRING() != null) return literal(text);
        if (value.NUMBER() != null) {
            try { return "new java.math.BigDecimal(" + quote(new BigDecimal(text).toString()) + ")"; }
            catch (NumberFormatException bad) { throw error(value, "Invalid decimal " + text); }
        }
        if (value.object() != null) return object(value.object(), parameters);
        if (value.array() != null) return array(value.array(), parameters);
        if (value.identifier() != null) return parameters.getOrDefault(text, quote(text));
        return text.equals("null") ? "(Object) null" : text;
    }

    private String array(ArrayContext array, Map<String, String> parameters) {
        return "list(" + array.value().stream().map(item -> value(item, parameters))
                .collect(Collectors.joining(", ")) + ")";
    }

    private IllegalArgumentException error(ParserRuleContext node, String message) {
        return new IllegalArgumentException(file + ":" + node.getStart().getLine() + ":"
                + (node.getStart().getCharPositionInLine() + 1) + ": " + message);
    }

    private static String call(String name, String... arguments) {
        return name + "(" + String.join(", ", arguments) + ")";
    }

    private static String literal(String text) {
        return quote(unquote(text));
    }

    private static String unquote(String text) {
        var decoded = new StringBuilder();
        for (int i = 1; i < text.length() - 1; i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                c = text.charAt(++i);
                if (c == 'u') {
                    c = (char) Integer.parseInt(text.substring(i + 1, i + 5), 16);
                    i += 4;
                } else {
                    c = switch (c) {
                        case 'b' -> '\b';
                        case 'f' -> '\f';
                        case 'n' -> '\n';
                        case 'r' -> '\r';
                        case 't' -> '\t';
                        default -> c;
                    };
                }
            }
            decoded.append(c);
        }
        return decoded.toString();
    }

    private static String quote(String text) {
        var result = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\\', '"' -> result.append('\\').append(c);
                default -> {
                    if (c < 32) result.append("\\%03o".formatted((int) c));
                    else result.append(c);
                }
            }
        }
        return result.append('"').toString();
    }

    private static String digest(String file) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(file.getBytes(StandardCharsets.UTF_8)), 0, 12);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
