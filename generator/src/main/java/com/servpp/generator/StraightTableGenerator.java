package com.servpp.generator;

import com.servpp.generator.db.DDLGenerator;
import com.servpp.generator.db.DbColumn;
import com.servpp.generator.db.DbTable;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppField;
import com.servpp.lang.models.app.StraightTable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Emits one typed table helper per eligible APP table for the straight-line scenario path ({@code scenarioPath: straight}):
 * lock/read by primary key, versioned upsert, copy and restore, all with typed JDBC code and no reflection. A table
 * qualifies when it uses the version column and every column is a plain scalar fact of the entity. Other tables keep
 * the generic repository.
 */
final class StraightTableGenerator {
    private static final Map<String, String> TYPES = Map.of(
            "String", "String", "java.lang.String", "String",
            "long", "Long", "Long", "Long", "java.lang.Long", "Long",
            "int", "Integer", "Integer", "Integer", "java.lang.Integer", "Integer");
    private static final Map<String, String> MORE_TYPES = Map.of(
            "short", "Short", "boolean", "Boolean", "Boolean", "Boolean",
            "BigDecimal", "java.math.BigDecimal", "java.math.BigDecimal", "java.math.BigDecimal",
            "double", "Double");

    private StraightTableGenerator() { }

    static void generate(SppDomain domain, DDLGenerator ddl, File javaOutput, String basePackage) throws IOException {
        if (!domain.getRuleBlock().isStraightScenarioPath()) return;
        boolean direct = domain.getRuleBlock().isDirectScenarioPath();
        String pkg = basePackage + "." + domain.getName() + ".straight";
        String model = basePackage + "." + domain.getName() + ".model";
        for (DbTable table : ddl.getTableList().getArrayList()) {
            var generated = emit(table, pkg, model);
            if (generated == null) continue;
            String entity = table.getAppTable().getEntity().getName();
            String className = entity + "Straight";
            File dir = new File(javaOutput, pkg.replace('.', '/'));
            Files.createDirectories(dir.toPath());
            Files.writeString(new File(dir, className + ".java").toPath(), generated.source(), StandardCharsets.UTF_8);
            var keys = new ArrayList<String>();
            for (Object key : table.getPrimaryKeys().getArrayList()) keys.add(((DbColumn<?>) key).getName());
            domain.getStraightTables().put(entity, new StraightTable(entity, pkg + "." + className,
                    table.getAppTable().getName(), keys, direct || generated.blockEligible()));
        }
    }

    private record Col(String name, String type, String accessor) { }
    private record GeneratedTable(String source, boolean blockEligible) { }

    private static String blockJavaType(SppField field) {
        String declared = field.getJavaType();
        return TYPES.getOrDefault(declared, MORE_TYPES.get(declared));
    }

    private static String javaType(SppField field, String model) {
        String declared = field.getJavaType();
        String boxed = TYPES.get(declared);
        if (boxed != null) return boxed;
        // Whole scenarios also map dates and plain enums stored by their wire value.
        if ("java.time.LocalDate".equals(declared)) return "java.time.LocalDate";
        if ("boolean".equals(declared) || "Boolean".equals(declared)) return "Boolean";
        if (field.getType() instanceof com.servpp.lang.models.SppEnum e && e.getValueFields().isEmpty()
                && !e.preservesUnknownWireValues() && e.getItems().stream().allMatch(item -> item.getAliases().isEmpty()))
            return ENUM + model + "." + e.getName();
        return MORE_TYPES.get(declared);
    }

    private static final String ENUM = "enum:";

