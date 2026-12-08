package com.servpp.sdk.basic;

import com.servpp.lang.models.*;
import com.servpp.lang.models.app.AppTable;
import com.servpp.lang.models.app.NumericBinding;
import com.servpp.lang.models.app.expr.*;
import com.servpp.sdk.CompilationException;

import javax.lang.model.SourceVersion;
import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

import static com.servpp.lang.general.IConstance.ScenarioType.serial;
import static com.servpp.lang.general.IConstance.ServiceType.*;
import static com.servpp.sdk.basic.SpringProjectEmitter.unsupported;

final class SpringDomainEmitter {
    private final SpringProjectEmitter project;
    private final SppDomain domain;
    private final String pkg;
    private final String serviceName;
    private final List<SppScenario> scenarios;
    private final Map<String, Table> tables = new LinkedHashMap<>();
    private final Set<SppService> atomics = new LinkedHashSet<>();
    private final Set<String> rejectionCodes = new TreeSet<>();

    SpringDomainEmitter(SpringProjectEmitter project, SppDomain domain, String basePackage) throws CompilationException {
        this.project = project;
        this.domain = domain;
        this.pkg = basePackage + "." + identifier(domain.getName());
        this.serviceName = upper(domain.getName()) + "Service";
        scenarios = domain.getMapsOfClass().values().stream().filter(SppScenario.class::isInstance)
                .map(SppScenario.class::cast).filter(SppScenario::isReal)
                .sorted(Comparator.comparing(SppScenario::getFuncName)).toList();
    }

    int scenarioCount() {
        return scenarios.size();
    }

    void emit() throws IOException, CompilationException {
        validateDomain();
        for (var appTable : new TreeMap<>(domain.getRuleBlock().getAllTables()).values()) {
            var table = table(appTable);
            if (tables.putIfAbsent(table.model().getName(), table) != null)
                throw unsupported("multiple tables for " + table.model().getName());
        }

        var members = new StringBuilder();
        for (var scenario : scenarios) emitScenario(members, scenario);
        for (var atomic : atomics) emitAtomic(members, atomic);
        var service = new StringBuilder();
        Map.of("BigDecimal", "java.math.BigDecimal", "RoundingMode", "java.math.RoundingMode",
                "LocalDate", "java.time.LocalDate", "Objects", "java.util.Objects").entrySet().stream()
                .filter(entry -> members.indexOf(entry.getKey()) >= 0).map(Map.Entry::getValue).sorted()
                .forEach(type -> service.append("import ").append(type).append(";\n"));
        if (!service.isEmpty()) service.append('\n');
        service.append("""
                import org.springframework.stereotype.Service;
                import org.springframework.transaction.annotation.Transactional;

                @Service
                """);
        service.append("public class ").append(serviceName).append(" {\n");
        for (var table : tables.values()) {
            line(service, 1, "private final " + table.mapper() + " " + table.variable() + ";");
        }
        if (!tables.isEmpty()) {
            service.append('\n');
            line(service, 1, "public " + serviceName + "(" + tables.values().stream()
                    .map(table -> table.mapper() + " " + table.variable()).collect(Collectors.joining(", ")) + ") {");
            for (var table : tables.values()) line(service, 2, "this." + table.variable() + " = " + table.variable() + ";");
            line(service, 1, "}");
        }
        project.javaFile(pkg, serviceName, service.append(members).append("}\n").toString());
        for (var unit : new TreeMap<>(domain.getMapsOfClass()).values()) {
            if (unit instanceof SppClass model && !(unit instanceof SppService)
                    && model.isReal() && !model.isSystemBuiltin() && model.getType() != null)
                emitModel(model);
            if (unit instanceof SppEnum enumeration && enumeration.isReal()) emitEnum(enumeration);
        }
        if (!tables.isEmpty()) {
            var schema = new StringBuilder();
            for (var table : tables.values()) emitMapper(table, schema);
            project.resource("schema.sql", schema.toString());
        }
        if (members.indexOf("SppMath.") >= 0) project.helper(pkg, "SppMath");
        if (members.indexOf("SppDates.") >= 0) project.helper(pkg, "SppDates");
        emitWeb();
    }

