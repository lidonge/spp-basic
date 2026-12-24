package com.servpp.generator;

import com.servpp.generator.db.DDLGenerator;
import com.servpp.generator.db.DbTable;
import com.servpp.lang.emit.native_.RepoEmit;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppEnum;
import com.servpp.lang.models.SppField;
import com.servpp.service.runtime.AppDdlCatalog;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * NGR S3: emits the stored form of every APP table of a domain as generated code (one {@code TableOps} subclass per
 * table plus the domain's table list). The table facts (names, keys, column types, concurrency, role storage) become
 * constants; the access to the model's facts becomes typed getter/setter code resolved here, at generation time, from
 * the S++ entity: nothing is looked up by name, nor read from metadata, when the program runs.
 */
public final class RepositoryTableGenerator {
    private RepositoryTableGenerator() { }

    public static void generate(SppDomain domain, DDLGenerator ddl, AppDdlCatalog catalog, File javaOutput, String basePackage)
            throws IOException {
        String pkg = basePackage + "." + domain.getName() + ".repo";
        String model = basePackage + "." + domain.getName() + ".model";
        Map<String, SppClass> entities = new LinkedHashMap<>();
        for (DbTable table : ddl.getTableList().getArrayList()) entities.put(table.getName(), table.getAppTable().getEntity());
        var owners = new ArrayList<String>();
        for (var role : catalog.roleStorage().values())
            if (role.independent()) owners.add("new TableOps.Owner(" + str(role.type()) + ", " + str(role.primaryKey()) + ")");
        File dir = new File(javaOutput, pkg.replace('.', '/'));
        Files.createDirectories(dir.toPath());
        var classNames = new ArrayList<String>();
        for (AppDdlCatalog.Table table : catalog.tables()) {
            SppClass entity = entities.get(table.name());
            String className = RepoEmit.tableClassName(table.businessType());
            String source = new Emission(pkg, model, catalog, table, entity, className, owners, domain).source();
            Files.writeString(new File(dir, className + ".java").toPath(), source, StandardCharsets.UTF_8);
            classNames.add(className);
        }
        String registry = capitalize(domain.getName()) + "Tables";
        var j = new StringBuilder("package ").append(pkg).append(";\n\n");
        j.append("/** The stored form of every APP table of domain ").append(domain.getName()).append(" (generated). */\n");
        j.append("public final class ").append(registry).append(" implements com.servpp.service.repository.TableRegistry {\n\n");
        j.append("    @Override public java.util.List<com.servpp.service.repository.TableOps> tables() {\n        return java.util.List.of(");
        j.append(classNames.stream().map(name -> "new " + name + "()").collect(Collectors.joining(", ")));
        j.append(");\n    }\n}\n");
        Files.writeString(new File(dir, registry + ".java").toPath(), j.toString(), StandardCharsets.UTF_8);
    }

    static String capitalize(String name) {
        return name.isEmpty() ? name : Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    static String str(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    static String norm(String value) {
        return value == null ? "" : value.replace("_", "").replace(".", "").toLowerCase(Locale.ROOT);
    }

    /** One step of a column's access path: a property of {@code owner}. */
    private record Step(SppClass owner, SppField field) { }

    private static final class Emission {
        private final String pkg, className;
        private String model;
        private final AppDdlCatalog catalog;
        private final AppDdlCatalog.Table table;
        private SppClass entity;
        private final List<String> owners;
        private final SppDomain domain;
        private final StringBuilder j = new StringBuilder();

        Emission(String pkg, String model, AppDdlCatalog catalog, AppDdlCatalog.Table table, SppClass entity, String className,
                 List<String> owners, SppDomain domain) {
            this.pkg = pkg; this.model = model; this.catalog = catalog; this.table = table; this.entity = entity;
            this.className = className; this.owners = owners; this.domain = domain;
        }

        private String entityType() { return model + "." + entity.getName(); }

        private SppField match(SppClass owner, String name) {
            if (owner == null) return null;
            for (SppField field : owner.getSppFieldList()) if (norm(field.getName()).equals(norm(name))) return field;
            return null;
        }

        /** The property path the column's fact lives at on the model: the direct property, else the underscore segments. */
        private List<Step> path(String column) {
            // The entity's own APP-only identity is not a property of the model.
            if (catalog.tableForBusinessType(entity.getName()).isPresent() && platformKey(entity.getName(), column)) return null;
            SppField direct = match(entity, column);
            if (direct != null) return List.of(new Step(entity, direct));
            if (!column.contains("_")) return null;
            String[] segments = column.split("_");
            var steps = new ArrayList<Step>();
            SppClass current = entity;
            for (int i = 0; i < segments.length; i++) {
                SppField field = match(current, segments[i]);
                if (field == null) return null;
                steps.add(new Step(current, field));
                if (i < segments.length - 1) {
                    if (!(field.getType() instanceof SppClass next)) return null;
                    current = next;
                }
            }
            return steps;
        }

        private static String accessor(SppField field) {
            return Character.toUpperCase(field.getName().charAt(0)) + field.getName().substring(1);
        }

        /** The Java type the model declares for a scalar or enum fact, or null for a type this emission does not set. */
        private String javaType(SppField field) {
            if (field.getArrayDimension() != 0) return null;
            String declared = field.getJavaType();
            if (field.getType() instanceof SppEnum en) return model + "." + en.getName();
            String builtin = builtin(declared);
            if (builtin == null && field.getType() instanceof SppClass cls) builtin = builtin(cls.getName());
            if (builtin != null) return builtin;
            if (field.getType() instanceof SppClass cls) return model + "." + cls.getName();
            return null;
        }

        private String readColumn(SppField field) {
            String type = javaType(field);
            String read = "RowValues.of(v, " + type + ".class)";
            if (field.isNullableNumeric()) return "v == null ? null : " + read;
            if (field.getType() instanceof SppEnum en && en.getMissingItem() != null)
                return "v == null ? " + type + ".fromValue(null) : " + read;
            return read;
        }

        private boolean isAssociation(SppField field) {
            return field.getType() instanceof SppClass cls && builtin(field.getJavaType()) == null && builtin(cls.getName()) == null;
        }

        private static String builtin(String declared) {
            if (declared == null) return null;
            return switch (declared) {
                case "String", "java.lang.String" -> "String";
                case "long", "Long", "java.lang.Long" -> "Long";
                case "int", "Integer", "java.lang.Integer" -> "Integer";
                case "short", "Short" -> "Short";
                case "double", "Double" -> "Double";
                case "float", "Float" -> "Float";
                case "boolean", "Boolean" -> "Boolean";
                case "BigDecimal", "java.math.BigDecimal" -> "java.math.BigDecimal";
                case "BigInteger", "java.math.BigInteger" -> "java.math.BigInteger";
                case "LocalDate", "java.time.LocalDate", "Date" -> "java.time.LocalDate";
                case "Instant", "java.time.Instant" -> "java.time.Instant";
                case "LocalDateTime", "java.time.LocalDateTime" -> "java.time.LocalDateTime";
                default -> null;
            };
        }

        private boolean platformKey(String type, String rest) {
            var owner = catalog.tableForBusinessType(type);
            if (owner.isEmpty()) return !PRIMITIVE_OWNERS.contains(type) && foreignPlatformKey(type, rest);
            return owner.get().primaryKeys().size() == 1
                    && owner.get().platformPrimaryKeys().stream().anyMatch(key -> key.equalsIgnoreCase(rest));
        }

        private static final java.util.Set<String> PRIMITIVE_OWNERS = java.util.Set.of("String", "Integer", "Long");

        /**
         * A key of a table of another domain of the project, decided here from that domain's APP table: the column is the
         * table's single primary key and is not a fact of the model (an APP-only identity).
         */
        private boolean foreignPlatformKey(String type, String rest) {
            var project = domain.getProject();
            if (project == null) return false;
            for (SppDomain other : project.getSppDomainMap().values()) {
                if (other == domain) continue;
                for (var group : other.getRuleBlock().getAppTables()) for (var appTable : group.getAppTableList()) {
                    if (appTable.getEntity() == null || !appTable.getEntity().getName().equals(type)) continue;
                    var keys = appTable.getAppColumns().stream().filter(com.servpp.lang.models.app.AppColumn::isPrimaryKey).toList();
                    return keys.size() == 1 && !keys.get(0).isObjectBacked() && keys.get(0).getName() != null
                            && keys.get(0).getName().equalsIgnoreCase(rest);
                }
            }
            return false;
        }


        /** An association path whose next segments name the APP-only identity of the associated type (holder_accountrowid). */
        private record Nested(List<Step> steps, SppClass type) { }

        private Nested nestedPlatformKey(String column) {
            if (!column.contains("_")) return null;
            String[] segments = column.split("_");
            var steps = new ArrayList<Step>();
            SppClass current = entity;
            for (int i = 0; i < segments.length - 1; i++) {
                SppField field = match(current, segments[i]);
                if (field == null || !(field.getType() instanceof SppClass next) || !isAssociation(field)) return null;
                steps.add(new Step(current, field));
                String rest = String.join("_", java.util.Arrays.copyOfRange(segments, i + 1, segments.length));
                if (platformKey(next.getName(), rest)) return new Nested(steps, next);
                current = next;
            }
            return null;
        }

        private String readNested(Nested nested) {
            var code = new StringBuilder();
            String current = "m";
            for (int i = 0; i < nested.steps().size(); i++) {
                String var = "t" + i;
                code.append("        var ").append(var).append(" = ").append(current).append(".get").append(accessor(nested.steps().get(i).field())).append("();\n");
                code.append("        if (").append(var).append(" == null) return null;\n");
                current = var;
            }
            return code.append("        return ").append(current).append(".sppStorageIdentity();\n").toString();
        }

        private String writeNested(Nested nested) {
            var code = new StringBuilder("        if (v == null) return;\n");
            String current = "m";
            for (int i = 0; i < nested.steps().size(); i++) {
                var field = nested.steps().get(i).field();
                String var = "t" + i;
                code.append("        var ").append(var).append(" = ").append(current).append(".get").append(accessor(field)).append("();\n");
                code.append("        if (").append(var).append(" == null) { ").append(var).append(" = new ").append(javaType(field)).append("(); ")
                        .append(current).append(".set").append(accessor(field)).append("(").append(var).append("); }\n");
                current = var;
            }
            return code.append("        RepositoryParticipantSnapshots.attachIdentity(").append(current).append(", ")
                    .append(str(nested.type().getName())).append(", v.toString());\n").toString();
        }

        /** The owner column of an owner-scoped member table: the row identity carries it, the model does not. */
        private boolean ownerColumn(String column) {
            return com.servpp.lang.models.MemberStorage.OWNER_COLUMN.equals(column)
                    && com.servpp.lang.models.MemberStorage.ownerScoped(domain, table.businessType());
        }

        private String readCase(int index, String column) {
            if (ownerColumn(column)) return "        return null;\n";
            var steps = path(column);
            var code = new StringBuilder();
            String[] segments = column.split("_");
            // The platform identity of the entity itself answers a key column that has no property.
            if (platformKey(entity.getName(), column))
                code.append("        { var id = m.sppStorageIdentity(); if (id != null) return id; }\n");
            if (steps == null) {
                var nested = nestedPlatformKey(column);
                return code.append(nested == null ? "        return null;\n" : readNested(nested)).toString();
            }
            // A nested JSON fact travels with the member, unlike a separately stored association.
            if (steps.size() == 1 && isAssociation(steps.get(0).field())
                    && !(table.columns().get(index).json(table)
                         && com.servpp.lang.models.MemberStorage.isStoredMember(domain, entity)))
                return code.append("        return null;\n").toString();
            String current = "m";
            for (int i = 0; i < steps.size(); i++) {
                var step = steps.get(i);
                String var = "t" + i;
                if (i > 0 && platformKey(step.owner().getName(), String.join("_", java.util.Arrays.copyOfRange(segments, i, segments.length))))
                    code.append("        { var id = ").append(current).append(".sppStorageIdentity(); if (id != null) return id; }\n");
                if (i == steps.size() - 1) code.append("        return ").append(current).append(".get").append(accessor(step.field())).append("();\n");
                else {
                    code.append("        var ").append(var).append(" = ").append(current).append(".get").append(accessor(step.field())).append("();\n");
                    code.append("        if (").append(var).append(" == null) return null;\n");
                    current = var;
                }
            }
            return code.toString();
        }

        private String writeCase(int index, String column) {
            if (ownerColumn(column)) return "        // the owning array and owner: part of the row identity, not a fact of the model\n";
            var steps = path(column);
            var code = new StringBuilder();
            String[] segments = column.split("_");
            boolean plain = steps != null && steps.size() == 1;
            String keyType = entity.getName();
            if (steps == null || plain && javaType(steps.get(0).field()) == null) {
                if (platformKey(keyType, column))
                    code.append("        if (v != null) RepositoryParticipantSnapshots.attachIdentity(m, ").append(str(keyType)).append(", v.toString());\n");
                else if (steps == null) {
                    var nested = nestedPlatformKey(column);
                    return code.append(nested == null ? "        // no fact of the model: the column is stored only\n" : writeNested(nested)).toString();
                }
                else return code.append("        // fact type not set from a column\n").toString();
                return code.toString();
            }
            if (plain) {
                var field = steps.get(0).field();
                if (isAssociation(field)) return code.append("        // an association is not set from a column\n").toString();
                code.append("        m.set").append(accessor(field)).append("(").append(readColumn(field)).append(");\n");
                return code.toString();
            }
            String current = "m";
            for (int i = 0; i < steps.size(); i++) {
                var step = steps.get(i);
                if (i < steps.size() - 1) {
                    if (platformKey(step.owner().getName(), String.join("_", java.util.Arrays.copyOfRange(segments, i, segments.length))))
                        code.append("        if (v != null) { RepositoryParticipantSnapshots.attachIdentity(").append(current).append(", ")
                                .append(str(step.owner().getName())).append(", v.toString()); return; }\n");
                    String type = javaType(step.field());
                    String var = "t" + i;
                    code.append("        var ").append(var).append(" = ").append(current).append(".get").append(accessor(step.field())).append("();\n");
                    code.append("        if (").append(var).append(" == null) {\n            if (v == null) return;\n            ")
                            .append(var).append(" = new ").append(type).append("();\n            ").append(current).append(".set")
                            .append(accessor(step.field())).append("(").append(var).append(");\n        }\n");
                    current = var;
                } else {
                    String type = javaType(step.field());
                    if (type == null) return code.append("        // fact type not set from a column\n").toString();
                    code.append("        ").append(current).append(".set").append(accessor(step.field())).append("(").append(readColumn(step.field())).append(");\n");
                }
            }
            return code.toString();
        }

        String source() {
            var columns = table.columns();
            var role = catalog.roleStorage().get(table.businessType());
            j.append("package ").append(pkg).append(";\n\n");
            j.append("import com.servpp.service.repository.RepositoryParticipantSnapshots;\n");
            j.append("import com.servpp.service.repository.RowValues;\n");
            j.append("import com.servpp.service.repository.TableOps;\n\n");
            j.append("/** Stored form of APP table ").append(table.name()).append(" (").append(table.businessType()).append("), generated. */\n");
            j.append("public final class ").append(className).append(" extends TableOps {\n");
            j.append("    private static final String[] COLUMNS = ").append(array(columns.stream().map(AppDdlCatalog.Column::name).toList())).append(";\n");
            j.append("    private static final String[] NORMALIZED = ").append(array(columns.stream().map(c -> norm(c.name())).toList())).append(";\n");
            j.append("    private static final String[] TYPES = ").append(array(columns.stream().map(c -> c.type() == null ? "" : c.type()).toList())).append(";\n");
            j.append("    private static final boolean[] OBJECT_BACKED = ").append(bools(columns.stream().map(AppDdlCatalog.Column::objectBacked).toList())).append(";\n");
            j.append("    private static final boolean[] JSON = ").append(bools(columns.stream().map(c -> c.json(table)).toList())).append(";\n");
            j.append("    private static final String[] KEYS = ").append(array(table.primaryKeys())).append(";\n");
            j.append("    private static final TableOps.Owner[] OWNERS = {").append(String.join(", ", owners)).append("};\n");
            if (role == null) j.append("    private static final TableOps.Role ROLE = null;\n");
            else j.append("    private static final TableOps.Role ROLE = new TableOps.Role(").append(str(role.type())).append(", ")
                    .append(str(role.primaryKey())).append(", ").append(role.independent()).append(", ").append(str(role.performerTable()))
                    .append(", java.util.List.of(").append(role.performers().stream().map(p -> str(p.slot())).collect(Collectors.joining(", "))).append("));\n");
            j.append("\n    @Override public String businessType() { return ").append(str(table.businessType())).append("; }\n");
            j.append("    @Override public String name() { return ").append(str(table.name())).append("; }\n");
            j.append("    @Override public boolean versioned() { return ").append(table.versioned()).append("; }\n");
            if (table.invocationCache()) j.append("    @Override public boolean readCached() { return true; }\n");
            if (table.sharedCache() != null) j.append("    @Override public String sharedReadCache() { return ").append(str(table.sharedCache())).append("; }\n");
            j.append("    @Override protected String[] columns() { return COLUMNS; }\n");
            j.append("    @Override protected String[] normalizedColumns() { return NORMALIZED; }\n");
            j.append("    @Override protected String[] types() { return TYPES; }\n");
            j.append("    @Override protected boolean[] objectBacked() { return OBJECT_BACKED; }\n");
            j.append("    @Override protected boolean[] json() { return JSON; }\n");
            j.append("    @Override protected String[] keys() { return KEYS; }\n");
            j.append("    @Override protected String[] platformKeys() { return new String[]").append(array(table.primaryKeys().size() == 1 ? table.platformPrimaryKeys() : List.of())).append("; }\n");
            j.append("    @Override protected TableOps.Role role() { return ROLE; }\n");
            j.append("    @Override protected TableOps.Owner[] owners() { return OWNERS; }\n");
            if (ownerColumn(com.servpp.lang.models.MemberStorage.OWNER_COLUMN))
                j.append("    @Override public String memberOwnerColumn() { return ").append(str(com.servpp.lang.models.MemberStorage.OWNER_COLUMN)).append("; }\n");
            var keyConditions = table.primaryKeys().stream().map(key -> "p." + RepositoryQueries.identifier(key) + " = ?").toList();
            var keyOrder = RepositoryQueries.keyOrder(table);
            var selects = List.of(
                    RepositoryQueries.select(table, catalog, keyConditions, keyOrder, 0, false),
                    RepositoryQueries.select(table, catalog, keyConditions, keyOrder, 0, true),
                    RepositoryQueries.select(table, catalog, List.of(), keyOrder, 0, false));
            j.append("    private static final String HEAD = ").append(str(RepositoryQueries.select(table, catalog, List.of(), new LinkedHashMap<>(), 0, false))).append(";\n");
            j.append("    private static final String ORDER_BY = ").append(str(keyOrder.isEmpty() ? "" : " order by " + keyOrder.keySet().stream()
                    .map(key -> "p." + RepositoryQueries.identifier(key)).collect(Collectors.joining(", ")))).append(";\n");
            j.append("    @Override protected String selectHead() { return HEAD; }\n");
            j.append("    @Override protected String orderBy() { return ORDER_BY; }\n");
            j.append("    private static final String[] SELECTS = ").append(array(selects)).append(";\n");
            j.append("    @Override protected String[] selects() { return SELECTS; }\n");
            var ddl = new ArrayList<>(RepositoryDdl.statements(table, catalog));
            if (entity != null) for (var field : entity.getSppFieldList())
                if (field.memberStorage() != null) ddl.addAll(field.memberStorage().ddl());
            for (var member : com.servpp.lang.models.MemberStorage.played(domain))
                if (member.element().getName().equals(table.businessType())) ddl.addAll(member.ddl());
            j.append("    private static final String[] DDL = ").append(array(ddl)).append(";\n");
            j.append("    private static final String[] DDL_POSTGRES = ").append(array(withStorage(RepositoryDdl.postgres(ddl), RepositoryDdl.storageSql(table)))).append(";\n");
            j.append("    @Override public String[] ddl(boolean postgres) { return postgres ? DDL_POSTGRES : DDL; }\n");
            j.append("    @Override public Object create() { return new ").append(entityType()).append("(); }\n");
            j.append("    @Override public Class<?> modelClass() { return ").append(entityType()).append(".class; }\n\n");
            // The models that read and write this table: the entity, then other domains' views of the same business type.
            var models = new ArrayList<SppClass>();
            models.add(entity);
            models.addAll(foreignViews());
            String ownModel = model;
            SppClass own = entity;
            j.append("    @Override protected Object read(Object model, int column) {\n");
            j.append("        if (model instanceof java.util.Map<?, ?> facts) return factOf(facts, COLUMNS[column]);\n");
            for (int k = 0; k < models.size(); k++) {
                select(models.get(k), ownModel, own);
                j.append("        if (model instanceof ").append(entityType()).append(" m) return switch (column) {\n");
                for (int i = 0; i < columns.size(); i++) j.append("            case ").append(i).append(" -> r").append(k == 0 ? "" : "v" + k + "_").append(i).append("(m);\n");
                j.append("            default -> null;\n        };\n");
            }
            j.append("        throw new IllegalStateException(\"PERSISTENCE_MODEL_NOT_GENERATED: \" + model.getClass().getName());\n    }\n\n");
            j.append("    @Override protected void write(Object model, int column, Object v) {\n");
            for (int k = 0; k < models.size(); k++) {
                select(models.get(k), ownModel, own);
                j.append("        if (model instanceof ").append(entityType()).append(" m) {\n            switch (column) {\n");
                for (int i = 0; i < columns.size(); i++) j.append("                case ").append(i).append(" -> w").append(k == 0 ? "" : "v" + k + "_").append(i).append("(m, v);\n");
                j.append("                default -> { }\n            }\n            return;\n        }\n");
            }
            j.append("    }\n\n");
            j.append("    @Override public Object createView(Class<?> type) {\n");
            for (int k = 1; k < models.size(); k++) {
                select(models.get(k), ownModel, own);
                j.append("        if (type == ").append(entityType()).append(".class) return new ").append(entityType()).append("();\n");
            }
            j.append("        return null;\n    }\n\n");
            for (int k = 0; k < models.size(); k++) {
                select(models.get(k), ownModel, own);
                String prefix = k == 0 ? "" : "v" + k + "_";
                for (int i = 0; i < columns.size(); i++) {
                    String column = columns.get(i).name();
                    j.append("    private static Object r").append(prefix).append(i).append("(").append(entityType()).append(" m) {\n").append(readCase(i, column)).append("    }\n");
                    j.append("    private static void w").append(prefix).append(i).append("(").append(entityType()).append(" m, Object v) {\n").append(writeCase(i, column)).append("    }\n");
                }
            }
            storedFacts(models, ownModel, own);
            select(own, ownModel, own);
            j.append("}\n");
            return j.toString();
        }

        // ----- stored facts (NGR S3 writes): the decisions the repository applies when it stores a participant of
        // this business type, resolved here from APP: facts kept out, facts stored as JSON snapshots, the reference
        // form of a queried table (its object-backed key facts) and the key facts of a ledger identity.

        /** One step of a key fact path: a property of the model, or the storage identity of its owner. */
        private record KeyStep(SppField field, SppClass owner) { boolean identity() { return field == null; } }

        /** The key fact path of an object-backed key column on the current model (APP flattened column names). */
        private List<KeyStep> keyPath(String column) {
            String prefix = entity.getName() + ".";
            String key = column.startsWith(prefix) ? column.substring(prefix.length()) : column;
            var steps = new ArrayList<KeyStep>();
            if (key.contains(".")) {
                SppClass current = entity;
                for (String segment : key.split("\\.")) {
                    if (segment.equals("@storageIdentity")) { steps.add(new KeyStep(null, current)); return steps; }
                    SppField field = current == null ? null : current.getField(segment);
                    if (field == null) return null;
                    steps.add(new KeyStep(field, current));
                    current = field.getType() instanceof SppClass next ? next : null;
                }
                return steps;
            }
            for (SppField field : entity.getSppFieldList()) if (field.getName().equalsIgnoreCase(key)) return List.of(new KeyStep(field, entity));
            String[] segments = key.split("_");
            SppClass current = entity;
            for (int index = 0; index < segments.length; index++) {
                if (current == null) return null;
                String remaining = String.join("_", java.util.Arrays.copyOfRange(segments, index, segments.length));
                var role = catalog.roleStorage().get(current.getName());
                if (role != null && role.independent() && role.primaryKey().equalsIgnoreCase(remaining)
                        || role == null && index > 0 && foreignIndependentKey(current, remaining)) {
                    steps.add(new KeyStep(null, current));
                    return steps;
                }
                SppField found = null;
                for (SppField field : current.getSppFieldList()) if (field.getName().equalsIgnoreCase(segments[index])) { found = field; break; }
                if (found == null) return null;
                steps.add(new KeyStep(found, current));
                current = found.getType() instanceof SppClass next && found.getArrayDimension() == 0 ? next : null;
            }
            return steps;
        }

        /**
         * A reference to an independent-identity participant stored by another domain (a Reference view of a role or
         * entity whose APP table has one platform primary key): the foreign-key column holds that private identity.
         */
        private boolean foreignIndependentKey(SppClass referenced, String column) {
            var table = domain.resolveAppTable(referenced.getName());
            if (table == null || !table.isIndependentIdentity()) return false;
            var platformKeys = table.getAppColumns().stream()
                    .filter(appColumn -> appColumn.isPrimaryKey() && !appColumn.isObjectBacked()).toList();
            return platformKeys.size() == 1 && platformKeys.get(0).getName().equalsIgnoreCase(column);
        }

        /** Statements that walk {@code steps} from {@code m}: into the nested key map, or appended to a flat list. */
        private String keyWalk(List<KeyStep> steps, boolean nested) {
            var code = new StringBuilder();
            String current = "m";
            String cursor = "keys";
            for (int i = 0; i < steps.size(); i++) {
                var step = steps.get(i);
                boolean last = i == steps.size() - 1;
                if (step.identity()) {
                    if (nested) code.append("            identityKey(").append(cursor).append(", ").append(str(step.owner().getName())).append(", ").append(current).append(");\n");
                    else code.append("            values.add(identityOf(").append(current).append(", ").append(str(step.owner().getName())).append("));\n");
                    break;
                }
                String value = current + ".get" + accessor(step.field()) + "()";
                if (last) {
                    if (nested) code.append("            ").append(cursor).append(".put(").append(str(step.field().getName())).append(", ").append(value).append(");\n");
                    else code.append("            values.add(").append(value).append(");\n");
                } else {
                    String var = "k" + i;
                    code.append("            var ").append(var).append(" = ownerOf(").append(value).append(");\n");
                    if (nested) {
                        String next = "c" + i;
                        code.append("            var ").append(next).append(" = nested(").append(cursor).append(", ").append(str(step.field().getName())).append(");\n");
                        cursor = next;
                    }
                    current = var;
                }
            }
            return "        {\n" + code + "        }\n";
        }

        private void storedFacts(List<SppClass> models, String ownModel, SppClass own) {
            j.append("\n    private static final String[] EXCLUDED = ").append(array(table.excludedFacts())).append(";\n");
            j.append("    private static final String[] SNAPSHOT_FACTS = ").append(array(table.snapshotFacts())).append(";\n");
            j.append("    @Override public String[] excludedFacts() { return EXCLUDED; }\n");
            j.append("    @Override public String[] snapshotFacts() { return SNAPSHOT_FACTS; }\n");
            j.append("    @Override public boolean queried() { return ").append(!table.queryService().isBlank()).append("; }\n");
            j.append("    @Override public boolean platformKeyed() { return ").append(!table.platformPrimaryKeys().isEmpty()).append("; }\n");
            j.append("    @Override public boolean objectKeyed() { return ").append(!table.objectBackedPrimaryKeys().isEmpty()).append("; }\n");
            var keys = new StringBuilder();
            var flat = new StringBuilder();
            for (SppClass view : models) {
                select(view, ownModel, own);
                var nested = new StringBuilder();
                var values = new StringBuilder();
                boolean unmapped = false;
                for (String column : table.objectBackedPrimaryKeys()) {
                    var steps = keyPath(column);
                    if (steps == null) {
                        String failure = "            throw new IllegalStateException(" + str("PARTICIPANT_IDENTITY_COLUMN_UNMAPPED: " + column) + ");\n";
                        nested.append(failure);
                        values.append(failure);
                        unmapped = true;
                        break;
                    }
                    nested.append(keyWalk(steps, true));
                    values.append(keyWalk(steps, false));
                }
                keys.append("        if (model instanceof ").append(entityType()).append(" m) {\n");
                keys.append("            var keys = new java.util.LinkedHashMap<String, Object>();\n").append(nested);
                if (!unmapped) keys.append("            return keys;\n");
                keys.append("        }\n");
                flat.append("        if (model instanceof ").append(entityType()).append(" m) {\n");
                flat.append("            var values = new java.util.ArrayList<Object>();\n").append(values);
                if (!unmapped) flat.append("            return values;\n");
                flat.append("        }\n");
            }
            String missing = "        throw new IllegalStateException(\"PERSISTENCE_MODEL_NOT_GENERATED: \" + model.getClass().getName());\n";
            j.append("    @Override public java.util.Map<String, Object> referenceKeys(Object model) {\n").append(keys).append(missing).append("    }\n");
            j.append("    @Override public java.util.List<Object> keyFacts(Object model) {\n").append(flat).append(missing).append("    }\n");
        }
        /** Emits for {@code view} (a model of {@code own}'s business type) from here on. */
        private void select(SppClass view, String ownModel, SppClass own) {
            entity = view;
            model = view == own ? ownModel : view.getBasePackage() + "." + view.getDomainName() + ".model";
        }

        /** Other domains' classes of this table's business type (their views read and write the same rows). */
        private List<SppClass> foreignViews() {
            var views = new ArrayList<SppClass>();
            var project = domain.getProject();
            if (project == null) return views;
            for (SppDomain other : project.getSppDomainMap().values()) {
                if (other == domain) continue;
                if (other.getSppClass(entity.getName()) instanceof SppClass view && view != entity && !view.getSppFieldList().isEmpty()
                        && view.getBasePackage() != null && view.getDomainName() != null && view.getDomainName().equals(other.getName()))
                    views.add(view);
            }
            return views;
        }

        private static String array(List<String> values) {
            return "{" + values.stream().map(RepositoryTableGenerator::str).collect(Collectors.joining(", ")) + "}";
        }

        private static String bools(List<Boolean> values) {
            return "{" + values.stream().map(String::valueOf).collect(Collectors.joining(", ")) + "}";
        }
    }

    private static java.util.List<String> withStorage(java.util.List<String> postgres, String storage) {
        if (storage == null) return postgres;
        var all = new java.util.ArrayList<>(postgres);
        all.add(storage);
        return all;
    }
}