    private static GeneratedTable emit(DbTable table, String pkg, String model) {
        var appTable = table.getAppTable();
        var entity = appTable.getEntity();
        if (!appTable.isVersioned() || appTable.getPerformerTable() != null || appTable.isIndependentIdentity()
                || !appTable.getRecordAutos().isEmpty() || entity.getReferenceSource() != null
                || table.getPrimaryKeys() == null || table.getPrimaryKeys().getArrayList().isEmpty()) return null;
        var columns = new ArrayList<Col>();
        boolean blockEligible = true;
        for (Object item : table.getColumns().getArrayList()) {
            var column = (DbColumn<?>) item;
            if (!(column.getField() instanceof SppField field) || !column.isObjectBacked() || !field.isStoredHere()
                    || field.isQuantum() || field.isSnapshotStorageFact() || field.getArrayDimension() != 0
                    || !field.getName().equals(column.getName()) || !field.getName().matches("[a-z][A-Za-z0-9]*")) return null;
            String type = javaType(field, model);
            if (type == null) return null;
            blockEligible &= blockJavaType(field) != null;
            columns.add(new Col(column.getName(), type, Character.toUpperCase(field.getName().charAt(0)) + field.getName().substring(1)));
        }
        var names = columns.stream().map(Col::name).toList();
        // Direct path: quantum facts live in the quantum store, not in columns; they are read from the ledger.
        var quantum = new ArrayList<Col>();
        for (SppField field : entity.getSppFieldList()) {
            if (names.contains(field.getName())) continue;
            if (!field.isQuantum() || field.getArrayDimension() != 0 || !"Long".equals(TYPES.get(field.getJavaType()))
                    || !field.getName().matches("[a-z][A-Za-z0-9]*")) return null;
            quantum.add(new Col(field.getName(), "Long", Character.toUpperCase(field.getName().charAt(0)) + field.getName().substring(1)));
        }
        if (columns.size() + quantum.size() != entity.getSppFieldList().size()
                || !quantum.isEmpty() && table.getPrimaryKeys().getArrayList().size() != 1) return null;
        var keys = new ArrayList<Col>();
        for (Object item : table.getPrimaryKeys().getArrayList()) {
            var key = columns.stream().filter(c -> c.name().equals(((DbColumn<?>) item).getName())).findFirst().orElse(null);
            if (key == null) return null;
            keys.add(key);
        }
        String cls = entity.getName() + "Straight", e = model + "." + entity.getName();
        var j = new StringBuilder();
        j.append("package ").append(pkg).append(";\n\n");
        j.append("import com.servpp.service.straight.StraightTx;\nimport java.sql.PreparedStatement;\nimport java.sql.ResultSet;\n");
        j.append("import java.sql.SQLException;\nimport java.sql.Types;\n\n");
        j.append("/** Typed rows of APP table ").append(appTable.getName()).append(" for the straight-line scenario path (generated). */\n");
        j.append("public final class ").append(cls).append(" {\n");
        j.append("    public static final String TABLE = \"").append(appTable.getName()).append("\";\n");
        j.append("    private static final String COLUMNS = ").append(joined(columns, "")).append(";\n");
        j.append("    private static final String WHERE = ").append(where(keys)).append(";\n");
        j.append("    private static final String SELECT = \"select \" + COLUMNS + \", spp_version from \" + TABLE + \" where \" + WHERE");
        j.append(";\n    private static final String LOCK = SELECT + \" for update\";\n");
        var nonKeys = columns.stream().filter(c -> !keys.contains(c)).toList();
        j.append("    private static final String UPDATE = \"update \" + TABLE + \" set \" + ").append(assignments(nonKeys));
        j.append("\"spp_version = spp_version + 1 where \" + WHERE;\n");
        j.append("    private static final String UPDATE_IF = UPDATE + \" and spp_version = ?\";\n");
        j.append("    private static final String INSERT = \"insert into \" + TABLE + \" (\" + COLUMNS + \", spp_version) values (\" + \"")
                .append("?, ".repeat(columns.size())).append("0)\";\n");
        j.append("    private static final String EXISTS = \"select 1 from \" + TABLE + \" where \" + WHERE;\n\n");
        j.append("    private ").append(cls).append("() { }\n\n");
        j.append("    private static boolean keyComplete(").append(e).append(" v) {\n        return ");
        j.append(String.join(" && ", keys.stream().map(k -> "v.get" + k.accessor() + "() != null").toList())).append(";\n    }\n\n");
        j.append("    private static int bindKey(PreparedStatement p, ").append(e).append(" v, int i) throws SQLException {\n");
        for (var k : keys) j.append("        ").append(setter(k, "i++", "v.get" + k.accessor() + "()")).append("\n");
        j.append("        return i;\n    }\n\n");
        // lock
        j.append("    /** Reads (and, when {@code forUpdate}, locks) the row of {@code v}'s key into {@code v}; the version is remembered in {@code tx}. */\n");
        j.append("    public static void read(StraightTx tx, ").append(e).append(" v, boolean forUpdate) throws SQLException {\n");
        j.append("        if (!keyComplete(v)) return;\n");
        j.append("        try (PreparedStatement p = tx.connection().prepareStatement(forUpdate ? LOCK : SELECT)) {\n");
        j.append("            bindKey(p, v, 1);\n");
        j.append("            try (ResultSet rs = p.executeQuery()) {\n");
        j.append("                if (rs.next()) {\n");
        int i = 1;
        for (var c : columns) j.append("                    v.set").append(c.accessor()).append("(").append(getter(c, i++)).append(");\n");
        j.append("                    tx.remember(TABLE, v, rs.getLong(").append(i).append("));\n");
        j.append("                }\n");
        j.append("            }\n        }\n    }\n\n");
        // save
        j.append("    /** Versioned upsert: checked against the version read in this transaction, else update-then-insert. */\n");
        j.append("    public static void save(StraightTx tx, ").append(e).append(" v) {\n");
        j.append("        if (!keyComplete(v)) return;\n");
        j.append("        boolean known = tx.known(TABLE, v);\n        long version = known ? tx.version(TABLE, v) : -1;\n");
        j.append("        try {\n");
        j.append("            if (!known || version >= 0) {\n");
        j.append("                int n;\n");
        j.append("                try (PreparedStatement p = tx.connection().prepareStatement(known ? UPDATE_IF : UPDATE)) {\n");
        j.append("                    int i = 1;\n");
        for (var c : nonKeys) j.append("                    ").append(setter(c, "i++", "v.get" + c.accessor() + "()")).append("\n");
        j.append("                    i = bindKey(p, v, i);\n");
        j.append("                    if (known) p.setLong(i, version);\n");
        j.append("                    n = p.executeUpdate();\n                }\n");
        j.append("                if (n == 1) { if (known) tx.remember(TABLE, v, version + 1); return; }\n");
        j.append("                if (known) throw new IllegalStateException(exists(tx, v) ? \"PERSISTENCE_VERSION_CONFLICT\" : \"PERSISTENCE_NOT_FOUND\");\n");
        j.append("            }\n");
        j.append("            try (PreparedStatement p = tx.connection().prepareStatement(INSERT)) {\n");
        j.append("                int i = 1;\n");
        for (var c : columns) j.append("                ").append(setter(c, "i++", "v.get" + c.accessor() + "()")).append("\n");
        j.append("                p.executeUpdate();\n            }\n");
        j.append("            tx.remember(TABLE, v, 0);\n");
        j.append("        } catch (SQLException failure) {\n            throw new IllegalStateException(\"Cannot save APP DDL table \" + TABLE, failure);\n        }\n    }\n\n");
        j.append("    private static boolean exists(StraightTx tx, ").append(e).append(" v) throws SQLException {\n");
        j.append("        try (PreparedStatement p = tx.connection().prepareStatement(EXISTS)) {\n            bindKey(p, v, 1);\n");
        j.append("            try (ResultSet rs = p.executeQuery()) { return rs.next(); }\n        }\n    }\n\n");
        j.append("    private static Long getLong(ResultSet rs, int i) throws SQLException { long x = rs.getLong(i); return rs.wasNull() ? null : x; }\n");
        j.append("    private static Integer getInt(ResultSet rs, int i) throws SQLException { int x = rs.getInt(i); return rs.wasNull() ? null : x; }\n");
        j.append("    private static Boolean getBoolean(ResultSet rs, int i) throws SQLException { boolean x = rs.getBoolean(i); return rs.wasNull() ? null : x; }\n");
        j.append("    private static java.time.LocalDate getDate(ResultSet rs, int i) throws SQLException { java.sql.Date x = rs.getDate(i); return x == null ? null : x.toLocalDate(); }\n");
        j.append("    private static <T> T getEnum(ResultSet rs, int i, java.util.function.Function<String, T> from) throws SQLException { String x = rs.getString(i); return x == null ? null : from.apply(x); }\n");
        j.append("\n");
        // copy / restore
        j.append("    /** Typed copy of a participant, for rollback. */\n");
        j.append("    public static ").append(e).append(" copy(").append(e).append(" s) {\n");
        j.append("        if (s == null) return null;\n        ").append(e).append(" r = new ").append(e).append("();\n        restore(r, s);\n        return r;\n    }\n\n");
        j.append("    public static void restore(").append(e).append(" r, ").append(e).append(" s) {\n        if (r == null || s == null) return;\n");
        for (var c : columns) j.append("        r.set").append(c.accessor()).append("(s.get").append(c.accessor()).append("());\n");
        for (var c : quantum) j.append("        r.set").append(c.accessor()).append("(s.get").append(c.accessor()).append("());\n");
        j.append("    }\n");
        emitDirect(j, e, columns, keys, quantum, entity.getName());
        j.append("}\n");
        return new GeneratedTable(j.toString(), blockEligible && quantum.isEmpty());
    }

