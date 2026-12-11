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
        String pkg = basePackage + "." + domain.getName() + ".straight";
        String model = basePackage + "." + domain.getName() + ".model";
        for (DbTable table : ddl.getTableList().getArrayList()) {
            var source = emit(table, pkg, model);
            if (source == null) continue;
            String entity = table.getAppTable().getEntity().getName();
            String className = entity + "Straight";
            File dir = new File(javaOutput, pkg.replace('.', '/'));
            Files.createDirectories(dir.toPath());
            Files.writeString(new File(dir, className + ".java").toPath(), source, StandardCharsets.UTF_8);
            var keys = new ArrayList<String>();
            for (Object key : table.getPrimaryKeys().getArrayList()) keys.add(((DbColumn<?>) key).getName());
            domain.getStraightTables().put(entity, new StraightTable(entity, pkg + "." + className, table.getAppTable().getName(), keys));
        }
    }

    private record Col(String name, String type, String accessor) { }

    private static String javaType(SppField field) {
        String declared = field.getJavaType();
        String boxed = TYPES.get(declared);
        return boxed != null ? boxed : MORE_TYPES.get(declared);
    }

    private static String emit(DbTable table, String pkg, String model) {
        var appTable = table.getAppTable();
        var entity = appTable.getEntity();
        if (!appTable.isVersioned() || appTable.getPerformerTable() != null || appTable.isIndependentIdentity()
                || !appTable.getRecordAutos().isEmpty() || entity.getReferenceSource() != null
                || table.getPrimaryKeys() == null || table.getPrimaryKeys().getArrayList().isEmpty()) return null;
        var columns = new ArrayList<Col>();
        for (Object item : table.getColumns().getArrayList()) {
            var column = (DbColumn<?>) item;
            if (!(column.getField() instanceof SppField field) || !column.isObjectBacked() || !field.isStoredHere()
                    || field.isQuantum() || field.isSnapshotStorageFact() || field.getArrayDimension() != 0
                    || !field.getName().equals(column.getName()) || !field.getName().matches("[a-z][A-Za-z0-9]*")) return null;
            String type = javaType(field);
            if (type == null) return null;
            columns.add(new Col(column.getName(), type, Character.toUpperCase(field.getName().charAt(0)) + field.getName().substring(1)));
        }
        var names = columns.stream().map(Col::name).toList();
        for (SppField field : entity.getSppFieldList()) if (!names.contains(field.getName())) return null;
        if (columns.size() != entity.getSppFieldList().size()) return null;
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
        j.append("    private static Integer getInt(ResultSet rs, int i) throws SQLException { int x = rs.getInt(i); return rs.wasNull() ? null : x; }\n\n");
        // copy / restore
        j.append("    /** Typed copy of a participant, for rollback. */\n");
        j.append("    public static ").append(e).append(" copy(").append(e).append(" s) {\n");
        j.append("        if (s == null) return null;\n        ").append(e).append(" r = new ").append(e).append("();\n        restore(r, s);\n        return r;\n    }\n\n");
        j.append("    public static void restore(").append(e).append(" r, ").append(e).append(" s) {\n        if (r == null || s == null) return;\n");
        for (var c : columns) j.append("        r.set").append(c.accessor()).append("(s.get").append(c.accessor()).append("());\n");
        j.append("    }\n}\n");
        return j.toString();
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
            default -> "rs.getObject(" + i + ", " + c.type() + ".class)";
        };
    }

    private static String setter(Col c, String index, String value) {
        return switch (c.type()) {
            case "String" -> "p.setString(" + index + ", " + value + ");";
            case "Long" -> "{ Long x = " + value + "; if (x == null) p.setNull(" + index + ", Types.BIGINT); else p.setLong(" + index + ", x); }";
            case "Integer" -> "{ Integer x = " + value + "; if (x == null) p.setNull(" + index + ", Types.INTEGER); else p.setInt(" + index + ", x); }";
            default -> "p.setObject(" + index + ", " + value + ");";
        };
    }
}
