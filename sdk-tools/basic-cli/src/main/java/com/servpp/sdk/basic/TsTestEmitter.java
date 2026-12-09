package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.lang.antlr.SppTestParser.*;
import com.servpp.lang.models.*;
import com.servpp.lang.models.app.InterfaceDeclarations;
import com.servpp.lang.test.SppTestCompiler;
import com.servpp.sdk.CompilationException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

import static com.servpp.sdk.basic.TsNestEmitter.*;

final class TsTestEmitter {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final SppDomain domain;
    private final TsRepository repository;
    private final Map<String, SppScenario> exposed = new HashMap<>();

    TsTestEmitter(SppDomain domain, TsRepository repository, TsScenarios scenarios) {
        this.domain = domain;
        this.repository = repository;
        for (var scenario : scenarios.all())
            if (domain.getRuleBlock().getWebServiceNames().contains(scenario.getFuncName()))
                exposed.put(scenario.getFuncName(), scenario);
    }

    int emit(Path tests, TsNestEmitter project) throws IOException, CompilationException {
        int count = 0;
        try (var files = Files.walk(tests)) {
            int index = 0;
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
                if (!suite.ID(0).getText().equals(domain.getName()) || suite.STRING() != null)
                    throw unsupported("external test domain or datasource in " + name);
                var ts = new StringBuilder("""
                        import { test } from 'vitest';
                        import { databaseCase, type TestCase } from './database-case';
                        import { decimal } from '../src/decimal';
                        import * as model from '../src/model';
                        import * as repository from '../src/repository';

                        """);
                for (var fixture : suite.fixture()) {
                    ts.append("async function fixture_").append(fixture.ID().getText()).append("(t: TestCase) {\n");
                    emitSteps(ts, fixture.statement(), null);
                    ts.append("}\n\n");
                }
                for (var test : suite.test()) {
                    if ("unit".equals(test.getStart().getText()) || test.cases() != null)
                        throw unsupported("unit or parameterized test " + test.STRING().getText());
                    ts.append("test(").append(test.STRING().getText()).append(", async () => {\n")
                            .append("  await databaseCase(async (t) => {\n");
                    var body = new StringBuilder();
                    emitSteps(body, test.statement(), test.qualified());
                    ts.append(body.toString().indent(2)).append("  }, ")
                            .append(repository.hasQuantum()).append(");\n});\n\n");
                    count++;
                }
                project.write("test/suite-" + (++index) + "-" + name.replaceAll("[^A-Za-z0-9_-]", "-") + ".test.ts",
                        ts.toString());
            }
        }
        return count;
    }

    private void emitSteps(StringBuilder ts, List<StatementContext> steps, QualifiedContext defaultScenario)
            throws CompilationException {
        for (var step : steps) {
            String action = switch (step) {
                case UseContext use -> "await fixture_" + use.ID().getText() + "(t)";
                case RequestContext request -> {
                    String name = route(request.qualified() == null ? defaultScenario : request.qualified());
                    yield request(name, request.object());
                }
                case AcceptedContext ignored -> "t.accepted()";
                case RejectedContext rejected -> "t.rejected("
                        + (rejected.ID() == null ? "" : quote(rejected.ID().getText())) + ")";
                case CompareContext assertion -> assertion(assertion);
                case GivenContext given -> seed(given);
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
        var scenario = exposed.get(name);
        var declaration = InterfaceDeclarations.operation(scenario);
        String payload = quote(object(input));
        if (declaration == null || !declaration.hasRequestMapping())
            return "await t.request(" + quote(route) + ", " + payload + ")";
        var bindings = new ArrayList<List<String>>();
        for (var entry : declaration.request()) {
            var participant = TsController.projectionParticipant(scenario, entry.participant(), entry.field());
            bindings.add(List.of(entry.kind(), entry.name(), participant.getParticipantWireName(), entry.field()));
        }
        return "await t.requestProjected(" + quote(Objects.requireNonNullElse(declaration.method(), "PUT")) + ", "
                + quote("/" + domain.getName() + "/" + declaration.path()) + ", " + payload + ", " + json(bindings) + ")";
    }

    private String route(QualifiedContext input) throws CompilationException {
        if (input == null) throw unsupported("fixture request without a scenario name");
        String name = input.getText();
        String domainPrefix = domain.getName() + ".";
        if (name.startsWith(domainPrefix)) name = name.substring(domainPrefix.length());
        if (!exposed.containsKey(name)) throw unsupported("unexposed test request " + name);
        return domain.getRuleBlock().getApplicationDeployments().isEmpty() ? name : domainPrefix + name;
    }

    private String transfer(TransferContext transfer) throws CompilationException {
        if (!repository.hasQuantum()) throw unsupported("transfer test without local quantum storage");
        var legs = new ArrayList<String>();
        for (var leg : transfer.reference()) {
            String model = leg.identifier().getText();
            String field = leg.path().getText();
            var table = repository.table(model);
            var column = table == null ? null : table.column(field);
            if (column == null || !column.field().isQuantum() || leg.key() == null)
                throw unsupported("transfer assertion on " + leg.getText());
            legs.add(quote(model + "." + field));
            legs.add(key(leg.key()));
        }
        return "await t.transfer(" + String.join(", ", legs) + ", " + value(transfer.value(), true) + ")";
    }

    private String seed(GivenContext given) throws CompilationException {
        String model = given.identifier().getText();
        var table = repository.table(model);
        if (table == null || given.key() == null || table.keys().size() != 1)
            throw unsupported("test seed without a scalar key for " + model);
        String field = table.key().property();
        Map<String, String> values = fields(given.object());
        String value = key(given.key());
        String supplied = values.put(field, value);
        if (supplied != null && !supplied.equals(value))
            throw unsupported("contradictory test seed key for " + model);
        return "await repository.insert" + model + "(t.db, model.read" + model
                + "(t.payload(" + quote(object(values)) + ")))";
    }

    private String assertion(CompareContext assertion) throws CompilationException {
        var reference = assertion.reference();
        String subject = reference.identifier().getText();
        String path = reference.path().getText();
        String actual;
        if (subject.equals("reply") && reference.key() == null) {
            actual = "t.reply(" + quote(path) + ")";
        } else {
            var table = repository.table(subject);
            var column = table == null ? null : table.column(path);
            if (column == null || table.keys().size() != 1 || reference.key() == null)
                throw unsupported("test assertion on " + reference.getText());
            String key = key(reference.key());
            String input = "{ " + quote(table.key().property()) + ": " + key + " }";
            actual = "await t.stored(model.read" + subject + "(" + input + "), repository.find" + subject
                    + ", " + quote(column.property()) + ")";
        }
        return "t.compare(" + actual + ", " + quote(assertion.OP().getText())
                + ", " + value(assertion.value(), true) + ")";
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
        if (input.replyValue() != null)
            throw unsupported("reply-dependent value in a test request or comparison");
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

    private static String key(KeyContext key) {
        if (key.NUMBER() != null) return quote(key.getText());
        return key.STRING() == null ? quote(key.getText()) : key.getText();
    }
}