    /**
     * Direct scenario path members: the plain key read of a query step (auto-commit, the generic hydration read) with
     * the participant identity, the quantum facts of the row read from the ledger, and the insert of an insert step.
     */
    private static void emitDirect(StringBuilder j, String e, List<Col> columns, List<Col> keys, List<Col> quantum, String entity) {
        String keyMissing = String.join(" || ", keys.stream().map(k -> "String".equals(k.type())
                ? "missing(v.get" + k.accessor() + "(), v, \"" + k.name() + "\")" : "v.get" + k.accessor() + "() == null").toList());
        j.append("\n    private static boolean missing(String key, Object v, String path) {\n");
        j.append("        return key == null || key.isBlank() && !com.servpp.service.repository.BlankReadKeys.contains(v, path);\n    }\n\n");
        j.append("    /** Key read of a direct query step: the row's facts (all of them) and the participant identity. */\n");
        j.append("    public static boolean find(StraightTx tx, ").append(e).append(" v");
        if (!quantum.isEmpty()) j.append(", com.servpp.service.transaction.JdbcQuantumJournalStore ledger");
        j.append(") throws SQLException {\n");
        j.append("        if (").append(keyMissing).append(") { com.servpp.service.runtime.ParticipantIdentity.confirm(v, false); return false; }\n");
        j.append("        boolean found;\n");
        j.append("        try (PreparedStatement p = tx.connection().prepareStatement(SELECT)) {\n");
        j.append("            bindKey(p, v, 1);\n");
        j.append("            try (ResultSet rs = p.executeQuery()) {\n");
        j.append("                found = rs.next();\n");
        j.append("                if (found) {\n");
        int i = 1;
        for (var c : columns) j.append("                    v.set").append(c.accessor()).append("(").append(getter(c, i++)).append(");\n");
        j.append("                }\n            }\n        }\n");
        if (!quantum.isEmpty()) {
            j.append("        if (found) {\n");
            j.append("            String id = com.servpp.service.straight.StraightQuantum.objectId(v.get").append(keys.get(0).accessor()).append("());\n");
            for (var q : quantum)
                j.append("            v.set").append(q.accessor()).append("(com.servpp.service.straight.StraightQuantum.longValue(ledger.readValue(tx.connection(), \"")
                        .append(entity).append('.').append(q.name()).append("\", id)));\n");
            j.append("        }\n");
        }
        j.append("        com.servpp.service.runtime.ParticipantIdentity.confirm(v, found);\n        return found;\n    }\n\n");
        j.append("    /** Insert of a direct insert step; an existing key is PERSISTENCE_ALREADY_EXISTS, as on the generic path. */\n");
        j.append("    public static void insert(StraightTx tx, ").append(e).append(" v) {\n");
        j.append("        if (").append(String.join(" || ", keys.stream().map(k -> "v.get" + k.accessor() + "() == null").toList()))
                .append(") throw new IllegalStateException(\"PERSISTENCE_NATIVE_KEY_MISSING\");\n");
        j.append("        try (PreparedStatement p = tx.connection().prepareStatement(INSERT)) {\n");
        j.append("            int i = 1;\n");
        for (var c : columns) j.append("            ").append(setter(c, "i++", "v.get" + c.accessor() + "()")).append("\n");
        j.append("            p.executeUpdate();\n");
        j.append("        } catch (SQLException failure) {\n");
        j.append("            if (\"23505\".equals(failure.getSQLState())) throw new IllegalStateException(\"PERSISTENCE_ALREADY_EXISTS\", failure);\n");
        j.append("            throw new IllegalStateException(\"Cannot save APP DDL table \" + TABLE, failure);\n");
        j.append("        }\n    }\n");
    }