    private void validateDomain() throws CompilationException {
        var rules = domain.getRuleBlock();
        if (scenarios.isEmpty()) throw unsupported("a project without a scenario");
        if (!rules.getReplyFormats().formats().isEmpty() || !rules.getForms().isEmpty())
            throw unsupported("APP request projections and reply formatting");
        if (!rules.getWebStartupNames().isEmpty()) throw unsupported("APP web startup scenarios");
        if (!rules.getRolePlays().isEmpty() || !rules.getLocalServiceBindings().isEmpty() || !rules.getDomainRoutes().isEmpty())
            throw unsupported("APP provider, role, or remote bindings");
        if (!rules.getSchedules().isEmpty() || !rules.getPushdowns().isEmpty() || !rules.getPushGroups().isEmpty())
            throw unsupported("APP schedules, push groups, or pushdown");
        if (!rules.getBlankPolicies().isEmpty() || rules.getStringCollation() == com.servpp.lang.models.app.StringCollation.EBCDIC)
            throw unsupported("explicit BLANK and string collation policies");
        boolean explicitDistributed = rules.getDeploymentEnvironments().values().stream()
                .map(environments -> environments.get(rules.getDeploymentEnvironment()))
                .filter(Objects::nonNull).map(e -> Objects.toString(e.getTransactionMode(), ""))
                .anyMatch(Set.of("AT", "XA", "TCC", "SAGA")::contains);
        if (explicitDistributed || (!rules.getAllTables().isEmpty()
                && Set.of("AT", "XA", "TCC", "SAGA").contains(Objects.toString(rules.getDeploymentTransactionMode(), ""))))
            throw unsupported("distributed APP transaction mode " + rules.getDeploymentTransactionMode());
        if (!domain.getPrefabs().isEmpty()) throw unsupported("prefabs");
        for (var unit : domain.getMapsOfClass().values()) {
            if (unit instanceof SppRoleMapper && unit.isReal()) throw unsupported("take mapping " + unit.getName());
            if (unit instanceof SppClass model && (model.getReferenceSource() != null || model.getRetireCondition() != null))
                throw unsupported("reference or retirement rules on " + model.getName());
            if (unit instanceof SppService service && unit.isReal()) validateBinding(service);
        }
    }

    private void validateBinding(SppService service) throws CompilationException {
        var scope = service.getScopeItem();
        if (scope == null || scope.isImplicitDefaultBinding()) return;
        if (!scope.isLocal() || scope.isAsync() || scope.hasQueryBindings() || !scope.getPendingRepositoryQueries().isEmpty()
                || !scope.getIdempotencyKeyPaths().isEmpty() || scope.isBusinessManagedIdempotency()
                || !scope.getCompensationServiceNames().isEmpty() || !scope.getRemoteCompensationServiceNames().isEmpty()
                || !scope.getTccReservationRules().isEmpty() || !service.getTechnicalBindings().isEmpty()
                || !scope.getPersistenceVersions().isEmpty() || !scope.getObjectSnapshotRules().isEmpty()
                || (!service.isImplicitParticipantCrud() && !scope.getRepositoryHydrationRules().isEmpty())
                || !scope.getBusinessNumbers().isEmpty()
                || !scope.getRecordValues().isEmpty() || service.hasLocalServiceBinding()
                || (!service.isImplicitParticipantCrud() && !scope.getPersistenceRules().isEmpty()))
            throw unsupported("APP scope binding on " + service.getFuncName());
        if (!"null".equals(service.getScopeInputHeaderNameLiteral()) || !"null".equals(service.getScopeOutputHeaderNameLiteral()))
            throw unsupported("APP header binding on " + service.getFuncName());
        var mode = scope.getTransactionType();
        if (mode != null && mode != com.servpp.lang.general.IConstance.TransactionType.db) {
            // Quantum syntax can be bound to the native local JDBC store. The target
            // represents the same balances as columns on the owning table.
            if (!(service.isDeclaredQuantumService() && mode == com.servpp.lang.general.IConstance.TransactionType.quantum)
                    && !(mode == com.servpp.lang.general.IConstance.TransactionType.at
                    && "LOCAL".equals(domain.getRuleBlock().getDeploymentTransactionMode())))
                throw unsupported("APP " + mode + " transaction on " + service.getFuncName());
        }
    }

    private void emitModel(SppClass model) throws IOException, CompilationException {
        String name = identifier(model.getName());
        var types = new LinkedHashMap<SppField, String>();
        for (var field : model.getSppFieldList()) types.put(field, javaType(field));
        var java = new StringBuilder();
        if (types.containsValue("BigDecimal")) java.append("import java.math.BigDecimal;\n");
        if (types.containsValue("LocalDate")) java.append("import java.time.LocalDate;\n");
        if (!java.isEmpty()) java.append('\n');
        java.append("public class ").append(name).append(" {\n");
        for (var entry : types.entrySet()) {
            String property = identifier(entry.getKey().getName());
            line(java, 1, "private " + entry.getValue() + " " + property + ";");
        }
        for (var field : model.getSppFieldList()) {
            String property = identifier(field.getName());
            String type = javaType(field);
            java.append('\n');
            line(java, 1, "public " + type + " get" + upper(property) + "() {");
            line(java, 2, "return " + property + ";");
            line(java, 1, "}");
            java.append('\n');
            line(java, 1, "public void set" + upper(property) + "(" + type + " " + property + ") {");
            line(java, 2, "this." + property + " = " + property + ";");
            line(java, 1, "}");
        }
        project.javaFile(pkg, name, java.append("}\n").toString());
    }

