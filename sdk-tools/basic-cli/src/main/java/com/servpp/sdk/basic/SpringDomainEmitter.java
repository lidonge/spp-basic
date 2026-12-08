package com.servpp.sdk.basic;

import com.servpp.lang.models.*;
import com.servpp.lang.models.app.AppHeader;
import com.servpp.lang.models.app.AppTable;
import com.servpp.lang.models.app.InterfaceDeclarations;
import com.servpp.lang.models.app.LocalServiceBinding;
import com.servpp.lang.models.app.NumericBinding;
import com.servpp.lang.models.app.ReplyFormats;
import com.servpp.lang.models.app.RepositoryHydrationRule;
import com.servpp.lang.models.app.expr.*;
import com.servpp.sdk.CompilationException;

import javax.lang.model.SourceVersion;
import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.servpp.lang.general.IConstance.ScenarioType.serial;
import static com.servpp.lang.general.IConstance.ScenarioType.parallel;
import static com.servpp.lang.general.IConstance.ServiceType.*;
import static com.servpp.sdk.basic.SpringProjectEmitter.unsupported;

final class SpringDomainEmitter {
    private static final String REVISION_COLUMN = "\"SPP_REVISION\"";
    private static final String INVOCATION_TRACE_TYPE = "com.servpp.service.technical.InvocationTraceService";
    private final SpringProjectEmitter project;
    private final SppDomain domain;
    private final String pkg;
    private final String serviceName;
    private final List<SppScenario> scenarios;
    private final Map<String, Table> tables = new LinkedHashMap<>();
    private final Map<SppService, RepositoryQuery> repositoryQueries = new LinkedHashMap<>();
    private final Set<Table> transferSources = new HashSet<>();
    private final LinkedHashSet<SppService> atomics = new LinkedHashSet<>();
    private final Set<AppHeader> inputHeaders = new LinkedHashSet<>();
    private final Map<String, String> localServices = new TreeMap<>();
    private boolean usesTransactionBoundary;
    private boolean usesInvocationTrace;
    private boolean needsObjectMapper;
    private int queryOrdinal;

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
            project.lower(domain.getName() + " table " + appTable.getName(), () -> {
                var table = table(appTable);
                if (!physicalTables.add(table.name()))
                    throw unsupported("multiple bindings for physical table " + table.name());
                if (tables.putIfAbsent(table.model().getName(), table) != null)
                    throw unsupported("multiple tables for " + table.model().getName());
            });
        }

        var members = new StringBuilder();
        for (var scenario : scenarios)
            project.lower(domain.getName() + "." + scenario.getFuncName(), () -> emitScenario(members, scenario));
        for (var unit : new TreeMap<>(domain.getMapsOfClass()).values()) {
            if (unit instanceof SppService provider && unit.isReal()
                    && project.isLocalProvider(domain.getName(), provider.getFuncName())) {
                project.lower(domain.getName() + "." + provider.getFuncName(), () -> {
                    if (provider.isDeclaredQuantumService())
                        emitTransferProvider(members, provider);
                    else if (provider.hasBusinessImplementation() && Set.of(calculate, check).contains(provider.getServiceType()))
                        atomics.add(provider);
                    else if (provider.isImplicitParticipantCrud() && !provider.hasLocalServiceBinding())
                        emitCrudProvider(members, provider);
                    else throw unsupported("APP local provider " + provider.getFuncName() + " with "
                            + provider.getServiceType() + " binding");
                });
            }
        }
        var emittedAtomics = new HashSet<SppService>();
        while (!atomics.isEmpty()) {
            var atomic = atomics.removeFirst();
            if (emittedAtomics.add(atomic))
                project.lower(domain.getName() + "." + atomic.getFuncName(), () -> emitAtomic(members, atomic));
        }
        for (var prefab : domain.getPrefabs())
            project.lower(domain.getName() + "." + prefab.getName(), () -> emitPrefab(members, prefab));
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
        var dependencies = new LinkedHashMap<String, String>();
        if (usesTransactionBoundary) {
            dependencies.put("$transactions", project.basePackage() + ".SourceTransactions");
            project.useSourceTransactions();
        }
        if (usesInvocationTrace) {
            dependencies.put("$invocationTrace", project.basePackage() + ".InvocationTrace");
            project.useInvocationTrace();
        }
        if (needsObjectMapper) dependencies.put("$providerJson", "com.fasterxml.jackson.databind.ObjectMapper");
        dependencies.putAll(localServices);
        for (var table : tables.values()) {
            dependencies.put(table.variable(), table.mapper());
        }
        dependencies.forEach((variable, type) -> line(service, 1, "private final " + type + " " + variable + ";"));
        if (!dependencies.isEmpty()) {
            service.append('\n');
            line(service, 1, "public " + serviceName + "(" + dependencies.entrySet().stream()
                    .map(entry -> entry.getValue() + " " + entry.getKey()).collect(Collectors.joining(", ")) + ") {");
            dependencies.keySet().forEach(variable -> line(service, 2, "this." + variable + " = " + variable + ";"));
            line(service, 1, "}");
        }
        project.javaFile(pkg, serviceName, service.append(members).append("}\n").toString());
        for (var unit : new TreeMap<>(domain.getMapsOfClass()).values()) {
            if (unit instanceof SppClass model && !(unit instanceof SppService)
                    && model.isReal() && !model.isSystemBuiltin() && model.getType() != null)
                project.lower(domain.getName() + "." + model.getName(), () -> emitModel(model));
            if (unit instanceof SppEnum enumeration && enumeration.isReal())
                project.lower(domain.getName() + "." + enumeration.getName(), () -> emitEnum(enumeration));
        }
        for (var table : tables.values())
            project.lower(domain.getName() + "." + table.name(), () -> emitMapper(table, schema));
        if (members.indexOf("SppMath.") >= 0) project.helper(pkg, "SppMath");
        if (members.indexOf("SppDates.") >= 0) project.helper(pkg, "SppDates");
        boolean usesCollections = members.indexOf("SppCollections.") >= 0;
        if (usesCollections) project.helper(pkg, "SppCollections");
        if (members.indexOf("SppParticipants.") >= 0 || usesCollections)
            project.helper(pkg, "SppParticipants");
        if (members.indexOf("NumberService.") >= 0) project.helper(pkg, "NumberService");
        for (var header : inputHeaders)
            project.lower(domain.getName() + "." + header.getName(), () -> emitInputHeader(header));
        project.lower(domain.getName() + " web", this::emitWeb);
        project.lower(domain.getName() + " startup", this::emitStartup);
    }

    private void validateDomain() throws CompilationException {
        var rules = domain.getRuleBlock();
        reportIf(!rules.getForms().isEmpty(), "APP record forms");
        reportIf(!rules.getRolePlays().isEmpty(), "APP role provider play");
        reportIf(!rules.getDomainRoutes().isEmpty(), "APP remote domain routes");
        reportIf(!rules.getSchedules().isEmpty() || !rules.getPushdowns().isEmpty() || !rules.getPushGroups().isEmpty(),
                "APP schedules, push groups, or pushdown");
        reportIf(!rules.getBlankPolicies().isEmpty() || rules.getStringCollation() == com.servpp.lang.models.app.StringCollation.EBCDIC,
                "explicit BLANK and string collation policies");
        boolean explicitDistributed = rules.getDeploymentEnvironments().values().stream()
                .map(environments -> environments.get(rules.getDeploymentEnvironment()))
                .filter(Objects::nonNull).map(e -> Objects.toString(e.getTransactionMode(), ""))
                .anyMatch(Set.of("AT", "XA", "TCC", "SAGA")::contains);
        reportIf(explicitDistributed || (!rules.getAllTables().isEmpty()
                        && Set.of("AT", "XA", "TCC", "SAGA").contains(Objects.toString(rules.getDeploymentTransactionMode(), ""))),
                "distributed APP transaction mode " + rules.getDeploymentTransactionMode());
        for (var unit : domain.getMapsOfClass().values()) {
            if (unit instanceof SppClass model)
                reportIf(model.getRetireCondition() != null, "retirement rules on " + model.getName());
            if (unit instanceof SppService service && unit.isReal())
                project.lower(domain.getName() + "." + service.getFuncName(), () -> validateBinding(service));
        }
    }

    private void reportIf(boolean condition, String construct) throws CompilationException {
        if (condition) project.reportUnsupported(domain.getName(), unsupported(construct));
    }

    private void validateBinding(SppService service) throws CompilationException {
        var scope = service.getScopeItem();
        for (var binding : service.getTechnicalBindings()) {
            if (!INVOCATION_TRACE_TYPE.equals(binding.implementation().className())
                    || !Set.of("before", "after", "failure").contains(binding.phase())
                    || binding.implementation().configuration().keySet().stream().anyMatch(key -> !key.equals("logger")))
                throw unsupported("APP technical service " + binding.name() + " (" + binding.phase() + ") on "
                        + service.getFuncName());
        }
        if (scope == null) return;
        for (var number : scope.getBusinessNumbers()) {
            var target = number.target();
            var model = service.getImplicitCrudTarget();
            var parameters = service.getServiceBody().getSppLocalVarList();
            var field = model == null ? null : model.getField(target.getObjectIdPath());
            if (!service.isImplicitParticipantCrud() || !"insert".equals(service.getPersistenceOperation())
                    || parameters.size() != 1 || target.argumentIndex() != 0
                    || parameters.getFirst().getType() != model || parameters.getFirst().getArrayDimension() > 1
                    || !model.getName().equals(target.getObjectType())
                    || field == null || field.getArrayDimension() != 0 || !"String".equals(field.getType().getName()))
                throw unsupported("APP business numbering for " + target.objectPath() + " on " + service.getFuncName());
        }
        if (scope.isImplicitDefaultBinding()) return;
        if (!service.isImplicitParticipantCrud() && !scope.getRepositoryHydrationRules().isEmpty()
                && !isRepositoryQuery(service)) {
            var hydration = scope.getRepositoryHydrationRules().getFirst();
            String keys = hydration.keyTargets().stream().map(RepositoryHydrationRule.KeyTarget::repositoryObjectPath)
                    .collect(Collectors.joining(", "));
            throw unsupported("APP repository hydration " + hydration.sourceHint() + " on " + service.getFuncName()
                    + " using " + keys);
        }
        String location = " on " + service.getFuncName();
        reportIf(!scope.isLocal() || scope.isAsync(), "remote or asynchronous APP scope" + location);
        reportIf(scope.hasQueryBindings() || !scope.getPendingRepositoryQueries().isEmpty(), "custom APP query binding" + location);
        reportIf(!scope.getIdempotencyKeyPaths().isEmpty(), "APP request idempotency or duplicate policy" + location);
        reportIf(scope.isBusinessManagedIdempotency(), "APP business-managed idempotency" + location);
        reportIf(!scope.getCompensationServiceNames().isEmpty() || !scope.getRemoteCompensationServiceNames().isEmpty(),
                "APP compensation binding" + location);
        reportIf(!scope.getTccReservationRules().isEmpty(), "APP TCC reservation" + location);
        reportIf(!scope.getPersistenceVersions().isEmpty(), "explicit APP persistence versioning" + location);
        reportIf(!scope.getObjectSnapshotRules().isEmpty(), "APP object snapshot rule" + location);
        reportIf(!scope.getRecordValues().isEmpty(), "APP record-level value producer" + location);
        reportIf(!service.isImplicitParticipantCrud() && !scope.getPersistenceRules().isEmpty(),
                "explicit APP persistence rule" + location);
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

    private static AppHeader inputHeader(SppService service) {
        var scope = service.getScopeItem();
        return scope == null || scope.getScopeDefine() == null ? null : scope.getScopeDefine().getIn();
    }

    private static boolean hasOutputHeader(SppService service) {
        return !"null".equals(service.getScopeOutputHeaderNameLiteral());
    }

    private void emitInputHeader(AppHeader header) throws IOException, CompilationException {
        if (!header.getExtendsHeaders().isEmpty()) throw unsupported("inherited APP input header " + header.getName());
        var components = new ArrayList<String>();
        var ingress = new ArrayList<String>();
        for (var field : header.getSppExtendFields()) {
            String name = identifier(field.getName());
            if (!header.isStringField(field) || field.getArrayDimension() != 0
                    || field.isNotNull() || field.getDefaultValue() != null)
                throw unsupported("APP input header field " + header.getName() + "." + name);
            components.add("String " + name);
            ingress.add(switch (name) {
                case "callerId" -> "context.callerId()";
                case "requestSerialNumber" -> "context.requestSerialNumber()";
                case "callMode" -> "\"REMOTE\"";
                case "callOrigin" -> "\"USER\"";
                default -> name.equals(header.getPreferredUniqueIdempotencyFieldName())
                        ? "context.uniqueKey(supplied." + name + ", service)" : "supplied." + name;
            });
        }
        String name = upper(identifier(header.getName()));
        var java = new StringBuilder("import ").append(project.basePackage()).append(".WebCallContext;\n\n");
        line(java, 0, "public record " + name + "(" + String.join(", ", components) + ") {");
        line(java, 1, "static " + name + " forWeb(" + name + " supplied, WebCallContext context, String service) {");
        line(java, 2, "if (supplied == null) supplied = new " + name + "("
                + String.join(", ", Collections.nCopies(components.size(), "null")) + ");");
        line(java, 2, "return new " + name + "(" + String.join(", ", ingress) + ");");
        line(java, 1, "}");
        line(java, 0, "}");
        project.javaFile(pkg, name, java.toString());
        project.useWebCallContext();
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
        var table = tables.get(model.getName());
        if (table != null && table.hasRevision()) {
            line(java, 1, "private String sppRevision;");
            java.append('\n');
            line(java, 1, "@com.fasterxml.jackson.annotation.JsonIgnore");
            line(java, 1, "public String getSppRevision() { return sppRevision; }");
            line(java, 1, "public void setSppRevision(String sppRevision) { this.sppRevision = sppRevision; }");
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
        var declarations = new ArrayList<String>();
        var cases = new ArrayList<String>();
        boolean wireCodes = customWireCodes(enumeration);
        for (var item : enumeration.getItems()) {
            if (item.getFallback() != null)
                throw unsupported("enum wire fallback in " + enumeration.getName());
            String member = identifier(item.getName());
            declarations.add(member + (wireCodes ? "(" + quote(item.getWireValue()) + ")" : ""));
            cases.add("            case " + item.getWireValues().stream().map(SpringDomainEmitter::quote)
                    .collect(Collectors.joining(", ")) + " -> " + member + ";");
        }
        String name = identifier(enumeration.getName());
        String members = "    " + String.join(",\n    ", declarations);
        if (!wireCodes) {
            project.javaFile(pkg, name, "public enum " + name + " {\n" + members + "\n}\n");
            return;
        }
        project.javaFile(pkg, name, """
                public enum %s {
                %s;

                    private final String code;

                    %s(String code) {
                        this.code = code;
                    }

                    @com.fasterxml.jackson.annotation.JsonValue
                    public String code() {
                        return code;
                    }

                    @com.fasterxml.jackson.annotation.JsonCreator
                    public static %s fromCode(String code) {
                        if (code == null) return null;
                        return switch (code) {
                %s
                            default -> throw new IllegalArgumentException("Unknown %s code " + code);
                        };
                    }

                    public static final class CodeHandler extends org.apache.ibatis.type.BaseTypeHandler<%s> {
                        @Override
                        public void setNonNullParameter(java.sql.PreparedStatement statement, int index, %s value,
                                                        org.apache.ibatis.type.JdbcType jdbcType) throws java.sql.SQLException {
                            statement.setString(index, value.code());
                        }

                        @Override
                        public %s getNullableResult(java.sql.ResultSet result, String column) throws java.sql.SQLException {
                            return fromCode(result.getString(column));
                        }

                        @Override
                        public %s getNullableResult(java.sql.ResultSet result, int column) throws java.sql.SQLException {
                            return fromCode(result.getString(column));
                        }

                        @Override
                        public %s getNullableResult(java.sql.CallableStatement result, int column) throws java.sql.SQLException {
                            return fromCode(result.getString(column));
                        }
                    }
                }
                """.formatted(name, members, name, name, String.join("\n", cases), name, name, name, name, name, name));
    }

    private static boolean customWireCodes(SppEnum enumeration) {
        return enumeration.getItems().stream().anyMatch(item -> !item.getWireValues().equals(List.of(item.getName())));
    }

    record Column(SppField field, String property, String name, String type, boolean required) {
        Column(SppField field, String name, String type, boolean required) {
            this(field, field.getName(), name, type, required);
        }
    }

    private String parameter(Column column, String property) {
        String handler = columnHandler(column);
        return "#{" + property + (handler == null ? "" : ",jdbcType=VARCHAR,typeHandler=" + handler) + "}";
    }

    private String columnHandler(Column column) {
        if (snapshotColumn(column)) return pkg + "." + snapshotHandler(column);
        return column.field().getType() instanceof SppEnum enumeration && customWireCodes(enumeration)
                ? pkg + "." + enumeration.getName() + "$CodeHandler" : null;
    }

    private static boolean snapshotColumn(Column column) {
        return column.type().equals("TEXT") && column.field().getType() instanceof SppClass;
    }

    private static String snapshotHandler(Column column) {
        return column.field().getType().getName() + (column.field().isParticipantCollection() ? "$List" : "") + "JsonHandler";
    }

    private record Index(String name, boolean unique, List<String> columns) { }

    private record InlinePerformer(String property, String type, String column) {
        String handler() { return type + "JsonHandler"; }
    }

    private record ForeignKey(String property, String targetModel, String targetKey, Column column) { }

    record Table(SppClass model, String name, List<Column> columns, List<Column> keys, List<Index> indexes,
                 InlinePerformer performer, List<ForeignKey> foreignKeys) {
        String mapper() { return model.getName() + "Mapper"; }
        String variable() { return lower(mapper()); }
        Column column(String property) { return columns.stream().filter(c -> c.property().equals(property)).findFirst().orElse(null); }
        Column key() { return keys.getFirst(); }
        List<Column> ordinary() { return columns.stream().filter(c -> !c.field().isQuantum() && !keys.contains(c)).toList(); }
        boolean hasQuantum() { return columns.stream().anyMatch(c -> c.field().isQuantum()); }
        boolean hasRevision() { return !hasQuantum() || !ordinary().isEmpty(); }
    }

    private Table table(AppTable table) throws CompilationException {
        if (table.getEntity().getReferenceSource() != null)
            throw unsupported("persistence of external reference " + table.getEntity().getName());
        if (!table.getAppColumns().isEmpty())
            throw unsupported("platform column mapping on " + table.getName());
        if (table.getPrimaryKeys().isEmpty())
            throw unsupported("table without an object-backed primary key: " + table.getName());
        if (!table.getRecordAutos().isEmpty())
            throw unsupported("record-level auto producer on " + table.getName());
        if (table.getMappedStorageModes().values().stream().anyMatch(mode -> !"snapshot".equals(mode)))
            throw unsupported("current performer fact mapping on " + table.getName());
        if (table.getPerformerTable() != null && !table.getPerformerTable().isBlank())
            throw unsupported("APP relationship table for performers on " + table.getName());
        var mappings = new LinkedHashMap<String, com.servpp.lang.models.app.MapperItem>();
        for (var mapper : domain.getRuleBlock().getAppMappers()) {
            if (!mapper.getName().equals(table.getName())) continue;
            if (!mapper.getMapParameters().isEmpty()) throw unsupported("mapper parameters on " + table.getName());
            for (var item : mapper.getMapperItemList()) {
                if (mappings.putIfAbsent(item.getName(), item) != null)
                    throw unsupported("repeated mapping for " + item.getName());
            }
        }
        var associations = new LinkedHashMap<String, AppTable>();
        for (var foreign : table.getForeignKeys()) {
            var target = domain.getRuleBlock().getAllTables().values().stream()
                    .filter(candidate -> candidate.getEntity() == foreign.getForeignReference()).findFirst().orElse(null);
            if (target == null || target.getPrimaryKeys().size() != 1 || foreign.getKeys().size() != 1)
                throw unsupported("foreign key without a single local identity on " + table.getName());
            var reference = foreign.getKeys().getFirst();
            if (reference.getObjectPath().contains(".") || reference.getSppField().getArrayDimension() != 0
                    || reference.getSppField().getType() != target.getEntity()
                    || target.getPrimaryKeys().getFirst().getObjectPath().contains(".")
                    || associations.putIfAbsent(reference.getObjectPath(), target) != null)
                throw unsupported("non-scalar foreign key " + reference.getObjectPath() + " on " + table.getName());
        }
        var foreignKeys = new ArrayList<ForeignKey>();
        var columns = new ArrayList<Column>();
        var keys = new LinkedHashMap<String, com.servpp.lang.models.app.SppFieldReference>();
        for (var primaryKey : table.getPrimaryKeys()) {
            String path = primaryKey.getObjectPath();
            if (path.split("\\.").length > 2) throw unsupported("multilevel primary key " + path + " on " + table.getName());
            keys.put(path, primaryKey);
        }
        InlinePerformer inline = null;
        for (var field : table.getEntity().getSppFieldList()) {
            String property = field.getName();
            var foreign = associations.get(property);
            if (foreign != null) {
                var targetKey = foreign.getPrimaryKeys().getFirst();
                String path = property + "." + targetKey.getObjectPath();
                boolean primary = keys.containsKey(property) || keys.containsKey(path);
                var mapping = mappings.remove(path);
                String columnName = mapping == null ? property + "_" + targetKey.getObjectPath() : mapping.getMapName();
                var column = new Column(targetKey.getSppField(), path, sqlIdentifier(columnName),
                        sqlType(targetKey.getSppField(), mapping == null ? null : mapping.getSqlType()), primary);
                columns.add(column);
                foreignKeys.add(new ForeignKey(property, foreign.getEntity().getName(), targetKey.getObjectPath(), column));
                continue;
            }
            var nestedKeys = keys.keySet().stream().filter(path -> path.startsWith(property + ".")).toList();
            if (!nestedKeys.isEmpty()) {
                for (var keyPath : nestedKeys) {
                    String memberName = keyPath.substring(property.length() + 1);
                    var member = keys.get(keyPath).getSppField();
                    if (field.getArrayDimension() != 0 || !(field.getType() instanceof SppClass nested)
                            || nested.getType() == null || nested.getField(memberName) != member)
                        throw unsupported("unresolved primary key " + keyPath + " on " + table.getName());
                    var mapping = mappings.remove(keyPath);
                    String column = mapping == null ? property + "_" + memberName : mapping.getMapName();
                    columns.add(new Column(member, keyPath, sqlIdentifier(column),
                            sqlType(member, mapping == null ? null : mapping.getSqlType()), true));
                    if (table.getPerformerTable() != null && keys.size() == 1)
                        inline = new InlinePerformer(property, identifier(nested.getName()),
                                sqlIdentifier("spp_performer_" + nested.getName()));
                }
                continue;
            }
            if (field.isStoredHere()) addStoredField(columns, mappings, field, property, new HashSet<>());
        }
        var keyColumns = new ArrayList<Column>();
        for (String path : keys.keySet()) {
            var column = columns.stream().filter(candidate -> candidate.property().equals(path)).findFirst()
                    .orElseGet(() -> foreignKeys.stream().filter(foreign -> foreign.property().equals(path))
                            .findFirst().map(ForeignKey::column).orElse(null));
            if (column != null && !column.field().isQuantum()) keyColumns.add(column);
        }
        if (keyColumns.size() != keys.size() || !mappings.isEmpty())
            throw unsupported("nested or unmapped columns in " + table.getName());
        if (table.getPerformerTable() != null && inline == null)
            throw unsupported("inline APP performers without a single nested key on " + table.getName());
        if (columns.stream().map(Column::name).map(name -> name.toUpperCase(Locale.ROOT)).distinct().count() != columns.size())
            throw unsupported("case-insensitive column collision in " + table.getName());
        var indexes = new ArrayList<Index>();
        String prefix = table.getEntity().getName() + ".";
        for (var index : table.getAppIndexes()) {
            var indexedColumns = new ArrayList<String>();
            for (var path : index.getPaths()) {
                var column = columns.stream().filter(c -> (prefix + c.property()).equals(path)).findFirst().orElse(null);
                if (column == null) column = foreignKeys.stream()
                        .filter(foreign -> (prefix + foreign.property()).equals(path))
                        .findFirst().map(ForeignKey::column).orElse(null);
                if (column == null) throw unsupported("index path " + path + " on " + table.getName());
                indexedColumns.add(column.name());
            }
            String suffix = Objects.toString(index.getName(), Integer.toString(indexes.size() + 1));
            indexes.add(new Index(sqlIdentifier("idx_" + table.getName() + "_" + suffix), index.isUnique(), indexedColumns));
        }
        var result = new Table(table.getEntity(), sqlIdentifier(table.getName()), columns, keyColumns, indexes, inline, foreignKeys);
        if (result.hasRevision() && (result.column("sppRevision") != null
                || columns.stream().anyMatch(column -> REVISION_COLUMN.equals(column.name()))))
            throw unsupported("APP table column or model property reserved for the read revision on " + table.getName());
        return result;
    }

    private void addStoredField(List<Column> columns, Map<String, com.servpp.lang.models.app.MapperItem> mappings,
                                SppField field, String property, Set<SppClass> ancestors) throws CompilationException {
        if (field.isQuantum() && property.contains("."))
            throw unsupported("embedded quantum column " + property);
        var mapping = mappings.remove(property);
        String name = mapping == null ? property.replace('.', '_') : mapping.getMapName();
        boolean participant = field.getType() instanceof SppClass model && model.getType() != null;
        if (field.isStoredArray() || field.isSnapshotStorageFact() && participant) {
            if (!participant || mapping != null || !property.equals(field.getName())
                    || field.getArrayDimension() != 0 && !field.isParticipantCollection())
                throw unsupported("mapped or multidimensional stored snapshot " + property);
            columns.add(new Column(field, property, sqlIdentifier(name), "TEXT", false));
            return;
        }
        if (participant && field.getArrayDimension() == 0 && field.getType() instanceof SppClass model) {
            if (mapping != null || !ancestors.add(model) || field.isPerformerRelation())
                throw unsupported("mapped, cyclic, or materialized participant column " + property);
            for (var member : model.getSppFieldList()) {
                if (member.isStoredHere()) addStoredField(columns, mappings, member, property + "." + member.getName(), ancestors);
            }
            ancestors.remove(model);
            return;
        }
        String type = sqlType(field, mapping == null ? null : mapping.getSqlType());
        columns.add(new Column(field, property, sqlIdentifier(name), type,
                field.isQuantum() || mapping != null && Boolean.TRUE.equals(mapping.getSqlType().isNotnull())));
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
        var arguments = new ArrayList<String>();
        var conditions = new ArrayList<String>();
        for (Column key : table.keys()) {
            String parameter = table.keys().size() == 1 ? "id" : "id" + arguments.size();
            arguments.add("@Param(\"" + parameter + "\") " + javaType(key.field()) + " " + parameter);
            conditions.add(key.name() + " = " + parameter(key, parameter));
        }
        String keyParameters = String.join(", ", arguments);
        String where = String.join(" AND ", conditions);
        String names = table.columns().stream().map(Column::name).collect(Collectors.joining(", "));
        String parameters = table.columns().stream().map(column -> parameter(column, column.property())).collect(Collectors.joining(", "));
        schema.append("CREATE TABLE ").append(table.name()).append(" (\n");
        var definitions = new ArrayList<>(table.columns().stream().map(c -> "    " + c.name() + " " + c.type()
                + (table.keys().size() == 1 && c == table.key() ? " PRIMARY KEY"
                        : c.required() ? " NOT NULL" : "")).toList());
        if (table.keys().size() > 1)
            definitions.add("    PRIMARY KEY (" + keyColumns(table) + ")");
        if (table.hasRevision()) {
            names += ", " + REVISION_COLUMN;
            parameters += ", COALESCE(#{sppRevision,jdbcType=VARCHAR}, '0')";
            definitions.add("    " + REVISION_COLUMN + " VARCHAR(36) DEFAULT '0' NOT NULL");
        }
        for (var column : table.columns()) {
            if (snapshotColumn(column))
                emitJsonHandler(column.field().getType().getName(), snapshotHandler(column), column.field().isParticipantCollection());
        }
        var inline = table.performer();
        if (inline != null) {
            names += ", " + inline.column();
            parameters += ", #{" + inline.property() + ",jdbcType=VARCHAR,typeHandler=" + pkg + "." + inline.handler() + "}";
            definitions.add("    " + inline.column() + " TEXT");
            emitJsonHandler(inline.type(), inline.handler(), false);
        }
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
        line(mapper, 1, model + " findById(" + keyParameters + ");");
        line(mapper, 1, model + " findForUpdate(" + keyParameters + ");");
        line(mapper, 1, "int insert(" + model + " row);");
        line(mapper, 1, "int delete(" + keyParameters + ");");
        var xml = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN"
                    "https://mybatis.org/dtd/mybatis-3-mapper.dtd">
                """);
        xml.append("<mapper namespace=\"").append(pkg).append('.').append(table.mapper()).append("\">\n");
        line(xml, 1, "<resultMap id=\"row\" type=\"" + pkg + "." + model + "\">");
        for (var key : table.keys()) resultColumn(xml, "id", key);
        for (var column : table.columns()) {
            if (!table.keys().contains(column)) resultColumn(xml, "result", column);
        }
        if (table.hasRevision()) line(xml, 2, "<result property=\"sppRevision\" column=\"SPP_REVISION\"/>");
        if (inline != null)
            line(xml, 2, "<result property=\"" + inline.property() + "\" column=\""
                    + inline.column().substring(1, inline.column().length() - 1) + "\" typeHandler=\""
                    + pkg + "." + inline.handler() + "\"/>");
        line(xml, 1, "</resultMap>");
        sql(xml, "select", "findById", " resultMap=\"row\"", "SELECT " + names + " FROM " + table.name() + " WHERE " + where);
        sql(xml, "select", "findForUpdate", " resultMap=\"row\"",
                "SELECT " + names + " FROM " + table.name() + " WHERE " + where + " FOR UPDATE");
        sql(xml, "insert", "insert", "", "INSERT INTO " + table.name() + " (" + names + ") VALUES (" + parameters + ")");
        sql(xml, "delete", "delete", "", "DELETE FROM " + table.name() + " WHERE " + where);
        if (!table.ordinary().isEmpty()) {
            line(mapper, 1, "int update(" + model + " row);");
            String assignments = table.ordinary().stream().map(c -> c.name() + " = " + parameter(c, c.property())).collect(Collectors.joining(", "));
            assignments += ", " + REVISION_COLUMN + " = #{sppRevision}";
            sql(xml, "update", "update", "", "UPDATE " + table.name() + " SET " + assignments
                    + " WHERE " + table.keys().stream().map(key -> key.name() + " = " + parameter(key, key.property()))
                            .collect(Collectors.joining(" AND ")));
        }
        for (var column : table.columns()) {
            if (!column.field().isQuantum()) continue;
            for (boolean debit : List.of(true, false)) {
                String method = movement(column, debit);
                line(mapper, 1, "int " + method + "(" + keyParameters + ", @Param(\"amount\") BigDecimal amount,");
                line(mapper, 2, "@Param(\"minimum\") BigDecimal minimum, @Param(\"maximum\") BigDecimal maximum);");
                String delta = column.name() + (debit ? " - " : " + ") + "#{amount}";
                sql(xml, "update", method, "", "UPDATE " + table.name() + " SET " + column.name() + " = " + delta
                        + "\nWHERE " + where + "\nAND (#{minimum,jdbcType=DECIMAL} IS NULL OR " + delta
                        + " >= #{minimum,jdbcType=DECIMAL})\nAND (#{maximum,jdbcType=DECIMAL} IS NULL OR "
                        + delta + " &lt;= #{maximum,jdbcType=DECIMAL})");
            }
        }
        for (var query : repositoryQueries.values()) {
            if (query.table() == table) emitRepositorySelect(mapper, xml, query);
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

    private final Set<String> emittedJsonHandlers = new HashSet<>();

    private void emitJsonHandler(String model, String name, boolean collection) throws IOException {
        if (!emittedJsonHandlers.add(name)) return;
        project.useJsonColumns();
        String type = collection ? "java.util.List<" + model + ">" : model;
        project.javaFile(pkg, name, """
                import %s.JsonColumnHandler;

                public final class %s extends JsonColumnHandler<%s> {
                    public %s() {
                        super(%s.class, %s);
                    }
                }
                """.formatted(project.basePackage(), name, type, name, model, collection));
    }

    private static String keyColumns(Table table) {
        return table.keys().stream().map(Column::name).collect(Collectors.joining(", "));
    }

    private static String movement(Column column, boolean debit) {
        return (debit ? "debit" : "credit") + upper(column.property());
    }

    private void resultColumn(StringBuilder xml, String element, Column column) {
        String label = column.name().substring(1, column.name().length() - 1);
        String handler = columnHandler(column);
        String typeHandler = handler == null ? "" : " typeHandler=\"" + handler + "\"";
        line(xml, 2, "<" + element + " column=\"" + label + "\" property=\"" + column.property() + "\"" + typeHandler + "/>");
    }

    private static void sql(StringBuilder xml, String tag, String id, String attributes, String sql) {
        line(xml, 1, "<" + tag + " id=\"" + id + "\"" + attributes + ">");
        for (var part : sql.split("\n")) line(xml, 2, part);
        line(xml, 1, "</" + tag + ">");
    }

    private void emitScenario(StringBuilder java, SppScenario scenario) throws CompilationException {
        String name = identifier(scenario.getFuncName());
        var rawStatements = scenario.getServiceBody().getSppServiceCallList();
        boolean readOnlyParallel = scenario.getScenarioType() == parallel && scenario.isReadonly()
                && queryCalls(rawStatements);
        project.lower(domain.getName() + "." + name, () -> {
            if (scenario.getScenarioType() != serial && !readOnlyParallel || scenario.isUsesSystemResult())
                throw unsupported("scenario execution mode on " + name);
        });
        var participants = scenario.getServiceBody().getSppLocalVarList();
        String signature = signature(participants);
        String request = upper(name) + "Request";
        boolean traced = !scenario.getTechnicalBindings().isEmpty();
        var header = inputHeader(scenario);
        if (header != null) inputHeaders.add(header);
        String wire = wireSignature(participants);
        if (header != null) wire += (wire.isEmpty() ? "" : ", ")
                + "@com.fasterxml.jackson.annotation.JsonProperty(\"AppHeader\") "
                + upper(identifier(header.getName())) + " appHeader";
        var statements = serialStatements(scenarioBody(rawStatements));
        boolean nestedOutcome = containsStatement(statements, statement -> statement instanceof TransactionBlock block
                && !propagation(block).equals("REQUIRED"));
        boolean transaction = !traced && !nestedOutcome && statements.size() == 1 && statements.getFirst() instanceof TransactionBlock;
        if (transaction) {
            var block = (TransactionBlock) statements.getFirst();
            project.lower(domain.getName() + "." + name, () -> validateTransaction(scenario, block));
            statements = serialStatements(scenarioBody(scenario.transactionStatementsInSourceOrder(block)));
        }
        if (statements.isEmpty()) throw unsupported("empty scenario " + name);
        if (!transaction && containsStatement(statements, statement -> statement instanceof TransactionBlock)
                && containsStatement(statements, statement -> statement instanceof SppServiceCall call
                        && call.getCallee() != null && isRepositoryQuery(call.getCallee())))
            throw unsupported("collection APP query mixed with separate source transactions on " + name);
        java.append('\n');
        line(java, 1, "public record " + request + "(" + wire + ") { }");
        java.append('\n');
        if (traced) {
            line(java, 1, "public " + request + " " + name + "(" + signature + ") {");
            line(java, 2, "return " + traceStart(scenario) + ".supply(() -> $execute_" + name + "(" + arguments(participants) + "));");
            line(java, 1, "}");
            java.append('\n');
        }
        if (!traced && (transaction || scenario.isReadonly()))
            line(java, 1, scenario.isReadonly() ? "@Transactional(readOnly = true)" : "@Transactional");
        line(java, 1, (traced ? "private " + request + " $execute_" : "public " + request + " ") + name + "(" + signature + ") {");
        line(java, 2, "var $confirmed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object, Boolean>());");
        line(java, 2, "var $baselines = new java.util.IdentityHashMap<Object, Object>();");
        line(java, 2, "var $views = new java.util.IdentityHashMap<Object, java.util.Map<Class<?>, Object>>();");
        if (nestedOutcome)
            line(java, 2, "var $sourceRejection = new java.util.concurrent.atomic.AtomicReference<BusinessException>();");
        queryOrdinal = 0;
        emitScenarioStatements(java, scenario, statements, transaction, false);
        if (nestedOutcome) line(java, 2, "if ($sourceRejection.get() != null) throw $sourceRejection.get();");
        String result = arguments(participants);
        if (header != null) result += result.isEmpty() ? "null" : ", null";
        line(java, 2, "return new " + request + "(" + result + ");");
        line(java, 1, "}");
    }

    private String traceStart(SppService service) {
        usesInvocationTrace = true;
        String kind = service instanceof SppScenario ? "SCENARIO"
                : "ATOMIC_" + service.getServiceType().name().toUpperCase(Locale.ROOT);
        String hooks = service.getTechnicalBindings().stream().map(binding ->
                "new " + project.basePackage() + ".InvocationTrace.Hook(" + quote(binding.phase()) + ", "
                        + quote(binding.implementation().configuration().getOrDefault("logger", "spp.invocations")) + ")")
                .collect(Collectors.joining(", "));
        return "$invocationTrace.begin(" + quote(domain.getName() + "." + service.getFuncName()) + ", "
                + quote(kind) + ", java.util.List.of(" + hooks + "))";
    }

    private void emitTrace(StringBuilder java, SppService service, StringBuilder body) {
        if (service.getTechnicalBindings().isEmpty()) {
            java.append(body);
            return;
        }
        line(java, 2, "{");
        line(java, 3, "var $invocation = " + traceStart(service) + ";");
        line(java, 3, "try {");
        java.append(body.toString().indent(8));
        line(java, 3, "} catch (RuntimeException | Error failure) {");
        line(java, 4, "$invocation.failed(failure);");
        line(java, 4, "throw failure;");
        line(java, 3, "}");
        line(java, 3, "$invocation.completed();");
        line(java, 2, "}");
    }

    private void validateTransaction(SppScenario scenario, TransactionBlock block) throws CompilationException {
        if (!Set.of("REQUIRED", "REQUIRES_NEW", "NESTED").contains(propagation(block))
                || !Set.of("", "DB", "LOCAL").contains(Objects.toString(block.getDeclaredMode(), "")))
            throw unsupported("transaction mode " + block.getDeclaredMode() + " or propagation " + block.getPropagation()
                    + " on " + scenario.getFuncName());
        if (block.isSourcePlan() && propagation(block).equals("NESTED"))
            throw unsupported("NESTED propagation in an APP source transaction plan on " + scenario.getFuncName());
        var statements = serialStatements(scenarioBody(scenario.transactionStatementsInSourceOrder(block)));
        if (block.isParallelOrdinaryUpdates() && !"LOCAL".equals(block.getDeclaredMode())
                && statements.size() > 1 && !independentInserts(statements))
            throw unsupported("APP parallel ordinary updates with possible dependencies on " + scenario.getFuncName());
    }

    private static String propagation(TransactionBlock block) {
        return Objects.toString(block.getPropagation(), "REQUIRED").toUpperCase(Locale.ROOT);
    }

    private boolean independentInserts(List<IServiceBodyStatement> statements) {
        var targets = new HashSet<Table>();
        for (var statement : statements) {
            if (!(statement instanceof SppServiceCall call) || call.getCallee() == null) return false;
            var service = call.getCallee();
            if (!service.isImplicitParticipantCrud() || !"insert".equals(service.getPersistenceOperation())
                    || service.hasLocalServiceBinding() || !service.getOwnedRoleWrites().isEmpty()
                    || !service.getTechnicalBindings().isEmpty() || service.getScopeItem() != null
                    && !service.getScopeItem().getBusinessNumbers().isEmpty()) return false;
            var table = tables.get(service.getImplicitCrudTarget().getName());
            if (table == null || !targets.add(table)) return false;
        }
        return true;
    }

    private static boolean queryCalls(List<IServiceBodyStatement> statements) {
        return statements != null && !statements.isEmpty() && statements.stream().allMatch(statement ->
                statement instanceof SppServiceCall call && call.getCallee() != null
                        && call.getCallee().getServiceType() == query);
    }

    private void emitScenarioStatements(StringBuilder java, SppScenario scenario, List<IServiceBodyStatement> statements,
                                        boolean transaction, boolean branch) throws CompilationException {
        String name = scenario.getFuncName();
        boolean writable = transaction && !scenario.isReadonly();
        var quantumCount = statements.stream().filter(s -> s instanceof SppServiceCall call
                && call.getCallee() != null && isQuantumCall(call.getCallee())).count();
        project.lower(domain.getName() + "." + name, () -> {
            if (quantumCount > 0 && (!writable || branch || statements.size() != 1))
                throw unsupported("combined quantum settlement on " + name);
        });
        for (var statement : statements) {
            project.lower(domain.getName() + "." + name,
                    () -> emitScenarioStatement(java, scenario, statement, transaction, branch));
        }
    }

    private void emitScenarioStatement(StringBuilder java, SppScenario scenario, IServiceBodyStatement statement,
                                       boolean transaction, boolean branch) throws CompilationException {
        String name = scenario.getFuncName();
        boolean writable = transaction && !scenario.isReadonly();
        if (statement instanceof ExecuteBlock group && group.getScenarioType() == parallel) {
            project.lower(domain.getName() + "." + name, () -> {
                if (writable || !queryCalls(group.getSppServiceCallList()))
                    throw unsupported("parallel group outside the read-only query subset on " + name);
            });
            emitScenarioStatements(java, scenario, group.getSppServiceCallList(), transaction, branch);
            return;
        }
        if (statement instanceof ConditionalBlock conditional) {
            var expressions = new SpringExpressions(scenario, Map.of());
            line(java, 2, "if (" + expressions.condition(conditional.getCondition()) + ") {");
            emitScenarioBranch(java, scenario, conditional.getThenStatements(), transaction);
            if (!conditional.getElseStatements().isEmpty()) {
                line(java, 2, "} else {");
                emitScenarioBranch(java, scenario, conditional.getElseStatements(), transaction);
            }
            line(java, 2, "}");
            return;
        }
        if (statement instanceof TransactionBlock block) {
            if (scenario.isReadonly())
                throw unsupported("source transaction in readonly scenario " + name);
            project.lower(domain.getName() + "." + name, () -> validateTransaction(scenario, block));
            usesTransactionBoundary = true;
            String method = switch (propagation(block)) {
                case "REQUIRES_NEW" -> "requiresNew";
                case "NESTED" -> "nested";
                default -> "required";
            };
            var body = new StringBuilder();
            line(body, 2, "$transactions." + method + "(() -> {");
            var transactionBody = new StringBuilder();
            emitScenarioStatements(transactionBody, scenario, serialStatements(scenarioBody(scenario.transactionStatementsInSourceOrder(block))),
                    true, transaction);
            body.append(transactionBody.toString().indent(4));
            line(body, 2, "});");
            if (transaction && !method.equals("required")) {
                line(java, 2, "try {");
                java.append(body.toString().indent(4));
                line(java, 2, "} catch (BusinessException rejected) {");
                line(java, 3, "if (!rejected.isBusinessRejection()) throw rejected;");
                line(java, 3, "$sourceRejection.set(rejected);");
                line(java, 2, "}");
            } else java.append(body);
            return;
        }
        if (!(statement instanceof SppServiceCall call) || call.getGuardStatements() != null
                || call.getResultTarget() != null
                || !call.getReadKeys().isEmpty() || call.isBreaksTransaction())
            throw unsupported("scenario statement " + statement.getClass().getSimpleName() + " in " + name);
        if (call.getIdentityTarget() != null) {
            var identity = new Reference();
            identity.setValue(call.getIdentityTarget());
            String participant = new SpringExpressions(scenario, Map.of()).value(identity);
            rejectIf(java, 2, "!$confirmed.contains(" + participant + ")", "PARTICIPANT_NOT_IDENTIFIED");
            return;
        }
        var callee = call.getCallee();
        if (callee == null || callee instanceof SppScenario) throw unsupported("unresolved atomic call in " + name);
        var atomicCall = new StringBuilder();
        if (callee.hasLocalServiceBinding()) {
            emitLocalProviderCall(atomicCall, scenario, call, writable);
        } else if (callee.isDeclaredQuantumService()) {
            if (!call.getSharedPlayerBindings().isEmpty())
                throw unsupported("mapped quantum call arguments in " + name);
            emitTransfer(atomicCall, scenario, call);
        } else if (callee.isImplicitParticipantCrud()) {
            if (!call.getSharedPlayerBindings().isEmpty())
                throw unsupported("mapped CRUD call arguments in " + name);
            emitCrud(atomicCall, call, writable);
        } else if (isRepositoryQuery(callee)) {
            if (branch) throw unsupported("collection APP query inside a scenario branch on " + name);
            emitRepositoryQueryCall(atomicCall, call, writable);
        } else {
            if (callee.getServiceType() != calculate && callee.getServiceType() != check)
                throw unsupported("custom query or update " + callee.getFuncName());
            atomics.add(callee);
            emitCalculationCall(atomicCall, call);
        }
        if (callee.hasLocalServiceBinding() || callee.getServiceType() == query
                || callee.getServiceType() == update || callee.isDeclaredQuantumService())
            emitTrace(java, callee, atomicCall);
        else java.append(atomicCall);
    }

    private void emitScenarioBranch(StringBuilder java, SppScenario scenario, List<IServiceBodyStatement> statements,
                                    boolean transaction) throws CompilationException {
        var body = new StringBuilder();
        emitScenarioStatements(body, scenario, serialStatements(statements), transaction, true);
        java.append(body.toString().indent(4));
    }

    private static boolean isQuantumCall(SppService callee) {
        var provider = callee.getLocalServiceProvider();
        return callee.isDeclaredQuantumService() || provider != null && provider.isDeclaredQuantumService();
    }

    private void emitLocalProviderCall(StringBuilder java, SppScenario scenario, SppServiceCall call, boolean writable)
            throws CompilationException {
        var callee = call.getCallee();
        if (!call.getSharedPlayerBindings().isEmpty())
            throw unsupported("projected APP local call on " + callee.getFuncName());
        var binding = callee.getLocalServiceBinding();
        var provider = callee.getLocalServiceProvider();
        var actuals = call.getSppParameterList();
        var arguments = new ArrayList<String>();
        for (var actual : actuals) arguments.add(variable(actual.getName()));
        var bounds = provider != null && provider.isDeclaredQuantumService()
                ? transferBounds(scenario, call, provider) : List.<TransferBounds>of();
        emitProviderCall(java, callee.getFuncName(), binding, provider, actuals, arguments, writable, bounds);
    }

    private void emitProviderCall(StringBuilder java, String caller, LocalServiceBinding binding, SppService provider,
                                  List<SppParameter> actuals, List<String> arguments, boolean writable,
                                  List<TransferBounds> bounds) throws CompilationException {
        String target = binding.getTarget();
        String limitation = "APP local call " + domain.getName() + "." + caller + " -> " + target;
        if (provider == null || provider.hasLocalServiceBinding())
            throw unsupported(limitation + " with an unresolved or delegated provider");
        String owner = identifier(target.substring(0, target.indexOf('.')));
        if (domain.getName().equals(owner) || !project.sharesApplication(domain.getName(), owner))
            throw unsupported(limitation + " without distinct domains in the same Spring application");
        var kind = provider.getServiceType();
        boolean quantum = provider.isDeclaredQuantumService();
        if ((kind == update || quantum) && !writable)
            throw unsupported(limitation + " without a writable source transaction");
        var formals = provider.getServiceBody().getSppLocalVarList();
        if (formals.size() != actuals.size()) throw unsupported(limitation + " with mismatched arguments");
        String service = "$local_" + owner;
        String ownerPackage = project.basePackage() + "." + owner;
        localServices.put(service, "org.springframework.beans.factory.ObjectProvider<" + ownerPackage + "." + upper(owner) + "Service>");
        var parameters = new ArrayList<String>();
        if (!quantum) parameters.add("$confirmed");
        boolean crud = provider.isImplicitParticipantCrud();
        if (crud) {
            parameters.add("$baselines");
            parameters.add("$views");
            parameters.add(Boolean.toString(writable));
        } else if (!quantum && !Set.of(calculate, check).contains(provider.getServiceType())) {
            throw unsupported(limitation + " with a non-scalar CRUD or business provider");
        }

        line(java, 2, "{");
        var copies = new ArrayList<String>();
        for (int index = 0; index < actuals.size(); index++) {
            var actual = actuals.get(index);
            var formal = formals.get(index);
            var role = binding.getParticipantRoles().get(index);
            if (actual.getArrayDimension() != 0 || !(actual.getType() instanceof SppClass source)
                    || !(formal.getType() instanceof SppClass destination) || role != null && role.mapper() != null)
                throw unsupported(limitation + " with a collection or explicit take adapter");
            String providerType = ownerPackage + "." + identifier(destination.getName());
            String participant = "$argument" + index;
            line(java, 3, "var " + participant + " = " + arguments.get(index) + ";");
            String view = "$providerArgument" + index;
            rejectPersistenceIf(java, 3, participant + " == null", "ROLE_PARTICIPANT_REQUIRED");
            line(java, 3, "var " + view + " = (" + providerType + ") $views.computeIfAbsent(" + participant
                    + ", unused -> new java.util.HashMap<>()).computeIfAbsent(" + providerType
                    + ".class, unused -> new " + providerType + "());");
            var facts = binding.getParticipantFacts().get(index);
            if (facts == null) throw unsupported(limitation + " with missing participant fact bindings");
            for (var fact : facts) {
                if (!compatibleProviderFact(source.getField(fact), destination.getField(fact), new HashSet<>()))
                    throw unsupported(limitation + " with a converted or unsupported fact " + fact);
            }
            emitProviderCopy(java, 3, participant, view, source, destination, facts);
            line(java, 3, "if ($confirmed.contains(" + participant + ")) $confirmed.add(" + view + ");");
            line(java, 3, "else $confirmed.remove(" + view + ");");
            parameters.add(view);
            if (kind != check) {
                var merge = new StringBuilder();
                emitProviderCopy(merge, 3, view, participant, destination, source, facts);
                if (kind == query) {
                    line(merge, 3, "if ($confirmed.contains(" + view + ")) $confirmed.add(" + participant + ");");
                    line(merge, 3, "else $confirmed.remove(" + participant + ");");
                }
                copies.add(merge.toString());
            }
        }
        for (var bound : bounds) {
            parameters.add(bound.minimum());
            parameters.add(bound.maximum());
        }
        line(java, 3, service + ".getObject()." + (quantum ? "$quantum_" : crud ? "$crud_" : "") + identifier(provider.getFuncName())
                + "(" + String.join(", ", parameters) + ");");
        copies.forEach(java::append);
        line(java, 2, "}");
    }

    private record ProviderFactTypes(SppClass from, SppClass to) { }

    private static boolean compatibleProviderFact(SppField from, SppField to, Set<ProviderFactTypes> visited)
            throws CompilationException {
        if (from == null || to == null || from.getArrayDimension() != 0 || to.getArrayDimension() != 0)
            return false;
        if (from.getType() instanceof SppClass source && source.getType() != null
                && to.getType() instanceof SppClass target && target.getType() != null) {
            if (!visited.add(new ProviderFactTypes(source, target))) return true;
            if (source.getSppFieldList().size() != target.getSppFieldList().size()) return false;
            for (var field : source.getSppFieldList()) {
                if (!compatibleProviderFact(field, target.getField(field.getName()), visited)) return false;
            }
            return true;
        }
        return from.getType().getType() == null && to.getType().getType() == null && javaType(from).equals(javaType(to));
    }

    private void emitProviderCopy(StringBuilder java, int depth, String source, String destination,
                                  SppClass from, SppClass to, List<String> facts) {
        var structured = facts.stream().filter(fact -> from.getField(fact).getType().getType() != null).toList();
        String ignored = Stream.concat(Stream.of("sppRevision"),
                from.getSppFieldList().stream().map(SppField::getName)
                        .filter(field -> !facts.contains(field) || structured.contains(field)))
                .map(SpringDomainEmitter::quote).collect(Collectors.joining(", "));
        line(java, depth, "org.springframework.beans.BeanUtils.copyProperties(" + source + ", " + destination
                + ", " + ignored + ");");
        for (var fact : structured) {
            needsObjectMapper = true;
            line(java, depth, "SppParticipants.copyBoundFact($providerJson, " + source + ", " + destination
                    + ", " + quote(to.getField(fact).getName()) + ");");
        }
    }

    private void emitCrudProvider(StringBuilder java, SppService provider) throws CompilationException {
        var parameters = provider.getServiceBody().getSppLocalVarList();
        if (parameters.size() != 1 || parameters.getFirst().getArrayDimension() > 1
                || !tables.containsKey(provider.getImplicitCrudTarget().getName()))
            throw unsupported("APP local provider " + provider.getFuncName() + " with nonlocal or multidimensional CRUD");
        var call = new SppServiceCall();
        call.setCallee(provider);
        call.addParameter(parameters.getFirst());
        java.append('\n');
        if (provider.getServiceType() == update)
            line(java, 1, "@Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)");
        line(java, 1, "public void $crud_" + identifier(provider.getFuncName())
                + "(java.util.Set<Object> $confirmed, java.util.IdentityHashMap<Object, Object> $baselines, "
                + "java.util.IdentityHashMap<Object, java.util.Map<Class<?>, Object>> $views, boolean $writable, "
                + signature(parameters) + ") {");
        var calls = new StringBuilder();
        if (provider.getServiceType() == query) {
            line(calls, 2, "if ($writable) {");
            var body = new StringBuilder();
            emitCrud(body, call, true);
            calls.append(body.toString().indent(4));
            line(calls, 2, "} else {");
            body.setLength(0);
            emitCrud(body, call, false);
            calls.append(body.toString().indent(4));
            line(calls, 2, "}");
        } else {
            emitCrud(calls, call, true);
        }
        emitTrace(java, provider, calls);
        line(java, 1, "}");
    }

    private record QueryInput(int argument, String property, Column column, ForeignKey association) { }
    private record RepositoryQuery(Table table, String method, int result, List<QueryInput> inputs) { }

    private static boolean isRepositoryQuery(SppService service) {
        if (service.getServiceType() != query || service.hasBusinessImplementation() || service.getScopeItem() == null) return false;
        var bindings = service.getScopeItem().getRepositoryHydrationRules();
        if (bindings.size() != 1) return false;
        var binding = bindings.getFirst();
        return binding.queryForm() || binding.appDdlInferred() && "SPP_KEY_PARTICIPANT".equals(binding.sourceHint());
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
            var association = table.foreignKeys().stream().filter(foreign -> foreign.column() == column)
                    .findFirst().orElse(null);
            if (column.property().contains(".") && (association == null || !tables.containsKey(association.targetModel())))
                throw unsupported("nested APP query path without a mapped foreign key on " + name + ": " + column.property());
            inputs.add(new QueryInput(index, identifier(property), column, association));
        }
        return new RepositoryQuery(table, "select" + upper(identifier(name)), result, inputs);
    }

    private void emitRepositorySelect(StringBuilder mapper, StringBuilder xml, RepositoryQuery query)
            throws CompilationException {
        var arguments = new ArrayList<String>();
        var predicates = new ArrayList<String>();
        var joins = new LinkedHashMap<ForeignKey, String>();
        for (var input : query.inputs()) {
            String name = "value" + arguments.size();
            arguments.add("@Param(\"" + name + "\") " + javaType(input.column().field()) + " " + name);
            String column = "r." + input.column().name();
            var association = input.association();
            if (association != null) {
                var target = tables.get(association.targetModel());
                var targetKey = target.column(association.targetKey());
                if (targetKey == null) throw unsupported("unmapped referenced key on " + query.method());
                int next = joins.size();
                String prefix = "ref" + next;
                String foreignColumn = prefix + "." + targetKey.name();
                joins.putIfAbsent(association, " LEFT JOIN " + target.name() + " " + prefix + " ON " + column + " = " + foreignColumn);
                if (joins.size() == next)
                    throw unsupported("repeated association predicate on " + query.method());
                // APP associations retain a key even if the corresponding record is absent.
                column = "COALESCE(" + foreignColumn + ", " + column + ")";
            }
            predicates.add(column + " = " + parameter(input.column(), name));
        }
        line(mapper, 1, "java.util.List<" + query.table().model().getName() + "> " + query.method()
                + "(" + String.join(", ", arguments) + ");");
        String where = predicates.isEmpty() ? "" : " WHERE " + String.join(" AND ", predicates);
        String order = query.table().keys().stream().map(key -> "r." + key.name()).collect(Collectors.joining(", "));
        sql(xml, "select", query.method(), " resultMap=\"row\"", "SELECT r.* FROM " + query.table().name() + " r"
                + String.join("", joins.values()) + where + " ORDER BY " + order);
    }

    private record RoleArgument(String source, String target, Map<String, String> fields) { }

    private void emitCalculationCall(StringBuilder java, SppServiceCall call) throws CompilationException {
        var bindings = call.getSharedPlayerBindings();
        var actuals = call.getSppParameterList();
        String method = identifier(call.getCallee().getFuncName());
        if (bindings.isEmpty()) {
            String parameters = arguments(actuals);
            line(java, 2, method + "($confirmed" + (parameters.isEmpty() ? "" : ", " + parameters) + ");");
            return;
        }
        // The native engine merges role arguments back after a successful invocation.
        line(java, 2, "{");
        var roles = new ArrayList<RoleArgument>();
        var arguments = new ArrayList<String>();
        arguments.add("$confirmed");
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
            line(java, 4, "if ($confirmed.contains(" + source + ")) $confirmed.add(" + target + ");");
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
            if (statement instanceof ExecuteBlock block && isSerialBlock(block)
                    && !containsStatement(block.getSppServiceCallList(), SpringDomainEmitter::isCheck))
                flattened.addAll(serialStatements(block.getSppServiceCallList()));
            else flattened.add(statement);
        }
        return flattened;
    }

    private static List<IServiceBodyStatement> scenarioBody(List<IServiceBodyStatement> statements) {
        if (statements != null && statements.size() == 1 && statements.getFirst() instanceof ExecuteBlock block
                && isSerialBlock(block)) return scenarioBody(block.getSppServiceCallList());
        return statements;
    }

    private static boolean isSerialBlock(ExecuteBlock block) {
        return block.getClass() == ExecuteBlock.class && block.getScenarioType() == serial;
    }

    private static boolean isCheck(IServiceBodyStatement statement) {
        return statement instanceof SppServiceCall call && (call.getIdentityTarget() != null
                || call.getCallee() != null && call.getCallee().getServiceType() == check);
    }

    private static boolean containsStatement(List<IServiceBodyStatement> statements,
                                             java.util.function.Predicate<IServiceBodyStatement> matches) {
        if (statements == null) return false;
        for (var statement : statements) {
            if (matches.test(statement)) return true;
            if (statement instanceof ServiceBaseBody block && containsStatement(block.getSppServiceCallList(), matches)) return true;
        }
        return false;
    }

    private void emitCrud(StringBuilder java, SppServiceCall call, boolean writable)
            throws CompilationException {
        var callee = call.getCallee();
        if (call.getSppParameterList().size() != 1)
            throw unsupported("CRUD without a single participant argument on " + callee.getFuncName());
        if (!callee.getOwnedRoleWrites().isEmpty())
            throw unsupported("owned performer writes on " + callee.getFuncName());
        var participant = call.getSppParameterList().getFirst();
        javaType(participant);
        var model = callee.getImplicitCrudTarget();
        Table table = tables.get(model.getName());
        String argument = variable(participant.getName());
        if (participant.getArrayDimension() != 0) {
            boolean query = callee.getServiceType() == com.servpp.lang.general.IConstance.ServiceType.query;
            if (!participant.isParticipantCollection() || table == null || !query && !writable)
                throw unsupported("collection CRUD on " + callee.getFuncName());
            line(java, 2, "for (var $member : SppCollections.iterable(" + argument + ")) {");
            var body = new StringBuilder();
            emitCrudRow(body, callee, writable, table, "$member");
            java.append(body.toString().indent(4));
            line(java, 2, "}");
            if (query) {
                line(java, 2, "if (" + argument + " != null && !" + argument + ".isEmpty() && " + argument
                        + ".stream().allMatch($confirmed::contains)) $confirmed.add(" + argument + ");");
                line(java, 2, "else $confirmed.remove(" + argument + ");");
            }
            return;
        }
        if (table == null) {
            emitLocalRoleFind(java, call, writable, model);
            return;
        }
        emitCrudRow(java, callee, writable, table, argument);
    }

    private void emitCrudRow(StringBuilder java, SppService callee, boolean writable, Table table, String argument)
            throws CompilationException {
        String key = table.keys().stream().map(column -> getter(argument, column)).collect(Collectors.joining(", "));
        String mapper = table.variable();
        if (callee.getServiceType() == query) {
            String row = emitFind(java, table, argument, key, writable);
            for (var step : callee.getRoleHydrations()) emitRoleHydration(java, callee, step, argument, row, writable);
            if (table.hasRevision()) line(java, 2, "$baselines.put(" + argument + ", " + row + ");");
            return;
        }
        String operation = Objects.toString(callee.getPersistenceOperation(), "update");
        if (!writable || !Set.of("insert", "update", "delete").contains(operation))
            throw unsupported("write without a source transaction in " + callee.getFuncName());
        if ("update".equals(operation) && table.ordinary().isEmpty())
            throw unsupported("update with no ordinary fields in " + callee.getFuncName());
        if ("delete".equals(operation) && table.hasQuantum())
            throw unsupported("deletion of a row containing quantum balances on " + callee.getFuncName());
        if ("insert".equals(operation) && callee.getScopeItem() != null) {
            for (var number : callee.getScopeItem().getBusinessNumbers()) {
                var column = table.column(number.target().getObjectIdPath());
                if (column == null)
                    throw unsupported("unmapped APP business number " + number.target().objectPath());
                String property = upper(column.property());
                line(java, 2, argument + ".set" + property + "(NumberService.assign("
                        + getter(argument, column) + ", " + quote(number.prefix()) + "));");
            }
        }
        if ("update".equals(operation)) emitOptimisticCheck(java, table, argument, key);
        if (table.performer() != null && !"insert".equals(operation))
            throw unsupported("ordinary write of an inline APP performer on " + callee.getFuncName());
        if (table.hasRevision() && !"delete".equals(operation))
            line(java, 2, argument + ".setSppRevision(java.util.UUID.randomUUID().toString());");
        if ("insert".equals(operation)) {
            line(java, 2, "try {");
            rejectPersistenceIf(java, 3, mapper + ".insert(" + argument + ") != 1", "PERSISTENCE_INSERT_FAILED");
            line(java, 2, "} catch (org.springframework.dao.DuplicateKeyException duplicate) {");
            line(java, 3, "throw BusinessException.executionFailure(\"PERSISTENCE_ALREADY_EXISTS\");");
            line(java, 2, "}");
            if (table.hasRevision())
                line(java, 2, "$baselines.put(" + argument + ", " + mapper + ".findForUpdate(" + key + "));");
        } else {
            rejectPersistenceIf(java, 2, mapper + "." + operation + "("
                    + ("delete".equals(operation) ? key : argument) + ") != 1", "PERSISTENCE_NOT_FOUND");
            if ("delete".equals(operation)) {
                line(java, 2, "$baselines.remove(" + argument + ");");
                line(java, 2, "$confirmed.remove(" + argument + ");");
            } else {
                line(java, 2, "$baselines.put(" + argument + ", " + mapper + ".findForUpdate(" + key + "));");
            }
        }
    }

    private void emitRoleHydration(StringBuilder java, SppService service, SppService.RoleHydration step,
                                   String role, String row, boolean writable) throws CompilationException {
        String target = step.binding().getTarget();
        var parts = target.split("\\.", 2);
        var owner = parts.length == 2 ? domain.getProject().getDomain(parts[0]) : null;
        var provider = owner == null ? null : owner.getMapsOfClass().values().stream()
                .filter(SppService.class::isInstance).map(SppService.class::cast)
                .filter(candidate -> parts[1].equals(candidate.getFuncName())).findFirst().orElse(null);
        var fields = service.getImplicitCrudTarget().getSppFieldList().stream()
                .filter(field -> field.getType() == step.performer() && field.getArrayDimension() == 0).toList();
        if (provider == null || !provider.isImplicitParticipantCrud() || fields.size() != 1
                || step.mapper().getEntities().size() != 1 || domain.getName().equals(parts[0]))
            throw unsupported("provider hydration " + target + " after lookup " + service.getFuncName());
        var field = fields.getFirst();
        String performer = role + ".get" + upper(field.getName()) + "()";
        line(java, 2, "if (" + row + " != null && " + performer + " != null) {");
        var body = new StringBuilder();
        emitProviderCall(body, service.getFuncName(), step.binding(), provider,
                List.of(field), List.of(performer), writable, List.of());
        java.append(body.toString().indent(4));
        line(java, 3, "if (!$confirmed.contains(" + performer + ")) $confirmed.remove(" + role + ");");
        line(java, 2, "}");
    }

    private void emitOptimisticCheck(StringBuilder java, Table table, String argument, String key) {
        String expected = "$expected" + queryOrdinal;
        String current = "$current" + queryOrdinal++;
        line(java, 2, "var " + expected + " = (" + table.model().getName() + ") $baselines.get(" + argument + ");");
        String sameKey = table.keys().stream().map(column ->
                "Objects.equals(" + getter(expected, column) + ", " + getter(argument, column) + ")")
                .collect(Collectors.joining(" && "));
        rejectPersistenceIf(java, 2, expected + " == null || !(" + sameKey + ")", "PERSISTENCE_READ_REVISION_REQUIRED");
        line(java, 2, "var " + current + " = " + table.variable() + ".findForUpdate(" + key + ");");
        rejectPersistenceIf(java, 2, current + " == null", "PERSISTENCE_NOT_FOUND");
        var stale = new ArrayList<String>();
        stale.add("!Objects.equals(" + expected + ".getSppRevision(), " + current + ".getSppRevision())");
        for (var column : table.ordinary()) {
            if (snapshotColumn(column)) {
                needsObjectMapper = true;
                stale.add("!$providerJson.valueToTree(" + getter(expected, column) + ").equals($providerJson.valueToTree("
                        + getter(current, column) + "))");
            } else {
                stale.add("!Objects.equals(" + getter(expected, column) + ", " + getter(current, column) + ")");
            }
        }
        rejectPersistenceIf(java, 2, String.join(" ||\n        ", stale), "PERSISTENCE_VERSION_CONFLICT");
    }

    private void rejectPersistenceIf(StringBuilder java, int depth, String condition, String code) {
        line(java, depth, "if (" + condition + ") {");
        line(java, depth + 1, "throw BusinessException.executionFailure(" + quote(code) + ");");
        line(java, depth, "}");
    }

    private void emitLocalRoleFind(StringBuilder java, SppServiceCall call, boolean writable, SppClass role)
            throws CompilationException {
        var callee = call.getCallee();
        var scope = callee.getScopeItem();
        if (callee.getServiceType() != query || scope == null || scope.getRepositoryHydrationRules().size() != 1)
            throw unsupported("CRUD without a local scalar table on " + callee.getFuncName());
        var rule = scope.getRepositoryHydrationRules().getFirst();
        var player = SharedPlayerBinding.player(domain, role);
        var table = tables.get(player.getName());
        var mapping = SharedPlayerBinding.resolve(domain, player, role);
        if (player == role || table == null || table.model() != player || table.keys().size() != 1
                || mapping == null || mapping.projection() != null
                || !rule.appDdlInferred() || !rule.keyRewrites().isEmpty() || rule.keyTargets().size() != 1
                || !player.getName().equals(rule.objectType())
                || !table.key().property().equals(rule.firstKey().getRepositoryObjectIdPath())
                || !table.key().property().equals(rule.firstKey().getObjectIdPath())
                || mapping.fields().entrySet().stream().anyMatch(field -> !field.getKey().equals(field.getValue())))
            throw unsupported("non-scalar or explicitly projected role lookup on " + callee.getFuncName());
        String argument = variable(call.getSppParameterList().getFirst().getName());
        emitFind(java, table, argument, getter(argument, table.key()), writable);
    }

    private String emitFind(StringBuilder java, Table table, String argument, String key, boolean writable) {
        String row = "$" + argument + "Row" + queryOrdinal++;
        line(java, 2, "var " + row + " = " + table.variable() + (writable ? ".findForUpdate(" : ".findById(") + key + ");");
        line(java, 2, "if (" + row + " != null) {");
        line(java, 3, "SppParticipants.hydrateCopy(" + argument + ", " + row + ");");
        line(java, 3, "$confirmed.add(" + argument + ");");
        line(java, 2, "} else {");
        line(java, 3, "$confirmed.remove(" + argument + ");");
        line(java, 2, "}");
        return row;
    }

    private record Endpoint(Table table, Column column, SppParameter argument, String keyProperty, String balanceProperty) {
        String key() throws CompilationException { return getter(receiver(), keyProperty); }
        String receiver() throws CompilationException { return variable(argument.getName()); }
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
                    if (table == null || table.model() != player || table.keys().size() != 1) break;
                    var binding = SharedPlayerBinding.resolve(domain, player, type);
                    if (binding == null || binding.projection() != null) break;
                    String playerBalance = binding.fields().get(balanceProperty);
                    String playerKey = table.key().property();
                    var keys = binding.fields().entrySet().stream()
                            .filter(entry -> entry.getValue().equals(playerKey)).map(Map.Entry::getKey).toList();
                    var column = playerBalance == null ? null : table.column(playerBalance);
                    if (keys.size() == 1 && column != null && quantumColumn(column))
                        return new Endpoint(table, column, argument, keys.getFirst(), balanceProperty);
                    break;
                }
                var column = table.column(balanceProperty);
                if (table.keys().size() == 1 && column != null && quantumColumn(column))
                    return new Endpoint(table, column, argument, table.key().property(), balanceProperty);
            }
        }
        throw unsupported("quantum endpoint without a fixed-scale decimal column at " + reference.getValue());
    }

    private static boolean quantumColumn(Column column) {
        return column.field().isQuantum() && (column.type().startsWith("DECIMAL(")
                || Set.of("INTEGER", "BIGINT").contains(column.type()));
    }

    private static QuantumTransferStatement transferStatement(SppService service) throws CompilationException {
        var body = service.getDeclaredJavaStatements();
        if (body == null || body.size() != 1 || !(body.getFirst() instanceof QuantumTransferStatement transfer))
            throw unsupported("quantum update other than a single two-leg transfer in " + service.getFuncName());
        return transfer;
    }

    private void emitTransferProvider(StringBuilder java, SppService provider) throws CompilationException {
        var parameters = provider.getServiceBody().getSppLocalVarList();
        var call = new SppServiceCall();
        call.setCallee(provider);
        for (var parameter : parameters) call.addParameter(parameter);
        var body = new StringBuilder();
        emitTransfer(body, call, List.of(new TransferBounds("$sourceMinimum", "$sourceMaximum"),
                new TransferBounds("$destinationMinimum", "$destinationMaximum")));
        java.append('\n');
        line(java, 1, "@Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)");
        line(java, 1, "public void $quantum_" + identifier(provider.getFuncName()) + "(" + signature(parameters)
                + ", BigDecimal $sourceMinimum, BigDecimal $sourceMaximum, "
                + "BigDecimal $destinationMinimum, BigDecimal $destinationMaximum) {");
        emitTrace(java, provider, body);
        line(java, 1, "}");
    }

    private void emitTransfer(StringBuilder java, SppScenario scenario, SppServiceCall call) throws CompilationException {
        emitTransfer(java, call, transferBounds(scenario, call, call.getCallee()));
    }

    private void emitTransfer(StringBuilder java, SppServiceCall call, List<TransferBounds> bounds)
            throws CompilationException {
        var atomic = call.getCallee();
        var transfer = transferStatement(atomic);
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
        boolean integral = Set.of("INTEGER", "BIGINT").contains(source.column().type());
        var dimensions = NumericBinding.dimensions(source.column().field().getDeclaredNumericSpecification());
        boolean jdbcQuantum = domain.getRuleBlock().getAppQuantumStoreAdapters().stream()
                .anyMatch(adapter -> Set.of("jdbcQuantum", "jdbc-quantum").contains(adapter.getAdapterName()));
        int scale = integral ? 0 : dimensions == null ? -1 : dimensions[1];
        if (scale < 0 || jdbcQuantum && scale > 12)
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
        hydrateBalance(java, source, "$sourceRow", jdbcQuantum && !integral);
        hydrateBalance(java, destination, "$destinationRow", jdbcQuantum && !integral);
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
        line(java, 2, "var $transferAmount = $stagedAmount.setScale(" + scale + ", RoundingMode.UNNECESSARY);");
        String sourceBalance = updatedBalance(source, "$sourceRow", "subtract", integral);
        String destinationBalance = updatedBalance(destination, "$destinationRow", "add", integral);
        if (integral) {
            line(java, 2, "var $newSourceBalance = " + sourceBalance + ";");
            line(java, 2, "var $newDestinationBalance = " + destinationBalance + ";");
            sourceBalance = "$newSourceBalance";
            destinationBalance = "$newDestinationBalance";
        }
        emitMovement(java, source, bounds.getFirst(), true);
        emitMovement(java, destination, bounds.getLast(), false);
        transferSources.add(source.table());
        project.useTransferJournal();
        line(java, 2, "if ($transferAmount.signum() != 0) {");
        line(java, 3, source.mapper() + ".recordTransfer(" + quote(source.attribute()) + ", " + source.key() + ".toString(),");
        line(java, 4, quote(destination.attribute()) + ", " + destination.key() + ".toString(), $transferAmount.toPlainString());");
        line(java, 2, "}");
        line(java, 2, setter(source, sourceBalance));
        line(java, 2, setter(destination, destinationBalance));
    }

    private static String updatedBalance(Endpoint endpoint, String row, String operation, boolean integral) {
        String balance = getter(row, endpoint.column());
        if (!integral) return balance + "." + operation + "($transferAmount)";
        String conversion = endpoint.column().type().equals("INTEGER") ? "intValueExact" : "longValueExact";
        return "BigDecimal.valueOf(" + balance + ")." + operation + "($transferAmount)." + conversion + "()";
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

    private record TransferBounds(String minimum, String maximum) { }

    private static List<TransferBounds> transferBounds(SppScenario scenario, SppServiceCall call, SppService provider)
            throws CompilationException {
        var transfer = transferStatement(provider);
        var parameters = provider.getServiceBody().getSppLocalVarList();
        var bounds = new LinkedHashMap<String, QuantumCallBound>();
        for (var bound : call.getQuantumBounds()) {
            if (bound.perMemberMinimum || bound.perMemberMaximum || bounds.putIfAbsent(bound.path, bound) != null)
                throw unsupported("collection or repeated transfer bound in " + scenario.getFuncName());
        }
        var expressions = new SpringExpressions(scenario, Map.of());
        var result = new ArrayList<TransferBounds>();
        for (var endpoint : List.of(transfer.source(), transfer.destination())) {
            String[] path = endpoint.getValue().split("\\.", 2);
            int argument = 0;
            while (argument < parameters.size() && !parameters.get(argument).getName().equals(path[0])) argument++;
            if (path.length != 2 || argument >= parameters.size())
                throw unsupported("transfer endpoint " + endpoint.getValue() + " in " + provider.getFuncName());
            var bound = bounds.remove(call.getSppParameterList().get(argument).getName() + "." + path[1]);
            result.add(new TransferBounds(expressions.bound(bound == null ? null : bound.minimum),
                    expressions.bound(bound == null ? null : bound.maximum)));
        }
        if (!bounds.isEmpty()) throw unsupported("bound on a fact outside the transfer in " + scenario.getFuncName());
        return result;
    }

    private void emitMovement(StringBuilder java, Endpoint endpoint, TransferBounds bounds, boolean debit)
            throws CompilationException {
        rejectIf(java, 2, endpoint.mapper() + "." + movement(endpoint.column(), debit) + "(" + endpoint.key()
                + ", $transferAmount, " + bounds.minimum() + ", " + bounds.maximum() + ") != 1", "QUANTUM_BOUND_REJECTED");
    }

    private void emitAtomic(StringBuilder java, SppService atomic) throws CompilationException {
        var expressions = new SpringExpressions(atomic, Map.of());
        var body = atomic.getDeclaredJavaStatements();
        if (body == null || body.isEmpty()) throw unsupported("external or empty atomic " + atomic.getFuncName());
        java.append('\n');
        String parameters = signature(atomic.getServiceBody().getSppLocalVarList());
        boolean provider = project.isLocalProvider(domain.getName(), atomic.getFuncName());
        boolean traced = !atomic.getTechnicalBindings().isEmpty();
        line(java, 1, (provider ? "public void " : traced ? "private void " : "private static void ") + identifier(atomic.getFuncName())
                + "(java.util.Set<Object> $confirmed" + (parameters.isEmpty() ? "" : ", " + parameters) + ") {");
        var emitted = new StringBuilder();
        emitAtomicStatements(emitted, 2, atomic, expressions, body);
        emitTrace(java, atomic, emitted);
        line(java, 1, "}");
    }

    private void emitAtomicStatements(StringBuilder java, int depth, SppService atomic, SpringExpressions expressions,
                                      List<IJavaStatement> body) throws CompilationException {
        for (var statement : body) {
            project.lower(domain.getName() + "." + atomic.getFuncName(),
                    () -> emitAtomicStatement(java, depth, atomic, expressions, statement));
        }
    }

    private void emitAtomicStatement(StringBuilder java, int depth, SppService atomic,
                                     SpringExpressions expressions, IJavaStatement statement) throws CompilationException {
        if (statement instanceof RequireStatement require && atomic.getServiceType() == check) {
            if (!(require.getRejectionCode() instanceof EnumValue code) || require.isQuantumConstraint())
                throw unsupported("dynamic or quantum rejection code in " + atomic.getFuncName());
            rejectIf(java, depth, "!(" + expressions.condition(require.getCondition()) + ")", code.getValue());
        } else if (statement instanceof AssignExpression assignment && (atomic.getServiceType() == calculate
                || assignment.getLeft() instanceof CalculationReference reference && reference.local
                        && !reference.getValue().contains("."))) {
            line(java, depth, expressions.assignment(assignment));
        } else if (statement instanceof CalculationServiceCall call && atomic.getServiceType() == calculate) {
            var callee = call.callee;
            if (callee == null || callee.getDeclaringDomain() != domain || callee.getServiceType() != calculate
                    || callee.hasLocalServiceBinding() || !call.roleBindings.isEmpty()
                    || call.resolvedArguments.size() != callee.getServiceBody().getSppLocalVarList().size())
                throw unsupported("projected, delegated, or unresolved calculation call " + call.name
                        + " in " + atomic.getFuncName());
            var arguments = new ArrayList<String>();
            arguments.add("$confirmed");
            for (var argument : call.resolvedArguments) arguments.add(expressions.value(argument));
            atomics.add(callee);
            line(java, depth, identifier(callee.getFuncName()) + "(" + String.join(", ", arguments) + ");");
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
        var formats = new HashMap<SppService, List<ReplyFormats.Binding>>();
        for (var scenario : scenarios) {
            if (!exposed.contains(scenario.getFuncName())) continue;
            var bindings = domain.getRuleBlock().getReplyFormats().bindings(domain, scenario);
            if (!bindings.isEmpty()) formats.put(scenario, bindings);
        }
        boolean localized = !formats.isEmpty();
        if (localized) project.useReplyMessages(domain);
        var java = new StringBuilder("import " + project.basePackage() + ".BusinessException;\n\n").append("""
                import org.springframework.web.bind.annotation.PostMapping;
                import org.springframework.web.bind.annotation.RequestBody;
                import org.springframework.web.bind.annotation.RestController;
                """);
        if (!inputHeaders.isEmpty()) {
            java.append("import ").append(project.basePackage()).append(".WebCallContext;\n");
            java.append("import jakarta.servlet.http.HttpServletRequest;\nimport jakarta.servlet.http.HttpServletResponse;\n");
        }
        if (usesProjection || localized) java.append("""
                import com.fasterxml.jackson.databind.JsonNode;
                import com.fasterxml.jackson.databind.ObjectMapper;
                """);
        if (localized) java.append("import ").append(project.basePackage()).append(".LocalizedReplies;\n")
                .append("import org.springframework.web.bind.annotation.RequestHeader;\n");
        if (usesProjection) java.append("""
                import org.springframework.http.ResponseEntity;
                import org.springframework.web.bind.annotation.PathVariable;
                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.RequestMethod;
                import org.springframework.web.bind.annotation.RequestParam;
                """);
        java.append("\n@RestController\npublic class ").append(controller).append(" {\n");
        line(java, 1, "private final " + serviceName + " service;");
        if (usesProjection || localized) line(java, 1, "private final ObjectMapper json;");
        if (localized) line(java, 1, "private final LocalizedReplies replies;");
        java.append('\n');
        line(java, 1, "public " + controller + "(" + serviceName + " service"
                + (usesProjection || localized ? ", ObjectMapper json" : "")
                + (localized ? ", LocalizedReplies replies" : "") + ") {");
        line(java, 2, "this.service = service;");
        if (usesProjection || localized) line(java, 2, "this.json = json;");
        if (localized) line(java, 2, "this.replies = replies;");
        line(java, 1, "}");
        java.append('\n');
        line(java, 1, "public record Result(String technicalStatus) { }");
        if (scenarios.stream().anyMatch(SpringDomainEmitter::hasOutputHeader))
            line(java, 1, "public record AppResult(@com.fasterxml.jackson.annotation.JsonProperty(\"AppHeader\") Object appHeader) { }");
        line(java, 1, "public record Response<T>(T participants, Object result, boolean replayed) { }");
        for (var scenario : scenarios) {
            String name = scenario.getFuncName();
            if (!exposed.remove(name)) continue;
            String request = serviceName + "." + upper(name) + "Request";
            var bindings = formats.getOrDefault(scenario, List.of());
            var operation = webOperation(name);
            if (operation != null) {
                project.lower(domain.getName() + "." + name, () -> emitProjectedEndpoint(java, scenario, operation, bindings));
                continue;
            }
            java.append('\n');
            line(java, 1, "@PostMapping(\"/api/" + route(name) + "\")");
            var header = inputHeader(scenario);
            String ingress = header == null ? "" : ", HttpServletRequest http, HttpServletResponse response";
            String replyType = bindings.isEmpty() ? request : "JsonNode";
            line(java, 1, "public Response<" + replyType + "> " + name + "(@RequestBody " + request + " request"
                    + ingress + acceptLanguage(bindings) + ") {");
            var accessors = scenario.getServiceBody().getSppLocalVarList().stream()
                    .map(p -> p.getParticipantWireName() + "()").toList();
            String parameters = accessors.stream().map(p -> "request." + p).collect(Collectors.joining(", "));
            if (header != null) {
                line(java, 2, "var header = " + upper(identifier(header.getName())) + ".forWeb(request.appHeader(), "
                        + "WebCallContext.from(http, response), " + quote(route(name)) + ");");
                line(java, 2, "request = new " + request + "(" + appendHeader(parameters) + ");");
            }
            String result = hasOutputHeader(scenario) ? "new AppResult(null)" : "new Result(null)";
            line(java, 2, "try {");
            line(java, 3, "var participants = service." + name + "(" + parameters + ");");
            if (header != null) {
                String fields = accessors.stream().map(p -> "participants." + p).collect(Collectors.joining(", "));
                line(java, 3, "participants = new " + request + "(" + appendHeader(fields) + ");");
            }
            String participants = bindings.isEmpty() ? "participants" : localizedReply(scenario, "participants", bindings);
            line(java, 3, "return new Response<>(" + participants + ", " + result + ", false);");
            line(java, 2, "} catch (BusinessException rejected) {");
            line(java, 3, "throw rejected.withParticipants(request).withResult(" + result + ");");
            line(java, 2, "} catch (ArithmeticException rejected) {");
            line(java, 3, "throw new BusinessException(\"QUANTUM_AMOUNT_ARITHMETIC\").withParticipants(request).withResult(" + result + ");");
            line(java, 2, "}");
            line(java, 1, "}");
        }
        if (!exposed.isEmpty()) throw unsupported("web exposure " + exposed);
        project.javaFile(pkg, controller, java.append("}\n").toString());
    }

    private static String appendHeader(String parameters) {
        return parameters.isEmpty() ? "header" : parameters + ", header";
    }

    private static String acceptLanguage(List<ReplyFormats.Binding> bindings) {
        return bindings.isEmpty() ? "" : ", @RequestHeader(name = \"Accept-Language\", required = false) String language";
    }

    private String localizedReply(SppScenario scenario, String participants, List<ReplyFormats.Binding> bindings)
            throws CompilationException {
        var rules = domain.getRuleBlock();
        String fallback = Objects.requireNonNullElse(rules.getDefaultLocale(), "en-US");
        var layout = new ArrayList<String>();
        for (var binding : bindings) {
            var arguments = new ArrayList<String>();
            for (var entry : binding.arguments().entrySet())
                arguments.add("java.util.Map.entry(" + quote(entry.getKey()) + ", " + replyFact(scenario, entry.getValue()) + ")");
            layout.add("new LocalizedReplies.Binding(" + quote(replyPath(scenario, binding.target())) + ", "
                    + (binding.key() == null ? "null" : quote(binding.key())) + ", " + replyFact(scenario, binding.source())
                    + ", java.util.Map.ofEntries(" + String.join(", ", arguments) + "))");
        }
        return "replies.render(json.valueToTree(" + participants + "), " + quote(domain.getName()) + ", language, "
                + quote(fallback) + ", java.util.List.of("
                + rules.getSupportedLocales().stream().map(SpringDomainEmitter::quote).collect(Collectors.joining(", "))
                + "), java.util.List.of(" + String.join(", ", layout) + "))";
    }

    private String replyFact(SppScenario scenario, ReplyFormats.Fact fact) throws CompilationException {
        if (fact == null) return "null";
        return "new LocalizedReplies.Fact(" + quote(replyPath(scenario, fact.path())) + ", "
                + (fact.label() == null ? "null" : quote(fact.label().getName())) + ", " + fact.date() + ")";
    }

    private String replyPath(SppScenario scenario, String path) throws CompilationException {
        int separator = path.indexOf('.');
        String root = separator < 0 ? path : path.substring(0, separator);
        for (var participant : scenario.getServiceBody().getSppLocalVarList()) {
            if (participant.getName().equalsIgnoreCase(root) || participant.getParticipantWireName().equalsIgnoreCase(root))
                return jsonPointer(participant.getParticipantWireName() + (separator < 0 ? "" : path.substring(separator)));
        }
        throw unsupported("localized reply participant " + root + " on " + scenario.getFuncName());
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

    private void emitProjectedEndpoint(StringBuilder java, SppScenario scenario, InterfaceDeclarations.Operation operation,
                                       List<ReplyFormats.Binding> bindings) throws CompilationException {
        String name = scenario.getFuncName();
        if (operation.path() == null || !operation.hasRequestMapping())
            throw unsupported("REST declaration without an explicit path and request mapping on " + name);
        String method = Objects.toString(operation.method(), "PUT");
        java.append('\n');
        line(java, 1, "@RequestMapping(method = RequestMethod." + method + ", path = " + quote(webPath(name, operation)) + ")");
        line(java, 1, "public ResponseEntity<?> " + name + "(@PathVariable java.util.Map<String, String> path,");
        line(java, 2, "@RequestParam java.util.Map<String, String> query, @RequestBody(required = false) JsonNode body"
                + acceptLanguage(bindings) + ") {");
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
        String reply = bindings.isEmpty() ? "json.valueToTree(result)" : localizedReply(scenario, "result", bindings);
        if (operation.response().isEmpty()) {
            line(java, 3, "return ResponseEntity.ok(" + (bindings.isEmpty() ? "result" : reply) + ");");
        } else {
            line(java, 3, "JsonNode facts = " + reply + ";");
            line(java, 3, "var response = json.createObjectNode();");
            int outputIndex = 0;
            for (var output : operation.response()) {
                var source = webBinding(name, output.participant(), output.field());
                String value = "$output" + outputIndex++;
                line(java, 3, "var " + value + " = facts.at(" + quote(jsonPointer(
                        source.participant().getParticipantWireName() + "." + source.field().getName())) + ");");
                int lastDot = output.wireName().lastIndexOf('.');
                String target = lastDot < 0 ? "response"
                        : "response.withObject(" + quote(jsonPointer(output.wireName().substring(0, lastDot))) + ")";
                line(java, 3, "if (!" + value + ".isMissingNode() && !" + value + ".isNull())");
                line(java, 4, target + ".set(" + quote(output.wireName().substring(lastDot + 1)) + ", " + value + ");");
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
        return getter(receiver, column.property());
    }

    private static String getter(String receiver, String property) {
        int dot = property.indexOf('.');
        if (dot < 0) return receiver + ".get" + upper(property) + "()";
        String parent = receiver + ".get" + upper(property.substring(0, dot)) + "()";
        return "(" + parent + " == null ? null : " + getter(parent, property.substring(dot + 1)) + ")";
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
