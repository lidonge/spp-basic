package com.servpp.sdk.basic;

import com.servpp.lang.models.*;
import com.servpp.lang.models.app.AppTable;
import com.servpp.lang.models.app.InterfaceDeclarations;
import com.servpp.lang.models.app.NumericBinding;
import com.servpp.lang.models.app.RepositoryHydrationRule;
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
    private final Map<SppService, RepositoryQuery> repositoryQueries = new LinkedHashMap<>();
    private final Set<Table> transferSources = new HashSet<>();
    private final Set<SppService> atomics = new LinkedHashSet<>();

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

    void emit(StringBuilder schema, Set<String> physicalTables) throws IOException, CompilationException {
        validateDomain();
        for (var appTable : new TreeMap<>(domain.getRuleBlock().getAllTables()).values()) {
            var table = table(appTable);
            if (!physicalTables.add(table.name()))
                throw unsupported("multiple bindings for physical table " + table.name());
            if (tables.putIfAbsent(table.model().getName(), table) != null)
                throw unsupported("multiple tables for " + table.model().getName());
        }

        var members = new StringBuilder();
        for (var scenario : scenarios) emitScenario(members, scenario);
        for (var atomic : atomics) emitAtomic(members, atomic);
        for (var prefab : domain.getPrefabs()) emitPrefab(members, prefab);
        var service = new StringBuilder();
        Map.of("BigDecimal", "java.math.BigDecimal", "RoundingMode", "java.math.RoundingMode",
                "LocalDate", "java.time.LocalDate", "Objects", "java.util.Objects").entrySet().stream()
                .filter(entry -> members.indexOf(entry.getKey()) >= 0).map(Map.Entry::getValue).sorted()
                .forEach(type -> service.append("import ").append(type).append(";\n"));
        if (!service.isEmpty()) service.append('\n');
        service.append("import ").append(project.basePackage()).append(".BusinessException;\n");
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
        for (var table : tables.values()) emitMapper(table, schema);
        if (members.indexOf("SppMath.") >= 0) project.helper(pkg, "SppMath");
        if (members.indexOf("SppDates.") >= 0) project.helper(pkg, "SppDates");
        if (members.indexOf("SppCollections.") >= 0) project.helper(pkg, "SppCollections");
        emitWeb();
        emitStartup();
    }

    private void validateDomain() throws CompilationException {
        var rules = domain.getRuleBlock();
        if (!rules.getReplyFormats().formats().isEmpty() || !rules.getForms().isEmpty())
            throw unsupported("APP record forms or localized reply formatting");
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
        for (var unit : domain.getMapsOfClass().values()) {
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
                || (!service.isImplicitParticipantCrud() && !scope.getRepositoryHydrationRules().isEmpty()
                    && !isRepositoryQuery(service))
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
        if (types.values().stream().anyMatch(type -> type.contains("BigDecimal"))) java.append("import java.math.BigDecimal;\n");
        if (types.values().stream().anyMatch(type -> type.contains("LocalDate"))) java.append("import java.time.LocalDate;\n");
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

    private record Index(String name, boolean unique, List<String> columns) { }

    record Table(SppClass model, String name, List<Column> columns, Column key, List<Index> indexes) {
        String mapper() { return model.getName() + "Mapper"; }
        String variable() { return lower(mapper()); }
        Column column(String property) { return columns.stream().filter(c -> c.property().equals(property)).findFirst().orElse(null); }
        List<Column> ordinary() { return columns.stream().filter(c -> !c.field().isQuantum() && c != key).toList(); }
    }

    private Table table(AppTable table) throws CompilationException {
        if (table.getPrimaryKeys().size() != 1 || !table.getAutoNumbers().isEmpty() || !table.getRecordAutos().isEmpty()
                || !table.getMappedStorageModes().isEmpty() || !table.getForeignKeys().isEmpty()
                || !table.getAppColumns().isEmpty())
            throw unsupported("non-scalar, generated, or custom constraints on table " + table.getName());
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
        var indexes = new ArrayList<Index>();
        String prefix = table.getEntity().getName() + ".";
        for (var index : table.getAppIndexes()) {
            var indexedColumns = new ArrayList<String>();
            for (var path : index.getPaths()) {
                var column = columns.stream().filter(c -> (prefix + c.property()).equals(path)).findFirst().orElse(null);
                if (column == null) throw unsupported("index path " + path + " on " + table.getName());
                indexedColumns.add(column.name());
            }
            String suffix = Objects.toString(index.getName(), Integer.toString(indexes.size() + 1));
            indexes.add(new Index(sqlIdentifier("idx_" + table.getName() + "_" + suffix), index.isUnique(), indexedColumns));
        }
        return new Table(table.getEntity(), sqlIdentifier(table.getName()), columns, key, indexes);
    }

    private static String sqlType(SppField field, com.servpp.lang.models.app.SQlType mapping) throws CompilationException {
        if (field.getArrayDimension() != 0) throw unsupported("stored collection " + field.getName());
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
        if (value.getNumericAdapter() != null) throw unsupported("custom numeric value " + value.getName());
        String scalar = switch (value.getType().getName()) {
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
        return value.isParticipantCollection() ? "java.util.List<" + scalar + ">" : scalar + value.getArrayString();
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
        for (var index : table.indexes()) {
            schema.append("CREATE ").append(index.unique() ? "UNIQUE " : "").append("INDEX ").append(index.name())
                    .append(" ON ").append(table.name()).append(" (").append(String.join(", ", index.columns())).append(");\n\n");
        }

        var mapper = new StringBuilder("""
                import java.math.BigDecimal;
                import java.time.LocalDate;
                import org.apache.ibatis.annotations.Mapper;
                import org.apache.ibatis.annotations.Param;

                @Mapper
                """);
        if (project.isMultiDomain())
            mapper.append("@org.springframework.stereotype.Component(\"").append(domain.getName()).append('.')
                    .append(table.mapper()).append("\")\n");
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
        for (var query : repositoryQueries.values()) {
            if (query.table() == table) emitRepositorySelect(mapper, xml, query, names);
        }
        if (transferSources.contains(table)) {
            line(mapper, 1, "void recordTransfer(@Param(\"source\") String source, @Param(\"sourceKey\") String sourceKey,");
            line(mapper, 2, "@Param(\"destination\") String destination, @Param(\"destinationKey\") String destinationKey,");
            line(mapper, 2, "@Param(\"amount\") String amount);");
            sql(xml, "insert", "recordTransfer", "", "INSERT INTO " + SpringProjectEmitter.JOURNAL
                    + " (\"SOURCE_ATTRIBUTE\", \"SOURCE_KEY\", \"DESTINATION_ATTRIBUTE\", \"DESTINATION_KEY\", \"AMOUNT\")"
                    + " VALUES (#{source}, #{sourceKey}, #{destination}, #{destinationKey}, #{amount})");
        }
        project.javaFile(pkg, table.mapper(), mapper.append("}\n").toString());
        project.resource(project.mapperDirectory(domain.getName()) + table.mapper() + ".xml", xml.append("</mapper>\n").toString());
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
        var statements = serialStatements(scenario.getServiceBody().getSppServiceCallList());
        boolean transaction = statements.size() == 1 && statements.getFirst() instanceof TransactionBlock;
        if (transaction) {
            var block = (TransactionBlock) statements.getFirst();
            if (block.isParallelOrdinaryUpdates()
                    || !Set.of("", "required", "REQUIRED").contains(Objects.toString(block.getPropagation(), ""))
                    || !Set.of("", "db", "local", "LOCAL").contains(Objects.toString(block.getDeclaredMode(), "")))
                throw unsupported("non-default transaction on " + name);
            statements = serialStatements(block.getSppServiceCallList());
        }
        if (statements.isEmpty()) throw unsupported("empty scenario " + name);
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
                    || call.getResultTarget() != null
                    || !call.getReadKeys().isEmpty() || call.isBreaksTransaction())
                throw unsupported("scenario statement " + statement.getClass().getSimpleName() + " in " + name);
            if (call.getIdentityTarget() != null)
                throw unsupported("identify scope in " + name);
            var callee = call.getCallee();
            if (callee == null || callee instanceof SppScenario) throw unsupported("unresolved atomic call in " + name);
            if (callee.isDeclaredQuantumService()) {
                if (!call.getSharedPlayerBindings().isEmpty())
                    throw unsupported("mapped quantum call arguments in " + name);
                emitTransfer(java, scenario, call);
            } else if (callee.isImplicitParticipantCrud()) {
                if (!call.getSharedPlayerBindings().isEmpty())
                    throw unsupported("mapped CRUD call arguments in " + name);
                emitCrud(java, call, transaction && !scenario.isReadonly(), locked);
            } else if (isRepositoryQuery(callee)) {
                emitRepositoryQueryCall(java, call, transaction && !scenario.isReadonly());
            } else {
                if (callee.getServiceType() != calculate && callee.getServiceType() != check)
                    throw unsupported("custom query or update " + callee.getFuncName());
                if (!locked.isEmpty() && callee.getServiceType() == calculate)
                    throw unsupported("calculation after a locked read in " + name);
                atomics.add(callee);
                emitCalculationCall(java, call);
            }
        }
        line(java, 2, "return new " + request + "(" + arguments(participants) + ");");
        line(java, 1, "}");
    }

    private record QueryInput(int argument, String property, Column column) { }
    private record RepositoryQuery(Table table, String method, int result, List<QueryInput> inputs) { }

    private static boolean isRepositoryQuery(SppService service) {
        if (service.getServiceType() != query || service.hasBusinessImplementation() || service.getScopeItem() == null) return false;
        var bindings = service.getScopeItem().getRepositoryHydrationRules();
        return bindings.size() == 1 && bindings.getFirst().queryForm();
    }

    private void emitRepositoryQueryCall(StringBuilder java, SppServiceCall call, boolean writable) throws CompilationException {
        var callee = call.getCallee();
        if (writable || !call.getSharedPlayerBindings().isEmpty() || callee.getScopeItem().isRepositoryReadLocked())
            throw unsupported("locked or projected APP query " + callee.getFuncName());
        var query = repositoryQueries.get(callee);
        if (query == null) {
            query = repositoryQuery(callee);
            repositoryQueries.put(callee, query);
        }
        var actuals = call.getSppParameterList();
        var args = new ArrayList<String>();
        for (var input : query.inputs()) {
            String argument = variable(actuals.get(input.argument()).getName());
            args.add(argument + " == null ? null : " + argument + ".get" + upper(input.property()) + "()");
        }
        String result = variable(actuals.get(query.result()).getName());
        line(java, 2, result + " = " + query.table().variable() + "." + query.method() + "(" + String.join(", ", args) + ");");
    }

    private RepositoryQuery repositoryQuery(SppService service) throws CompilationException {
        var binding = service.getScopeItem().getRepositoryHydrationRules().getFirst();
        String name = service.getFuncName();
        var table = tables.get(binding.objectType());
        if (table == null || binding.limit() != 0 || binding.descending() || !binding.keyRewrites().isEmpty())
            throw unsupported("non-local, ordered, limited, or intercepted APP query " + name);
        var repositories = domain.getRuleBlock().getAppRepositoryAdapters();
        if (repositories.size() != 1 || repositories.stream().noneMatch(repository ->
                (binding.repositoryName() == null || binding.repositoryName().equals(repository.getName()))
                        && Set.of("jdbcObjectRepository", "jdbc-object-repository").contains(repository.getAdapterName())
                        && "true".equals(repository.getConfiguration().get("appDdlTables"))))
            throw unsupported("repository adapter for APP query " + name);
        var formals = service.getServiceBody().getSppLocalVarList();
        int result = -1;
        for (int index = 0; index < formals.size(); index++) {
            var formal = formals.get(index);
            if (formal.getName().equals(binding.responseMethodName()) && formal.isParticipantCollection()
                    && formal.getType() == table.model()) result = index;
        }
        if (result < 0) throw unsupported("scalar, nested, or role APP query result on " + name);
        var inputs = new ArrayList<QueryInput>();
        for (var key : binding.keyTargets()) {
            int index = key.argumentIndex();
            String property = key.getObjectIdPath();
            var column = table.column(key.getRepositoryObjectIdPath());
            if (column == null || column.field().isQuantum() || key.tuple() || key.op() != RepositoryHydrationRule.Op.EQ
                    || index < 0 || index >= formals.size() || formals.get(index).getArrayDimension() != 0
                    || !(formals.get(index).getType() instanceof SppClass model) || model.getField(property) == null)
                throw unsupported("non-scalar or non-equality APP query predicate on " + name);
            inputs.add(new QueryInput(index, identifier(property), column));
        }
        return new RepositoryQuery(table, "select" + upper(identifier(name)), result, inputs);
    }

    private void emitRepositorySelect(StringBuilder mapper, StringBuilder xml, RepositoryQuery query, String columns)
            throws CompilationException {
        var arguments = new ArrayList<String>();
        var predicates = new ArrayList<String>();
        for (var input : query.inputs()) {
            String name = "value" + arguments.size();
            arguments.add("@Param(\"" + name + "\") " + javaType(input.column().field()) + " " + name);
            predicates.add(input.column().name() + " = #{" + name + "}");
        }
        line(mapper, 1, "java.util.List<" + query.table().model().getName() + "> " + query.method()
                + "(" + String.join(", ", arguments) + ");");
        String where = predicates.isEmpty() ? "" : " WHERE " + String.join(" AND ", predicates);
        sql(xml, "select", query.method(), " resultMap=\"row\"", "SELECT " + columns + " FROM " + query.table().name()
                + where + " ORDER BY " + query.table().key().name());
    }

    private record RoleArgument(String source, String target, Map<String, String> fields) { }

    private void emitCalculationCall(StringBuilder java, SppServiceCall call) throws CompilationException {
        var bindings = call.getSharedPlayerBindings();
        var actuals = call.getSppParameterList();
        String method = identifier(call.getCallee().getFuncName());
        if (bindings.isEmpty()) {
            line(java, 2, method + "(" + arguments(actuals) + ");");
            return;
        }
        // The native engine merges role arguments back after a successful invocation.
        line(java, 2, "{");
        var roles = new ArrayList<RoleArgument>();
        var arguments = new ArrayList<String>();
        var formals = call.getCallee().getServiceBody().getSppLocalVarList();
        boolean writes = call.getCallee().getServiceType() == calculate;
        for (int index = 0; index < actuals.size(); index++) {
            var actual = actuals.get(index);
            String source = variable(actual.getName());
            var binding = bindings.get(index);
            if (binding == null) {
                arguments.add(source);
                continue;
            }
            var formal = formals.get(index);
            var type = (SppClass) formal.getType();
            if (binding.projection() != null || formal.getArrayDimension() != 0)
                throw unsupported("calculated or collection role projection on " + method);
            String target = "$role" + index;
            line(java, 3, "var " + target + " = " + source + " == null ? null : new " + javaType(formal) + "();");
            line(java, 3, "if (" + target + " != null) {");
            for (var entry : binding.fields().entrySet()) {
                var to = type.getField(entry.getKey());
                var from = binding.source().getField(entry.getValue());
                if (to.isQuantum() || to.getArrayDimension() != 0 || to.getType() instanceof SppClass && to.getType().getType() != null
                        || !javaType(to).equals(javaType(from))
                        || !Objects.equals(to.getJavaType(), from.getJavaType()))
                    throw unsupported("non-scalar or converted role fact " + type.getName() + "." + to.getName());
                line(java, 4, target + ".set" + upper(entry.getKey()) + "(" + source + ".get" + upper(entry.getValue()) + "());");
            }
            line(java, 3, "}");
            if (writes) {
                for (var field : binding.fields().keySet())
                    line(java, 3, "var " + target + "_" + field + " = " + target + " == null ? null : "
                            + target + ".get" + upper(field) + "();");
            }
            arguments.add(target);
            roles.add(new RoleArgument(source, target, binding.fields()));
        }
        line(java, 3, method + "(" + String.join(", ", arguments) + ");");
        if (writes) {
            for (var role : roles) {
                line(java, 3, "if (" + role.target() + " != null) {");
                for (var field : role.fields().entrySet()) {
                    String value = role.target() + ".get" + upper(field.getKey()) + "()";
                    line(java, 4, "if (!Objects.equals(" + role.target() + "_" + field.getKey() + ", " + value + ")) {");
                    line(java, 5, role.source() + ".set" + upper(field.getValue()) + "(" + value + ");");
                    line(java, 4, "}");
                }
                line(java, 3, "}");
            }
        }
        line(java, 2, "}");
    }

    private static List<IServiceBodyStatement> serialStatements(List<IServiceBodyStatement> statements) {
        if (statements == null) return List.of();
        var flattened = new ArrayList<IServiceBodyStatement>();
        for (var statement : statements) {
            if (statement instanceof ExecuteBlock block && block.getScenarioType() == serial)
                flattened.addAll(serialStatements(block.getSppServiceCallList()));
            else flattened.add(statement);
        }
        return flattened;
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

    private record Endpoint(Table table, Column column, SppParameter argument, String keyProperty, String balanceProperty) {
        String key() throws CompilationException { return receiver() + ".get" + upper(keyProperty) + "()"; }
        String receiver() throws CompilationException { return variable(argument.getName()); }
        String path() { return argument.getName() + "." + balanceProperty; }
        String mapper() { return table.variable(); }
        String attribute() { return table.model().getName() + "." + column.property(); }
    }

    private Endpoint endpoint(SppServiceCall call, Reference reference) throws CompilationException {
        var formals = call.getCallee().getServiceBody().getSppLocalVarList();
        String[] path = reference.getValue().split("\\.");
        if (path.length == 2) {
            for (int index = 0; index < formals.size(); index++) {
                if (!formals.get(index).getName().equals(path[0])) continue;
                var argument = call.getSppParameterList().get(index);
                if (!(argument.getType() instanceof SppClass type) || argument.getArrayDimension() != 0) break;
                var table = tables.get(type.getName());
                String balanceProperty = path[1];
                if (table == null) {
                    var player = SharedPlayerBinding.player(domain, type);
                    table = tables.get(player.getName());
                    if (table == null || table.model() != player) break;
                    var binding = SharedPlayerBinding.resolve(domain, player, type);
                    if (binding == null || binding.projection() != null) break;
                    String playerBalance = binding.fields().get(balanceProperty);
                    String playerKey = table.key().property();
                    var keys = binding.fields().entrySet().stream()
                            .filter(entry -> entry.getValue().equals(playerKey)).map(Map.Entry::getKey).toList();
                    var column = playerBalance == null ? null : table.column(playerBalance);
                    if (keys.size() == 1 && column != null && column.field().isQuantum() && column.type().startsWith("DECIMAL("))
                        return new Endpoint(table, column, argument, keys.getFirst(), balanceProperty);
                    break;
                }
                var column = table.column(balanceProperty);
                if (column != null && column.field().isQuantum() && column.type().startsWith("DECIMAL("))
                    return new Endpoint(table, column, argument, table.key().property(), balanceProperty);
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
        var aliases = new LinkedHashMap<String, String>();
        var formals = atomic.getServiceBody().getSppLocalVarList();
        for (int index = 0; index < formals.size(); index++)
            aliases.put(formals.get(index).getName(), call.getSppParameterList().get(index).getName());
        var expressions = new SpringExpressions(atomic, aliases);
        String amount = expressions.decimal(transfer.amount());
        var dimensions = NumericBinding.dimensions(source.column().field().getDeclaredNumericSpecification());
        boolean jdbcQuantum = domain.getRuleBlock().getAppQuantumStoreAdapters().stream()
                .anyMatch(adapter -> Set.of("jdbcQuantum", "jdbc-quantum").contains(adapter.getAdapterName()));
        if (dimensions == null || jdbcQuantum && dimensions[1] > 12)
            throw unsupported("transfer column outside local JDBC quantum store scale in " + atomic.getFuncName());
        int tableOrder = source.table().name().compareTo(destination.table().name());
        if (tableOrder == 0) {
            String keyType = javaType(source.table().key().field());
            line(java, 2, "int $rowOrder = java.util.Comparator.nullsFirst(java.util.Comparator.<" + keyType
                    + ">naturalOrder()).compare(" + source.key() + ", " + destination.key() + ");");
            String model = source.table().model().getName();
            line(java, 2, model + " $sourceRow;");
            line(java, 2, model + " $destinationRow;");
            line(java, 2, "if ($rowOrder <= 0) {");
            lockBalance(java, 3, source, "$sourceRow", false);
            lockBalance(java, 3, destination, "$destinationRow", false);
            line(java, 2, "} else {");
            lockBalance(java, 3, destination, "$destinationRow", false);
            lockBalance(java, 3, source, "$sourceRow", false);
            line(java, 2, "}");
        } else if (tableOrder < 0) {
            lockBalance(java, 2, source, "$sourceRow", true);
            lockBalance(java, 2, destination, "$destinationRow", true);
        } else {
            lockBalance(java, 2, destination, "$destinationRow", true);
            lockBalance(java, 2, source, "$sourceRow", true);
        }
        hydrateBalance(java, source, "$sourceRow", jdbcQuantum);
        hydrateBalance(java, destination, "$destinationRow", jdbcQuantum);
        line(java, 2, "var $stagedAmount = " + amount + ";");
        rejectIf(java, 2, "$stagedAmount == null || $stagedAmount.signum() < 0", "QUANTUM_TRANSFER_INVALID_AMOUNT");
        if (tableOrder == 0 && source.column() == destination.column()) {
            if (atomic.usesBoundTransferEndpoints() || atomic.usesQuantumParticipantGraph())
                throw unsupported("aggregated transfer to a possibly identical endpoint in " + atomic.getFuncName());
            line(java, 2, "if ($rowOrder == 0) {");
            line(java, 3, "throw BusinessException.executionFailure("
                    + quote("QUANTUM_SELF_TRANSFER: both endpoints resolve to the same quantum position") + ");");
            line(java, 2, "}");
        }
        line(java, 2, "var $transferAmount = $stagedAmount.setScale(" + dimensions[1] + ", RoundingMode.UNNECESSARY);");
        var bounds = new LinkedHashMap<String, QuantumCallBound>();
        for (var bound : call.getQuantumBounds()) {
            if (bound.perMemberMinimum || bound.perMemberMaximum || bounds.putIfAbsent(bound.path, bound) != null)
                throw unsupported("collection or repeated transfer bound in " + scenario.getFuncName());
        }
        var sourceBound = bounds.get(source.path());
        var destinationBound = bounds.get(destination.path());
        bounds.remove(source.path());
        bounds.remove(destination.path());
        if (!bounds.isEmpty()) throw unsupported("bound on a fact outside the transfer in " + scenario.getFuncName());
        emitMovement(java, source, sourceBound, scenario, true);
        emitMovement(java, destination, destinationBound, scenario, false);
        transferSources.add(source.table());
        project.useTransferJournal();
        line(java, 2, "if ($transferAmount.signum() != 0) {");
        line(java, 3, source.mapper() + ".recordTransfer(" + quote(source.attribute()) + ", " + source.key() + ".toString(),");
        line(java, 4, quote(destination.attribute()) + ", " + destination.key() + ".toString(), $transferAmount.toPlainString());");
        line(java, 2, "}");
        line(java, 2, setter(source, getter("$sourceRow", source.column()) + ".subtract($transferAmount)"));
        line(java, 2, setter(destination, getter("$destinationRow", destination.column()) + ".add($transferAmount)"));
    }

    private static void lockBalance(StringBuilder java, int depth, Endpoint endpoint, String row, boolean declare)
            throws CompilationException {
        line(java, depth, (declare ? "var " : "") + row + " = " + endpoint.mapper() + ".findForUpdate(" + endpoint.key() + ");");
    }

    private void hydrateBalance(StringBuilder java, Endpoint endpoint, String row, boolean jdbcQuantum) throws CompilationException {
        rejectIf(java, 2, row + " == null", "PERSISTENCE_NOT_FOUND");
        // The native JDBC quantum store exposes its DECIMAL(38,12) read image on rejection.
        String balance = getter(row, endpoint.column());
        line(java, 2, setter(endpoint, jdbcQuantum ? balance + ".setScale(12, RoundingMode.UNNECESSARY)" : balance));
    }

    private static String setter(Endpoint endpoint, String value) throws CompilationException {
        return endpoint.receiver() + ".set" + upper(endpoint.balanceProperty()) + "(" + value + ");";
    }

    private void emitMovement(StringBuilder java, Endpoint endpoint, QuantumCallBound bound, SppScenario scenario, boolean debit)
            throws CompilationException {
        var expressions = new SpringExpressions(scenario, Map.of());
        String minimum = expressions.bound(bound == null ? null : bound.minimum);
        String maximum = expressions.bound(bound == null ? null : bound.maximum);
        rejectIf(java, 2, endpoint.mapper() + "." + movement(endpoint.column(), debit) + "(" + endpoint.key()
                + ", $transferAmount, " + minimum + ", " + maximum + ") != 1", "QUANTUM_BOUND_REJECTED");
    }

    private void emitAtomic(StringBuilder java, SppService atomic) throws CompilationException {
        var expressions = new SpringExpressions(atomic, Map.of());
        var body = atomic.getDeclaredJavaStatements();
        if (body == null || body.isEmpty()) throw unsupported("external or empty atomic " + atomic.getFuncName());
        java.append('\n');
        line(java, 1, "private static void " + identifier(atomic.getFuncName())
                + "(" + signature(atomic.getServiceBody().getSppLocalVarList()) + ") {");
        emitAtomicStatements(java, 2, atomic, expressions, body);
        line(java, 1, "}");
    }

    private void emitAtomicStatements(StringBuilder java, int depth, SppService atomic, SpringExpressions expressions,
                                      List<IJavaStatement> body) throws CompilationException {
        for (var statement : body) {
            if (statement instanceof RequireStatement require && atomic.getServiceType() == check) {
                if (!(require.getRejectionCode() instanceof EnumValue code) || require.isQuantumConstraint())
                    throw unsupported("dynamic or quantum rejection code in " + atomic.getFuncName());
                rejectIf(java, depth, "!(" + expressions.condition(require.getCondition()) + ")", code.getValue());
            } else if (statement instanceof AssignExpression assignment && atomic.getServiceType() == calculate) {
                line(java, depth, expressions.assignment(assignment));
            } else if (statement instanceof CalculationRule rule) {
                line(java, depth, "if (" + expressions.condition(rule.getCondition()) + ") {");
                emitAtomicStatements(java, depth + 1, atomic, expressions, rule.getWhenTrue());
                if (!rule.getWhenFalse().isEmpty()) {
                    line(java, depth, "} else {");
                    emitAtomicStatements(java, depth + 1, atomic, expressions, rule.getWhenFalse());
                }
                line(java, depth, "}");
            } else if (statement instanceof CalculationControl control && control.kind == CalculationControl.Kind.LOCAL) {
                if (!control.body.isEmpty()) throw unsupported("compound local declaration in " + atomic.getFuncName());
                line(java, depth, javaType(control.local) + " $local_" + identifier(control.local.getName())
                        + " = " + expressions.assignedValue(control.local, control.condition) + ";");
            } else if (statement instanceof CalculationControl control && control.kind == CalculationControl.Kind.BLOCK
                    && control.appendTarget == null) {
                line(java, depth, "{");
                emitAtomicStatements(java, depth + 1, atomic, expressions, control.body);
                line(java, depth, "}");
            } else if (statement instanceof CalculationControl control && control.kind == CalculationControl.Kind.EACH
                    && control.local.getType() == control.condition.getReturnType()) {
                line(java, depth, "for (var $local_" + identifier(control.local.getName()) + " : SppCollections.iterable("
                        + expressions.value(control.condition) + ")) {");
                emitAtomicStatements(java, depth + 1, atomic, expressions, control.body);
                line(java, depth, "}");
            } else {
                throw unsupported("atomic statement " + statement.getClass().getSimpleName() + " in " + atomic.getFuncName());
            }
        }
    }

    private void emitPrefab(StringBuilder java, SppPrefab prefab) throws CompilationException {
        var parameters = new ArrayList<String>();
        for (var parameter : prefab.getParameters())
            parameters.add("BigDecimal " + identifier(parameter.name()));
        var context = new SppService(prefab.getName());
        context.setFuncName(prefab.getName());
        context.setDeclaringDomain(domain);
        java.append('\n');
        line(java, 1, "private static BigDecimal $prefab_" + identifier(prefab.getName())
                + "(" + String.join(", ", parameters) + ") {");
        line(java, 2, "return " + SpringExpressions.prefabBody(context, prefab) + ";");
        line(java, 1, "}");
    }

    String route(String scenario) {
        return project.qualifiesRoutes() ? domain.getName() + "." + scenario : scenario;
    }

    record WebBinding(SppParameter participant, SppField field) { }

    InterfaceDeclarations.Operation webOperation(String name) {
        return scenarios.stream().filter(scenario -> scenario.getFuncName().equals(name)).findFirst()
                .map(InterfaceDeclarations::operation).orElse(null);
    }

    String webPath(String name, InterfaceDeclarations.Operation operation) {
        return operation == null ? "/api/" + route(name) : "/" + domain.getName() + "/" + operation.path();
    }

    WebBinding webBinding(String scenario, String participant, String field) throws CompilationException {
        var service = scenarios.stream().filter(unit -> unit.getFuncName().equals(scenario)).findFirst().orElseThrow();
        for (var parameter : service.getServiceBody().getSppLocalVarList()) {
            if (parameter.getArrayDimension() == 0 && parameter.getType() instanceof SppClass model
                    && (parameter.getParticipantWireName().equalsIgnoreCase(participant) || model.getName().equals(participant))) {
                var member = model.getField(field);
                if (member != null) return new WebBinding(parameter, member);
            }
        }
        throw unsupported("nested or unknown REST projection " + participant + "." + field + " on " + scenario);
    }

    int emitTest(java.nio.file.Path path, com.servpp.lang.antlr.SppTestParser.SuiteContext suite, int index)
            throws IOException, CompilationException {
        return new SpringTestEmitter(project, this, domain, pkg, tables).emit(path, suite, index);
    }

    private void emitWeb() throws IOException, CompilationException {
        String controller = upper(domain.getName()) + "Controller";
        var exposed = new HashSet<>(domain.getRuleBlock().getWebServiceNames());
        boolean usesProjection = exposed.stream().anyMatch(name -> webOperation(name) != null);
        var java = new StringBuilder("import " + project.basePackage() + ".BusinessException;\n\n").append("""
                import org.springframework.web.bind.annotation.PostMapping;
                import org.springframework.web.bind.annotation.RequestBody;
                import org.springframework.web.bind.annotation.RestController;
                """);
        if (usesProjection) java.append("""
                import com.fasterxml.jackson.databind.JsonNode;
                import com.fasterxml.jackson.databind.ObjectMapper;
                import org.springframework.http.ResponseEntity;
                import org.springframework.web.bind.annotation.PathVariable;
                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.RequestMethod;
                import org.springframework.web.bind.annotation.RequestParam;
                """);
        java.append("\n@RestController\npublic class ").append(controller).append(" {\n");
        line(java, 1, "private final " + serviceName + " service;");
        if (usesProjection) line(java, 1, "private final ObjectMapper json;");
        java.append('\n');
        line(java, 1, "public " + controller + "(" + serviceName + " service" + (usesProjection ? ", ObjectMapper json" : "") + ") {");
        line(java, 2, "this.service = service;");
        if (usesProjection) line(java, 2, "this.json = json;");
        line(java, 1, "}");
        java.append('\n');
        line(java, 1, "public record Result(String technicalStatus) { }");
        line(java, 1, "public record Response<T>(T participants, Result result, boolean replayed) { }");
        for (var scenario : scenarios) {
            String name = scenario.getFuncName();
            if (!exposed.remove(name)) continue;
            String request = serviceName + "." + upper(name) + "Request";
            var operation = webOperation(name);
            if (operation != null) {
                emitProjectedEndpoint(java, scenario, request, operation);
                continue;
            }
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
    }

    private void emitStartup() throws IOException, CompilationException {
        var names = domain.getRuleBlock().getWebStartupNames();
        if (names.isEmpty()) return;
        String type = upper(domain.getName()) + "Startup";
        var java = new StringBuilder("""
                import org.springframework.boot.ApplicationArguments;
                import org.springframework.boot.ApplicationRunner;
                import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
                import org.springframework.core.annotation.Order;
                import org.springframework.stereotype.Component;

                @Component
                @ConditionalOnProperty(name = "spp.web-startup.enabled", matchIfMissing = true)
                """);
        line(java, 0, "@Order(" + project.startupOrder(domain.getName()) + ")");
        line(java, 0, "public class " + type + " implements ApplicationRunner {");
        line(java, 1, "private final " + serviceName + " service;");
        line(java, 1, "public " + type + "(" + serviceName + " service) { this.service = service; }");
        line(java, 1, "@Override");
        line(java, 1, "public void run(ApplicationArguments args) {");
        for (String name : names) {
            var scenario = scenarios.stream().filter(candidate -> candidate.getFuncName().equals(name)).findFirst()
                    .orElseThrow(() -> unsupported("APP startup target " + name));
            var arguments = new ArrayList<String>();
            for (var parameter : scenario.getServiceBody().getSppLocalVarList()) {
                if (parameter.isParticipantCollection()) arguments.add("new java.util.ArrayList<>()");
                else if (parameter.getArrayDimension() == 0 && parameter.getType() instanceof SppClass model && model.getType() != null)
                    arguments.add("new " + javaType(parameter) + "()");
                else throw unsupported("non-participant APP startup parameter on " + name);
            }
            line(java, 2, "service." + name + "(" + String.join(", ", arguments) + ");");
        }
        line(java, 1, "}");
        line(java, 0, "}");
        project.javaFile(pkg, type, java.toString());
    }

    private void emitProjectedEndpoint(StringBuilder java, SppScenario scenario, String request,
                                       InterfaceDeclarations.Operation operation) throws CompilationException {
        String name = scenario.getFuncName();
        if (operation.path() == null || !operation.hasRequestMapping())
            throw unsupported("REST declaration without an explicit path and request mapping on " + name);
        String method = Objects.toString(operation.method(), "PUT");
        java.append('\n');
        line(java, 1, "@RequestMapping(method = RequestMethod." + method + ", path = " + quote(webPath(name, operation)) + ")");
        line(java, 1, "public ResponseEntity<?> " + name + "(@PathVariable java.util.Map<String, String> path,");
        line(java, 2, "@RequestParam java.util.Map<String, String> query, @RequestBody(required = false) JsonNode body) {");
        line(java, 2, "try {");
        var parameters = scenario.getServiceBody().getSppLocalVarList();
        for (var parameter : parameters) {
            if (!(parameter.getType() instanceof SppClass model) || model.getType() == null || parameter.getArrayDimension() != 0)
                throw unsupported("collection or scalar REST participant on " + name);
            line(java, 3, "var $" + variable(parameter.getName()) + " = new " + javaType(parameter) + "();");
        }
        int nextValue = 0;
        for (var input : operation.request()) {
            var target = webBinding(name, input.participant(), input.field());
            var type = target.field();
            if (type.getArrayDimension() != 0 || type.getType() instanceof SppClass model && model.getType() != null)
                throw unsupported("structured REST field " + input.field() + " on " + name);
            String value = "$value" + nextValue++;
            String source = switch (input.kind()) {
                case "body" -> "body == null ? null : body.at(" + quote(jsonPointer(input.name())) + ")";
                case "path", "query" -> "json.getNodeFactory().textNode(" + input.kind() + ".get(" + quote(input.name()) + "))";
                case "generate" -> "json.getNodeFactory().textNode(java.util.UUID.randomUUID().toString())";
                default -> throw unsupported("REST input source " + input.kind() + " on " + name);
            };
            line(java, 3, "var " + value + " = " + source + ";");
            line(java, 3, "if (" + value + " != null && !" + value + ".isNull() && !" + value + ".isMissingNode()) {");
            line(java, 4, "$" + variable(target.participant().getName()) + ".set" + upper(type.getName()) + "(json.treeToValue("
                    + value + ", " + qualifiedType(type) + ".class));");
            line(java, 3, "}");
        }
        var arguments = new ArrayList<String>();
        for (var parameter : parameters) arguments.add("$" + variable(parameter.getName()));
        line(java, 3, "var result = service." + name + "(" + String.join(", ", arguments) + ");");
        if (operation.response().isEmpty()) {
            line(java, 3, "return ResponseEntity.ok(result);");
        } else {
            line(java, 3, "var response = json.createObjectNode();");
            for (var output : operation.response()) {
                var source = webBinding(name, output.participant(), output.field());
                String read = "result." + identifier(source.participant().getParticipantWireName())
                        + "().get" + upper(source.field().getName()) + "()";
                int lastDot = output.wireName().lastIndexOf('.');
                String target = lastDot < 0 ? "response"
                        : "response.withObject(" + quote(jsonPointer(output.wireName().substring(0, lastDot))) + ")";
                line(java, 3, target + ".set(" + quote(output.wireName().substring(lastDot + 1)) + ", json.valueToTree(" + read + "));");
            }
            line(java, 3, "return ResponseEntity.ok(response);");
        }
        line(java, 2, "} catch (BusinessException rejected) {");
        var statuses = InterfaceDeclarations.rejectionStatuses(domain);
        int fallback = Objects.requireNonNullElse(InterfaceDeclarations.fallbackStatus(domain), 400);
        line(java, 3, "String code = rejected.getMessage();");
        if (statuses.isEmpty()) {
            line(java, 3, "int status = " + fallback + ";");
        } else {
            line(java, 3, "int status = switch (code) {");
            for (var status : statuses.entrySet()) line(java, 4, "case " + quote(status.getKey()) + " -> " + status.getValue() + ";");
            line(java, 4, "default -> " + fallback + ";");
            line(java, 3, "};");
        }
        line(java, 3, "return ResponseEntity.status(status).body(java.util.Map.of(\"code\", code, \"message\", \"Business rejection \" + code));");
        line(java, 2, "} catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {");
        line(java, 3, "return ResponseEntity.badRequest().body(java.util.Map.of(\"code\", \"MALFORMED_REQUEST\", \"message\",");
        line(java, 4, "\"Request does not fit the declared fields: \" + invalid.getMessage()));");
        line(java, 2, "}");
        line(java, 1, "}");
    }

    static String jsonPointer(String dotted) {
        return "/" + dotted.replace("~", "~0").replace("/", "~1").replace('.', '/');
    }

    private static String qualifiedType(SppParameter field) throws CompilationException {
        return switch (javaType(field)) {
            case "BigDecimal" -> "java.math.BigDecimal";
            case "LocalDate" -> "java.time.LocalDate";
            default -> javaType(field);
        };
    }

    private static String quote(String value) {
        return EnumValue.javaLiteral(value);
    }

    private void rejectIf(StringBuilder java, int depth, String condition, String code) {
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
