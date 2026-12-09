package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.lang.models.*;
import com.servpp.sdk.CompilationException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static com.servpp.sdk.basic.TsExpressions.numeric;

final class TsNestEmitter {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path output;

    TsNestEmitter(Path output) {
        this.output = output;
    }

    void emit(Map<String, SppDomain> domains, Path tests, Map<String, Object> report)
            throws IOException, CompilationException {
        if (domains.size() != 1) throw unsupported("multiple domains");
        var domain = domains.values().iterator().next();
        validate(domain);
        var repository = new TsRepository(domain);
        var scenarios = new TsScenarios(domain, repository);
        var controller = new TsController(domain, repository, scenarios);
        write("schema.sql", repository.schema() + (scenarios.all().stream().anyMatch(TsRequests::coordinated)
                ? TsRequests.schema() : ""));
        if (TsRequests.needed(domain)) copy("src/requests.ts");
        write("src/model.ts", models(domain));
        repository.emit(this);
        if (repository.hasQuantum()) copy("src/settlement.ts");
        write("src/service.ts", scenarios.emit());
        write("src/rules.ts", scenarios.rules());
        write("src/queries.ts", scenarios.queries());
        write("src/controller.ts", controller.emit());
        write("src/envelope-controller.ts", controller.envelope());
        for (String file : List.of("package.json", "package-lock.json", "tsconfig.json", "README.md",
                "src/bootstrap.ts", "src/main.ts", "src/decimal.ts", "src/problem.ts", "src/wire.ts", "src/dates.ts", "src/text.ts")) {
            copy(file);
        }
        report.put("target", "ts-nest");
        report.put("domainCount", 1);
        report.put("scenarioCount", scenarios.all().size());
        int testCount = new TsTestEmitter(domain, repository, scenarios).emit(tests, this);
        if (testCount > 0) copy("test/database-case.ts");
        report.put("testCount", testCount);
    }

    private static void validate(SppDomain domain) throws CompilationException {
        var rules = domain.getRuleBlock();
        var deployment = rules.getDeploymentTransactionMode();
        if (deployment != null && !"LOCAL".equals(deployment))
            throw unsupported("APP transaction mode " + deployment);
        if (!rules.getDomainRoutes().isEmpty() || !rules.getAppRemoteAdapters().isEmpty()
                || !rules.getSchedules().isEmpty() || !rules.getPushdowns().isEmpty() || !rules.getPushGroups().isEmpty()
                || !rules.getForms().isEmpty()
                || !rules.getRolePlays().isEmpty() || !rules.getBlankPolicies().isEmpty())
            throw unsupported("APP features outside the scalar LOCAL project");
        if (rules.getAppQuantumStores().size() > 1 || rules.getAppQuantumStoreAdapters().size() > 1
                || rules.getAppQuantumStoreAdapters().stream().anyMatch(adapter ->
                        !"jdbcQuantum".equals(adapter.getAdapterName())))
            throw unsupported("quantum storage outside a single local JDBC store");
        if (rules.getAppRepositoryAdapters().size() > 1 || rules.getAppPhysicalBackends().size() > 1
                || rules.getAppRepositoryAdapters().stream().anyMatch(adapter ->
                        !"jdbcObjectRepository".equals(adapter.getAdapterName()))
                || rules.getAppPhysicalBackends().stream().anyMatch(adapter ->
                        !"localJdbc".equals(adapter.getAdapterName()) || adapter.getBindings().stream().anyMatch(binding ->
                                !Set.of("at", "repository").contains(binding.getKind().name()))))
            throw unsupported("PHY storage other than one local JDBC repository");
        for (var unit : domain.getMapsOfClass().values()) {
            if (!unit.isReal()) continue;
            if (unit instanceof SppClass model && model.getRetireCondition() != null)
                throw unsupported("retirement rule on " + model.getName());
            if (unit instanceof SppService service) {
                var scope = service.getScopeItem();
                if (!service.getTechnicalBindings().isEmpty() || scope != null
                        && (!scope.isLocal() && !scope.isImplicitDefaultBinding()
                        || !scope.getBusinessNumbers().isEmpty()))
                    throw unsupported("scope policy on " + service.getFuncName());
            }
        }
    }

    private static String models(SppDomain domain) throws CompilationException {
        var ts = new StringBuilder("""
                import { inputBoolean, inputDecimal, inputInteger, inputString, type Decimal } from './decimal';
                import { inputList, inputObject } from './wire';
                import { inputDate } from './dates';
                import { Rejection } from './problem';

                """);
        ts.append("export { inputBoolean, inputDate, inputDecimal, inputInteger, inputList, inputString };\n\n");
        for (var unit : new TreeMap<>(domain.getMapsOfClass()).values()) {
            if (!unit.isReal()) continue;
            if (unit instanceof SppEnum enumeration) emitEnum(ts, enumeration);
            if (unit instanceof SppClass model && !(unit instanceof SppService) && !model.isSystemBuiltin() && model.getType() != null) {
                ts.append("export interface ").append(model.getName()).append(" {\n");
                var fields = model.getSppFieldList();
                for (var field : fields)
                    ts.append("  ").append(field.getName()).append(": ").append(type(field, "")).append(";\n");
                ts.append("}\n\nexport function read").append(model.getName()).append("(value: unknown): ")
                        .append(model.getName()).append(" {\n  const input = inputObject(value);\n  return {\n");
                for (var field : fields)
                    ts.append("    ").append(field.getName()).append(": ")
                            .append(decode(field, "input." + field.getName(), "")).append(",\n");
                ts.append("  };\n}\n\n");
            }
        }
        return ts.toString();
    }