    private static String joined(List<Col> columns, String prefix) {
        return String.join(" + \", \" + ", columns.stream().map(c -> "com.servpp.service.repository.SqlIdentifiers.render(\"" + c.name() + "\")").toList());
    }

    private static String where(List<Col> keys) {
        return String.join(" + \" and \" + ", keys.stream().map(c -> "com.servpp.service.repository.SqlIdentifiers.render(\"" + c.name() + "\") + \" = ?\"").toList());
    }

    private static String assignments(List<Col> columns) {
        var out = new StringBuilder();
        for (var c : columns) out.append("com.servpp.service.repository.SqlIdentifiers.render(\"").append(c.name())
                .append("\") + \" = coalesce(?, \" + com.servpp.service.repository.SqlIdentifiers.render(\"").append(c.name()).append("\") + \"), \" + ");
        return out.toString();
    }

    private static String getter(Col c, int i) {
        return switch (c.type()) {
            case "String" -> "rs.getString(" + i + ")";
            case "Long" -> "getLong(rs, " + i + ")";
            case "Integer" -> "getInt(rs, " + i + ")";
            case "Boolean" -> "getBoolean(rs, " + i + ")";
            case "java.time.LocalDate" -> "getDate(rs, " + i + ")";
            default -> c.type().startsWith(ENUM) ? "getEnum(rs, " + i + ", " + c.type().substring(ENUM.length()) + "::fromValue)"
                    : "rs.getObject(" + i + ", " + c.type() + ".class)";
        };
    }

    private static String setter(Col c, String index, String value) {
        return switch (c.type()) {
            case "String" -> "p.setString(" + index + ", " + value + ");";
            case "Long" -> "{ Long x = " + value + "; if (x == null) p.setNull(" + index + ", Types.BIGINT); else p.setLong(" + index + ", x); }";
            case "Integer" -> "{ Integer x = " + value + "; if (x == null) p.setNull(" + index + ", Types.INTEGER); else p.setInt(" + index + ", x); }";
            case "Boolean" -> "{ Boolean x = " + value + "; if (x == null) p.setNull(" + index + ", Types.BOOLEAN); else p.setBoolean(" + index + ", x); }";
            case "java.time.LocalDate" -> "{ java.time.LocalDate x = " + value + "; if (x == null) p.setNull(" + index + ", Types.DATE); else p.setDate(" + index + ", java.sql.Date.valueOf(x)); }";
            default -> c.type().startsWith(ENUM) ? "{ var x = " + value + "; if (x == null) p.setNull(" + index + ", Types.VARCHAR); else p.setString(" + index + ", x.getValue()); }"
                    : "p.setObject(" + index + ", " + value + ");";
        };
    }
}