    private void emitEnum(SppEnum enumeration) throws IOException, CompilationException {
        var names = new ArrayList<String>();
        for (var item : enumeration.getItems()) {
            if (!item.getAliases().isEmpty() || item.getFallback() != null)
                throw unsupported("custom enum wire codes or fallback in " + enumeration.getName());
            names.add(identifier(item.getName()));
        }
        String name = identifier(enumeration.getName());
        project.javaFile(pkg, name, "public enum " + name + " {\n    " + String.join(",\n    ", names) + "\n}\n");
    }

    record Column(SppField field, String name, String type, boolean required) {
        String property() { return field.getName(); }
        String parameter() { return "#{" + property() + "}"; }
    }

    record Table(SppClass model, String name, List<Column> columns, Column key) {
        String mapper() { return model.getName() + "Mapper"; }
        String variable() { return lower(mapper()); }
        Column column(String property) { return columns.stream().filter(c -> c.property().equals(property)).findFirst().orElse(null); }
        List<Column> ordinary() { return columns.stream().filter(c -> !c.field().isQuantum() && c != key).toList(); }
    }

    private Table table(AppTable table) throws CompilationException {
        if (table.getPrimaryKeys().size() != 1 || !table.getAutoNumbers().isEmpty() || !table.getRecordAutos().isEmpty()
                || !table.getMappedStorageModes().isEmpty() || !table.getForeignKeys().isEmpty()
                || !table.getAppIndexes().isEmpty() || !table.getIndexes().isEmpty() || !table.getAppColumns().isEmpty())
            throw unsupported("non-scalar, generated, indexed, or custom constraints on table " + table.getName());
        var mappings = new LinkedHashMap<String, com.servpp.lang.models.app.MapperItem>();
        for (var mapper : domain.getRuleBlock().getAppMappers()) {
            if (!mapper.getName().equals(table.getName())) continue;
            if (!mapper.getMapParameters().isEmpty()) throw unsupported("mapper parameters on " + table.getName());
            for (var item : mapper.getMapperItemList()) {
                if (mappings.putIfAbsent(item.getName(), item) != null)
                    throw unsupported("repeated mapping for " + item.getName());
            }
        }
        var columns = new ArrayList<Column>();
        var keyPath = table.getPrimaryKeys().getFirst().getObjectPath();
        Column key = null;
        for (var field : table.getEntity().getSppFieldList()) {
            String property = field.getName();
            var mapping = mappings.remove(property);
            String columnName = mapping == null ? property : mapping.getMapName();
            String type = sqlType(field, mapping == null ? null : mapping.getSqlType());
            var column = new Column(field, sqlIdentifier(columnName), type,
                    field.isQuantum() || (mapping != null && Boolean.TRUE.equals(mapping.getSqlType().isNotnull())));
            columns.add(column);
            if (property.equals(keyPath)) key = column;
        }
        if (key == null || key.field().isQuantum() || !mappings.isEmpty())
            throw unsupported("nested or unmapped columns in " + table.getName());
        if (columns.stream().map(Column::name).map(name -> name.toUpperCase(Locale.ROOT)).distinct().count() != columns.size())
            throw unsupported("case-insensitive column collision in " + table.getName());
        return new Table(table.getEntity(), sqlIdentifier(table.getName()), columns, key);
    }

    private static String sqlType(SppField field, com.servpp.lang.models.app.SQlType mapping) throws CompilationException {
        String type = javaType(field);
        String physical = Objects.toString(field.getPhysicalNumericSpecification(), field.getDeclaredNumericSpecification());
        return switch (type) {
            case "String" -> {
                if (mapping != null && !"String".equals(mapping.getType())) throw unsupported("SQL type conversion on " + field.getName());
                Integer size = mapping == null ? field.getDefaultStringLength() : mapping.getPrecision();
                yield size == null ? "VARCHAR" : "VARCHAR(" + size + ")";
            }
            case "BigDecimal" -> {
                if (mapping != null) throw unsupported("decimal APP column override on " + field.getName());
                var dimensions = NumericBinding.dimensions(physical);
                if (dimensions == null) throw unsupported("unbounded persistent decimal " + field.getName());
                yield "DECIMAL(" + dimensions[0] + ", " + dimensions[1] + ")";
            }
            default -> {
                if (mapping != null) throw unsupported("APP column override on " + field.getName());
                yield switch (type) {
                    case "Integer" -> "INTEGER";
                    case "Long" -> "BIGINT";
                    case "Boolean" -> "BOOLEAN";
                    case "LocalDate" -> "DATE";
                    default -> {
                        if (!(field.getType() instanceof SppEnum)) throw unsupported("stored participant field " + field.getName());
                        yield "VARCHAR";
                    }
                };
            }
        };
    }