    private static void emitEnum(StringBuilder ts, SppEnum enumeration) {
        String name = enumeration.getName();
        ts.append("export const ").append(name).append(" = {\n");
        for (var item : enumeration.getItems()) {
            ts.append("  ").append(item.getName()).append(": ").append(quote(item.getWireValue())).append(",\n");
        }
        ts.append("} as const;\nexport type ").append(name).append(" = typeof ").append(name)
                .append("[keyof typeof ").append(name).append("];\n\n")
                .append("export function read").append(name).append("(input: unknown): ").append(name).append(" | null {\n")
                .append("  if (input == null) return null;\n  switch (input) {\n");
        var seen = new HashSet<String>();
        for (var item : enumeration.getItems()) {
            for (String wire : item.getWireValues())
                if (seen.add(wire)) ts.append("    case ").append(quote(wire)).append(": return ")
                        .append(name).append(".").append(item.getName()).append(";\n");
            if (seen.add(item.getName())) ts.append("    case ").append(quote(item.getName())).append(": return ")
                    .append(name).append(".").append(item.getName()).append(";\n");
        }
        ts.append("    default: throw new Rejection('INVALID_REQUEST');\n  }\n}\n\n");
    }

    static String type(SppLocalVar field, String qualifier) throws CompilationException {
        String scalar = scalarType(field, qualifier);
        if (field.getArrayDimension() == 1) return scalar + "[]";
        if (field.getArrayDimension() != 0) throw unsupported("multidimensional field " + field.getName());
        return scalar + " | null";
    }

    private static String scalarType(SppLocalVar field, String qualifier) throws CompilationException {
        if (field instanceof SppField member && (member.isSystemResult() || member.isSyntheticRolePerformer()))
            throw unsupported("system field " + field.getName());
        if (numeric(field)) return "Decimal";
        if (field.getType() instanceof SppEnum enumeration) return qualifier + enumeration.getName();
        if (field.getType() instanceof SppClass model && model.getType() != null)
            return qualifier + model.getName();
        return switch (field.getType().getName()) {
            case "String", "char", "Date" -> "string";
            case "boolean", "Boolean" -> "boolean";
            default -> throw unsupported("field type " + field.getType().getName());
        };
    }

    static String decode(SppLocalVar field, String value, String qualifier) throws CompilationException {
        if (field.getArrayDimension() == 1)
            return qualifier + "inputList(" + value + ", (item) => " + decodeScalar(field, "item", qualifier) + ")";
        return decodeScalar(field, value, qualifier);
    }

    private static String decodeScalar(SppLocalVar field, String value, String qualifier) throws CompilationException {
        String scalar = scalarType(field, "");
        if (field.getType() instanceof SppClass model && model.getType() != null)
            return (field instanceof SppField && field.getArrayDimension() == 0 ? value + " == null ? null : " : "")
                    + qualifier + "read" + scalar + "(" + value + ")";
        if ("Date".equals(field.getType().getName())) return qualifier + "inputDate(" + value + ")";
        if ("int".equals(field.getType().getName())) return qualifier + "inputInteger(" + value + ", 32)";
        if ("long".equals(field.getType().getName())) return qualifier + "inputInteger(" + value + ", 64)";
        return qualifier + switch (scalar) {
            case "Decimal" -> "inputDecimal(" + value + ")";
            case "string" -> "inputString(" + value + ")";
            case "boolean" -> "inputBoolean(" + value + ")";
            default -> "read" + field.getType().getName() + "(" + value + ")";
        };
    }

    void write(String file, String body) throws IOException {
        Path path = output.resolve(file);
        Files.createDirectories(path.getParent());
        Files.writeString(path, body);
    }

    private void copy(String file) throws IOException {
        try (var contents = TsNestEmitter.class.getResourceAsStream("/ts-nest/" + file)) {
            if (contents == null) throw new IOException("Missing ts-nest template " + file);
            Path path = output.resolve(file);
            Files.createDirectories(path.getParent());
            Files.copy(contents, path);
        }
    }

    static String quote(String value) {
        return JSON.valueToTree(value).toString();
    }

    static String json(Object value) {
        return JSON.valueToTree(value).toString();
    }

    static CompilationException unsupported(String construct) {
        return new CompilationException("TS_TARGET_UNSUPPORTED", "ts-nest does not support " + construct + ".");
    }
}