    private static String javaType(SppParameter value) throws CompilationException {
        if (value.getArrayDimension() != 0 || value.getNumericAdapter() != null)
            throw unsupported("collection or custom numeric value " + value.getName());
        return switch (value.getType().getName()) {
            case "Date" -> "LocalDate";
            case "decimal", "BigDecimal" -> "BigDecimal";
            case "int" -> "Integer";
            case "long" -> "Long";
            case "boolean" -> "Boolean";
            case "String" -> "String";
            default -> {
                if (value.getType().getType() == null)
                    throw unsupported("type " + value.getType().getName() + " on " + value.getName());
                yield identifier(value.getType().getName());
            }
        };
    }

    private void emitMapper(Table table, StringBuilder schema) throws IOException, CompilationException {
        String model = table.model().getName();
        String keyType = javaType(table.key().field());
        String where = table.key().name() + " = #{id}";
        String names = table.columns().stream().map(Column::name).collect(Collectors.joining(", "));
        String parameters = table.columns().stream().map(Column::parameter).collect(Collectors.joining(", "));
        schema.append("CREATE TABLE ").append(table.name()).append(" (\n");
        var definitions = table.columns().stream().map(c -> "    " + c.name() + " " + c.type()
                + (c == table.key() ? " PRIMARY KEY" : c.required() ? " NOT NULL" : "")).toList();
        schema.append(String.join(",\n", definitions)).append("\n);\n\n");

        var mapper = new StringBuilder("""
                import java.math.BigDecimal;
                import java.time.LocalDate;
                import org.apache.ibatis.annotations.Mapper;
                import org.apache.ibatis.annotations.Param;

                @Mapper
                """);
        mapper.append("public interface ").append(table.mapper()).append(" {\n");
        line(mapper, 1, model + " findById(@Param(\"id\") " + keyType + " id);");
        line(mapper, 1, model + " findForUpdate(@Param(\"id\") " + keyType + " id);");
        line(mapper, 1, "int insert(" + model + " row);");
        line(mapper, 1, "int delete(@Param(\"id\") " + keyType + " id);");
        var xml = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN"
                    "https://mybatis.org/dtd/mybatis-3-mapper.dtd">
                """);
        xml.append("<mapper namespace=\"").append(pkg).append('.').append(table.mapper()).append("\">\n");
        line(xml, 1, "<resultMap id=\"row\" type=\"" + pkg + "." + model + "\">");
        resultColumn(xml, "id", table.key());
        for (var column : table.columns()) {
            if (column != table.key()) resultColumn(xml, "result", column);
        }
        line(xml, 1, "</resultMap>");
        sql(xml, "select", "findById", " resultMap=\"row\"", "SELECT " + names + " FROM " + table.name() + " WHERE " + where);
        sql(xml, "select", "findForUpdate", " resultMap=\"row\"",
                "SELECT " + names + " FROM " + table.name() + " WHERE " + where + " FOR UPDATE");
        sql(xml, "insert", "insert", "", "INSERT INTO " + table.name() + " (" + names + ") VALUES (" + parameters + ")");
        sql(xml, "delete", "delete", "", "DELETE FROM " + table.name() + " WHERE " + where);
        if (!table.ordinary().isEmpty()) {
            line(mapper, 1, "int update(" + model + " row);");
            String assignments = table.ordinary().stream().map(c -> c.name() + " = " + c.parameter()).collect(Collectors.joining(", "));
            sql(xml, "update", "update", "", "UPDATE " + table.name() + " SET " + assignments
                    + " WHERE " + table.key().name() + " = " + table.key().parameter());
        }
        for (var column : table.columns()) {
            if (!column.field().isQuantum()) continue;
            for (boolean debit : List.of(true, false)) {
                String method = movement(column, debit);
                line(mapper, 1, "int " + method + "(@Param(\"id\") " + keyType + " id, @Param(\"amount\") BigDecimal amount,");
                line(mapper, 2, "@Param(\"minimum\") BigDecimal minimum, @Param(\"maximum\") BigDecimal maximum);");
                String delta = column.name() + (debit ? " - " : " + ") + "#{amount}";
                sql(xml, "update", method, "", "UPDATE " + table.name() + " SET " + column.name() + " = " + delta
                        + "\nWHERE " + where + "\nAND (#{minimum,jdbcType=DECIMAL} IS NULL OR " + delta
                        + " >= #{minimum,jdbcType=DECIMAL})\nAND (#{maximum,jdbcType=DECIMAL} IS NULL OR "
                        + delta + " &lt;= #{maximum,jdbcType=DECIMAL})");
            }
        }
        project.javaFile(pkg, table.mapper(), mapper.append("}\n").toString());
        project.resource("mappers/" + table.mapper() + ".xml", xml.append("</mapper>\n").toString());
    }

    private static String movement(Column column, boolean debit) {
        return (debit ? "debit" : "credit") + upper(column.property());
    }

    private static void resultColumn(StringBuilder xml, String element, Column column) {
        String label = column.name().substring(1, column.name().length() - 1);
        line(xml, 2, "<" + element + " column=\"" + label + "\" property=\"" + column.property() + "\"/>");
    }

    private static void sql(StringBuilder xml, String tag, String id, String attributes, String sql) {
        line(xml, 1, "<" + tag + " id=\"" + id + "\"" + attributes + ">");
        for (var part : sql.split("\n")) line(xml, 2, part);
        line(xml, 1, "</" + tag + ">");
    }

    private void emitScenario(StringBuilder java, SppScenario scenario) throws CompilationException {
        String name = identifier(scenario.getFuncName());
        if (scenario.getScenarioType() != serial || scenario.isUsesSystemResult())
            throw unsupported("scenario execution mode on " + name);
        var participants = scenario.getServiceBody().getSppLocalVarList();
        String signature = signature(participants);
        String request = upper(name) + "Request";
        var statements = scenario.getServiceBody().getSppServiceCallList();
        if (statements != null && statements.size() == 1 && statements.getFirst() instanceof ExecuteBlock serialBlock
                && serialBlock.getScenarioType() == serial)
            statements = serialBlock.getSppServiceCallList();
        boolean transaction = statements != null && statements.size() == 1 && statements.getFirst() instanceof TransactionBlock;
        if (transaction) {
            var block = (TransactionBlock) statements.getFirst();
            if (block.isParallelOrdinaryUpdates()
                    || !Set.of("", "required", "REQUIRED").contains(Objects.toString(block.getPropagation(), ""))
                    || !Set.of("", "db", "local", "LOCAL").contains(Objects.toString(block.getDeclaredMode(), "")))
                throw unsupported("non-default transaction on " + name);
            statements = block.getSppServiceCallList();
            if (statements != null && statements.size() == 1 && statements.getFirst() instanceof ExecuteBlock serialBlock
                    && serialBlock.getScenarioType() == serial)
                statements = serialBlock.getSppServiceCallList();
        }
        if (statements == null || statements.isEmpty()) throw unsupported("empty scenario " + name);
        java.append('\n');
        line(java, 1, "public record " + request + "(" + wireSignature(participants) + ") { }");
        java.append('\n');
        if (transaction || scenario.isReadonly())
            line(java, 1, scenario.isReadonly() ? "@Transactional(readOnly = true)" : "@Transactional");
        line(java, 1, "public " + request + " " + name + "(" + signature + ") {");
        var locked = new HashMap<String, String>();
        var quantumCount = statements.stream().filter(s -> s instanceof SppServiceCall call
                && call.getCallee() != null && call.getCallee().isDeclaredQuantumService()).count();
        if (quantumCount > 0 && (!transaction || statements.size() != 1))
            throw unsupported("combined quantum settlement on " + name);
        for (var statement : statements) {
            if (!(statement instanceof SppServiceCall call) || call.getGuardStatements() != null
                    || call.getResultTarget() != null || !call.getSharedPlayerBindings().isEmpty()
                    || !call.getReadKeys().isEmpty() || call.isBreaksTransaction())
                throw unsupported("scenario statement " + statement.getClass().getSimpleName() + " in " + name);
            if (call.getIdentityTarget() != null)
                throw unsupported("identify scope in " + name);
            var callee = call.getCallee();
            if (callee == null || callee instanceof SppScenario) throw unsupported("unresolved atomic call in " + name);
            if (callee.isDeclaredQuantumService()) {
                emitTransfer(java, scenario, call);
            } else if (callee.isImplicitParticipantCrud()) {
                emitCrud(java, call, transaction && !scenario.isReadonly(), locked);
            } else {
                if (callee.getServiceType() != calculate && callee.getServiceType() != check)
                    throw unsupported("custom query or update " + callee.getFuncName());
                if (!locked.isEmpty() && callee.getServiceType() == calculate)
                    throw unsupported("calculation after a locked read in " + name);
                atomics.add(callee);
                line(java, 2, identifier(callee.getFuncName()) + "(" + arguments(call.getSppParameterList()) + ");");
            }
        }
        line(java, 2, "return new " + request + "(" + arguments(participants) + ");");
        line(java, 1, "}");
    }

    private void emitCrud(StringBuilder java, SppServiceCall call, boolean writable, Map<String, String> locked)
            throws CompilationException {
        var callee = call.getCallee();
        Table table = tables.get(callee.getImplicitCrudTarget().getName());
        if (table == null || call.getSppParameterList().size() != 1)
            throw unsupported("CRUD without a local scalar table on " + callee.getFuncName());
        var participant = call.getSppParameterList().getFirst();
        javaType(participant);
        String argument = variable(participant.getName());
        String key = getter(argument, table.key());
        String mapper = table.variable();
        if (callee.getServiceType() == query) {
            String row = "$" + argument + "Row";
            line(java, 2, "var " + row + " = " + mapper + (writable ? ".findForUpdate(" : ".findById(") + key + ");");
            // Native implicit CRUD hydrates the supplied participant if it exists.
            line(java, 2, "if (" + row + " != null) " + argument + " = " + row + ";");
            if (writable && locked.putIfAbsent(argument, row) != null)
                throw unsupported("repeated locking query for " + argument);
            return;
        }
        String operation = Objects.toString(callee.getPersistenceOperation(), "update");
        if (!writable || !Set.of("insert", "update", "delete").contains(operation))
            throw unsupported("write without a source transaction in " + callee.getFuncName());
        if (!"insert".equals(operation) && !locked.containsKey(argument))
            throw unsupported("optimistic write without a locked read in " + callee.getFuncName());
        if ("update".equals(operation) && table.ordinary().isEmpty())
            throw unsupported("update with no ordinary fields in " + callee.getFuncName());
        if (!"insert".equals(operation) && table.columns().stream().anyMatch(c -> c.field().isQuantum()))
            throw unsupported("CRUD writes for a table containing quantum balances on " + callee.getFuncName());
        String condition = !"insert".equals(operation) ? locked.get(argument) + " == null || " : "";
        rejectIf(java, 2, condition + mapper + "." + operation + "("
                + ("delete".equals(operation) ? key : argument) + ") != 1", "PERSISTENCE_NOT_FOUND");
    }

    private record Endpoint(Table table, Column column, SppParameter argument) {
        String key() throws CompilationException { return getter(variable(argument.getName()), table.key()); }
        String receiver() throws CompilationException { return variable(argument.getName()); }
        String path() { return argument.getName() + "." + column.property(); }
        String mapper() { return table.variable(); }
    }

    private Endpoint endpoint(SppServiceCall call, Reference reference) throws CompilationException {
        var formals = call.getCallee().getServiceBody().getSppLocalVarList();
        String[] path = reference.getValue().split("\\.");
        if (path.length == 2) {
            for (int index = 0; index < formals.size(); index++) {
                if (!formals.get(index).getName().equals(path[0])) continue;
                var argument = call.getSppParameterList().get(index);
                var table = tables.get(argument.getType().getName());
                var column = table == null ? null : table.column(path[1]);
                if (column != null && column.field().isQuantum() && column.type().startsWith("DECIMAL("))
                    return new Endpoint(table, column, argument);
            }
        }
        throw unsupported("quantum endpoint without a fixed-scale decimal column at " + reference.getValue());
    }

    private void emitTransfer(StringBuilder java, SppScenario scenario, SppServiceCall call) throws CompilationException {
        var atomic = call.getCallee();
        var body = atomic.getDeclaredJavaStatements();
        if (body == null || body.size() != 1 || !(body.getFirst() instanceof QuantumTransferStatement transfer))
            throw unsupported("quantum update other than a single two-leg transfer in " + atomic.getFuncName());
        Endpoint source = endpoint(call, transfer.source());
        Endpoint destination = endpoint(call, transfer.destination());
        if (!source.column().type().equals(destination.column().type()))
            throw unsupported("transfer across different decimal representations in " + atomic.getFuncName());
        // Bound predicates are checked against final balances. A dynamic alias could
        // turn the two writes into a net-zero movement of the same column.
        if (source.table() == destination.table())
            throw unsupported("possibly identical transfer endpoints in " + atomic.getFuncName());
        var aliases = new LinkedHashMap<String, String>();
        var formals = atomic.getServiceBody().getSppLocalVarList();
        for (int index = 0; index < formals.size(); index++)
            aliases.put(formals.get(index).getName(), call.getSppParameterList().get(index).getName());
        var expressions = new SpringExpressions(atomic, aliases);
        String amount = expressions.decimal(transfer.amount());
        var dimensions = NumericBinding.dimensions(source.column().field().getDeclaredNumericSpecification());
        if (dimensions == null) throw unsupported("unsized transfer column in " + atomic.getFuncName());
        if (source.table().name().compareTo(destination.table().name()) < 0) {
            hydrateBalance(java, source, "sourceAccount");
            hydrateBalance(java, destination, "destinationAccount");
        } else {
            hydrateBalance(java, destination, "destinationAccount");
            hydrateBalance(java, source, "sourceAccount");
        }
        line(java, 2, "var transferAmount = " + amount + ".setScale(" + dimensions[1] + ", RoundingMode.UNNECESSARY);");
        var bounds = new LinkedHashMap<String, QuantumCallBound>();
        for (var bound : call.getQuantumBounds()) {
            if (bound.perMemberMinimum || bound.perMemberMaximum || bounds.putIfAbsent(bound.path, bound) != null)
                throw unsupported("collection or repeated transfer bound in " + scenario.getFuncName());
        }
        emitMovement(java, source, bounds.remove(source.path()), scenario, true);
        emitMovement(java, destination, bounds.remove(destination.path()), scenario, false);
        if (!bounds.isEmpty()) throw unsupported("bound on a fact outside the transfer in " + scenario.getFuncName());
        line(java, 2, source.receiver() + ".set" + upper(source.column().property()) + "("
                + getter("sourceAccount", source.column()) + ".subtract(transferAmount));");
        line(java, 2, destination.receiver() + ".set" + upper(destination.column().property()) + "("
                + getter("destinationAccount", destination.column()) + ".add(transferAmount));");
    }

    private void hydrateBalance(StringBuilder java, Endpoint endpoint, String row) throws CompilationException {
        line(java, 2, "var " + row + " = " + endpoint.mapper() + ".findForUpdate(" + endpoint.key() + ");");
        rejectIf(java, 2, row + " == null", "PERSISTENCE_NOT_FOUND");
        line(java, 2, endpoint.receiver() + ".set" + upper(endpoint.column().property()) + "("
                + getter(row, endpoint.column()) + ");");
    }

    private void emitMovement(StringBuilder java, Endpoint endpoint, QuantumCallBound bound, SppScenario scenario, boolean debit)
            throws CompilationException {
        var expressions = new SpringExpressions(scenario, Map.of());
        String minimum = expressions.bound(bound == null ? null : bound.minimum);
        String maximum = expressions.bound(bound == null ? null : bound.maximum);
        rejectIf(java, 2, endpoint.mapper() + "." + movement(endpoint.column(), debit) + "(" + endpoint.key()
                + ", transferAmount, " + minimum + ", " + maximum + ") != 1", "QUANTUM_BOUND_REJECTED");
    }

    private void emitAtomic(StringBuilder java, SppService atomic) throws CompilationException {
        var expressions = new SpringExpressions(atomic, Map.of());
        var body = atomic.getDeclaredJavaStatements();
        if (body == null || body.isEmpty()) throw unsupported("external or empty atomic " + atomic.getFuncName());
        java.append('\n');
        line(java, 1, "private static void " + identifier(atomic.getFuncName())
                + "(" + signature(atomic.getServiceBody().getSppLocalVarList()) + ") {");
        for (var statement : body) {
            if (statement instanceof RequireStatement require && atomic.getServiceType() == check) {
                if (!(require.getRejectionCode() instanceof EnumValue code) || require.isQuantumConstraint())
                    throw unsupported("dynamic or quantum rejection code in " + atomic.getFuncName());
                rejectIf(java, 2, "!(" + expressions.value(require.getCondition()) + ")", code.getValue());
            } else if (statement instanceof AssignExpression assignment && atomic.getServiceType() == calculate) {
                line(java, 2, expressions.assignment(assignment));
            } else {
                throw unsupported("atomic statement " + statement.getClass().getSimpleName() + " in " + atomic.getFuncName());
            }
        }
        line(java, 1, "}");
    }

    String route(String scenario) {
        return domain.getRuleBlock().getApplicationDeployments().isEmpty() ? scenario : domain.getName() + "." + scenario;
    }

    int emitTests(java.nio.file.Path tests) throws IOException, CompilationException {
        try (var files = java.nio.file.Files.walk(tests)) {
            int total = 0;
            int suiteNumber = 0;
            for (var suite : files.filter(path -> path.toString().endsWith(".spptest")).sorted().toList()) {
                total += new SpringTestEmitter(project, this, domain, pkg, tables).emit(suite, ++suiteNumber);
            }
            return total;
        }
    }


    private void emitWeb() throws IOException, CompilationException {
        String controller = upper(domain.getName()) + "Controller";
        var java = new StringBuilder("""
                import org.springframework.web.bind.annotation.PostMapping;
                import org.springframework.web.bind.annotation.RequestBody;
                import org.springframework.web.bind.annotation.RestController;

                @RestController
                """);
        java.append("public class ").append(controller).append(" {\n");
        line(java, 1, "private final " + serviceName + " service;");
        java.append('\n');
        line(java, 1, "public " + controller + "(" + serviceName + " service) {");
        line(java, 2, "this.service = service;");
        line(java, 1, "}");
        java.append('\n');
        line(java, 1, "public record Result(String technicalStatus) { }");
        line(java, 1, "public record Response<T>(T participants, Result result, boolean replayed) { }");
        var exposed = new HashSet<>(domain.getRuleBlock().getWebServiceNames());
        for (var scenario : scenarios) {
            String name = scenario.getFuncName();
            if (!exposed.remove(name)) continue;
            String request = serviceName + "." + upper(name) + "Request";
            java.append('\n');
            line(java, 1, "@PostMapping(\"/api/" + route(name) + "\")");
            line(java, 1, "public Response<" + request + "> " + name + "(@RequestBody " + request + " request) {");
            String parameters = scenario.getServiceBody().getSppLocalVarList().stream()
                    .map(p -> "request." + p.getParticipantWireName() + "()").collect(Collectors.joining(", "));
            line(java, 2, "try {");
            line(java, 3, "return new Response<>(service." + name + "(" + parameters + "), new Result(null), false);");
            line(java, 2, "} catch (BusinessException rejected) {");
            line(java, 3, "throw rejected.withParticipants(request);");
            line(java, 2, "} catch (ArithmeticException rejected) {");
            line(java, 3, "throw new BusinessException(\"QUANTUM_AMOUNT_ARITHMETIC\").withParticipants(request);");
            line(java, 2, "}");
            line(java, 1, "}");
        }
        if (!exposed.isEmpty()) throw unsupported("web exposure " + exposed);
        project.javaFile(pkg, controller, java.append("}\n").toString());
        project.javaFile(pkg, "BusinessException", """
                public class BusinessException extends RuntimeException {
                    private Object participants;

                    public BusinessException(String code) {
                        super(code);
                    }

                    public Object getParticipants() {
                        return participants;
                    }

                    public BusinessException withParticipants(Object participants) {
                        this.participants = participants;
                        return this;
                    }
                }
                """);
        project.javaFile(pkg, "BusinessErrorAdvice", """
                import java.util.LinkedHashMap;
                import java.util.Map;

                import org.springframework.context.MessageSource;
                import org.springframework.context.i18n.LocaleContextHolder;
                import org.springframework.http.ResponseEntity;
                import org.springframework.web.bind.annotation.ExceptionHandler;
                import org.springframework.web.bind.annotation.RestControllerAdvice;

                @RestControllerAdvice
                public class BusinessErrorAdvice {
                    private final MessageSource messages;

                    public BusinessErrorAdvice(MessageSource messages) {
                        this.messages = messages;
                    }

                    @ExceptionHandler(BusinessException.class)
                    public ResponseEntity<Map<String, Object>> businessError(BusinessException failure) {
                        String code = failure.getMessage();
                        String message = messages.getMessage(code, null, code, LocaleContextHolder.getLocale());
                        Map<String, Object> response = new LinkedHashMap<>();
                        response.put("participants", failure.getParticipants());
                        response.put("result", new RESULT_TYPE.Result(null));
                        response.put("replayed", false);
                        response.put("error", code);
                        if (!message.equals(code)) response.put("message", message);
                        return ResponseEntity.badRequest().body(response);
                    }
                }
                """.replace("RESULT_TYPE", controller));
        var messages = new StringBuilder("QUANTUM_AMOUNT_ARITHMETIC=QUANTUM_AMOUNT_ARITHMETIC\n");
        for (var code : rejectionCodes) messages.append(code).append('=').append(code).append('\n');
        project.resource("messages.properties", messages.toString());
    }

    private void rejectIf(StringBuilder java, int depth, String condition, String code) {
        rejectionCodes.add(code);
        line(java, depth, "if (" + condition + ") {");
        line(java, depth + 1, "throw new BusinessException(" + EnumValue.javaLiteral(code) + ");");
        line(java, depth, "}");
    }

    private static String signature(List<? extends SppParameter> parameters) throws CompilationException {
        var parts = new ArrayList<String>();
        for (var p : parameters) parts.add(javaType(p) + " " + variable(p.getName()));
        return String.join(", ", parts);
    }

    private static String wireSignature(List<? extends SppParameter> parameters) throws CompilationException {
        var parts = new ArrayList<String>();
        for (var p : parameters) parts.add(javaType(p) + " " + identifier(p.getParticipantWireName()));
        return String.join(", ", parts);
    }

    private static String arguments(List<? extends SppParameter> parameters) throws CompilationException {
        var parts = new ArrayList<String>();
        for (var p : parameters) parts.add(variable(p.getName()));
        return String.join(", ", parts);
    }

    private static String getter(String receiver, Column column) {
        return receiver + ".get" + upper(column.property()) + "()";
    }

    static void line(StringBuilder java, int depth, String content) {
        java.append("    ".repeat(depth)).append(content).append('\n');
    }

    static String identifier(String name) throws CompilationException {
        if (!SourceVersion.isIdentifier(name) || SourceVersion.isKeyword(name))
            throw unsupported("Java identifier " + name);
        return name;
    }

    private static String sqlIdentifier(String name) throws CompilationException {
        if (name == null || !name.matches("[A-Za-z_][A-Za-z0-9_]*"))
            throw unsupported("SQL identifier " + name);
        return "\"" + name.toUpperCase(Locale.ROOT) + "\"";
    }

    static String upper(String name) {
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    static String variable(String name) throws CompilationException {
        return identifier(lower(name));
    }

    private static String lower(String name) {
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }
}
