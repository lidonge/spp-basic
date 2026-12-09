package com.servpp.sdk.basic;

import com.servpp.lang.models.*;
import com.servpp.sdk.CompilationException;

import java.util.*;
import java.util.stream.Collectors;

import static com.servpp.sdk.basic.TsNestEmitter.*;
import static com.servpp.sdk.basic.TsExpressions.numeric;
import com.servpp.sdk.basic.SpringDomainEmitter.Column;
import com.servpp.sdk.basic.SpringDomainEmitter.Table;

final class TsRepository {
    private final Map<String, Table> tables = new LinkedHashMap<>();

    TsRepository(SppDomain domain) throws CompilationException {
        var storage = new SpringDomainEmitter(null, domain, "spp");
        var names = new HashSet<String>();
        for (var app : new TreeMap<>(domain.getRuleBlock().getAllTables()).values()) {
            if (app.getPrimaryKeys().isEmpty() || app.getPerformerTable() != null
                    || !app.getForeignKeys().isEmpty() || !app.getAppIndexes().isEmpty())
                throw unsupported("non-scalar storage or secondary indexes on " + app.getName());
            Table table = storage.table(app);
            if (!names.add(table.name()) || tables.putIfAbsent(table.model().getName(), table) != null)
                throw unsupported("multiple bindings for " + table.name());
            if (table.hasQuantum() || table.columns().stream().anyMatch(column ->
                    column.property().contains(".") || table.model().getField(column.property()) == null
                            || column.field().getType() instanceof SppClass model && model.getType() != null))
                throw unsupported("non-scalar or quantum columns on " + table.name());
        }
        if (tables.isEmpty()) throw unsupported("a project without relational APP tables");
    }

    Table table(String model) {
        return tables.get(model);
    }

    List<String> keys(String model) {
        var table = table(model);
        return table == null ? null : table.keys().stream().map(Column::property).toList();
    }

    String schema() {
        var ddl = new StringBuilder();
        for (Table table : tables.values()) {
            var columns = new ArrayList<>(table.columns().stream().map(column -> "  " + column.name() + " "
                    + column.type() + (column.required() || table.keys().contains(column) ? " NOT NULL" : "")).toList());
            columns.add("  PRIMARY KEY (" + table.keys().stream().map(Column::name).collect(Collectors.joining(", ")) + ")");
            ddl.append("CREATE TABLE ").append(table.name()).append(" (\n")
                    .append(String.join(",\n", columns)).append("\n);\n\n");
        }
        return ddl.toString();
    }

    String emit() {
        var ts = new StringBuilder("""
                import type { Kysely } from 'kysely';
                import { decimal } from './decimal';
                import type * as model from './model';
                import { Rejection } from './problem';

                export interface Database {
                """);
        for (var table : tables.values()) {
            ts.append("  ").append(table.name()).append(": {\n");
            for (var column : table.columns()) {
                boolean required = column.required() || table.keys().contains(column);
                ts.append("    ").append(column.name()).append(": ").append(sqlType(column))
                        .append(required ? ";\n" : " | null;\n");
            }
            ts.append("  };\n");
        }
        ts.append("}\n\n");
        for (var table : tables.values()) emitTable(ts, table);
        ts.append("""
                function required<T>(value: T | null): T {
                  if (value === null) throw new Rejection('INVALID_REQUEST');
                  return value;
                }

                function storageError(error: unknown): never {
                  if (typeof error === 'object' && error !== null && 'code' in error) {
                    if (error.code === '23505') throw new Rejection('PERSISTENCE_ALREADY_EXISTS');
                    if (error.code === '22003') throw new Rejection('QUANTUM_AMOUNT_ARITHMETIC');
                    if (error.code === '23502' || error.code === '22001') throw new Rejection('INVALID_REQUEST');
                  }
                  throw error;
                }
                """);
        return ts.toString();
    }

    private static void emitTable(StringBuilder ts, Table table) {
        String model = table.model().getName();
        String argument = "(db: Kysely<Database>, value: model." + model;
        ts.append("export async function find").append(model).append(argument).append(", lock = false) {\n");
        ts.append("  if (").append(table.keys().stream().map(key -> "value." + key.property() + " === null")
                .collect(Collectors.joining(" || "))).append(") return false;\n");
        ts.append("  const query = db.selectFrom(").append(table.name()).append(").selectAll()\n")
                .append(where(table)).append(";\n")
                .append("  const row = await (lock ? query.forUpdate() : query).executeTakeFirst();\n")
                .append("  if (!row) return false;\n");
        for (var column : table.columns()) {
            String read = "row[" + column.name() + "]";
            if (numeric(column.field())) read = read + " === null ? null : decimal(" + read + ")";
            if (column.field().getType() instanceof SppEnum enumeration)
                read += " as model." + enumeration.getName() + " | null";
            ts.append("  value.").append(column.property()).append(" = ").append(read).append(";\n");
        }
        ts.append("  return true;\n}\n\n");

        ts.append("export async function insert").append(model).append(argument).append(") {\n")
                .append("  try {\n    await db.insertInto(").append(table.name()).append(").values({\n");
        for (var column : table.columns()) {
            boolean required = column.required() || table.keys().contains(column);
            ts.append("      ").append(column.name()).append(": ").append(encode(column, required)).append(",\n");
        }
        ts.append("    }).execute();\n  } catch (error) {\n    storageError(error);\n  }\n}\n\n");

        var ordinary = table.columns().stream().filter(column -> !table.keys().contains(column)).toList();
        if (!ordinary.isEmpty()) {
            ts.append("export async function update").append(model).append(argument).append(") {\n")
                    .append("  try {\n    const result = await db.updateTable(").append(table.name()).append(").set({\n");
            for (var column : ordinary)
                ts.append("      ").append(column.name()).append(": ").append(encode(column, column.required())).append(",\n");
            ts.append("    })\n").append(where(table)).append(".executeTakeFirst();\n")
                    .append("    if (result.numUpdatedRows !== 1n) throw new Rejection('PERSISTENCE_NOT_FOUND');\n")
                    .append("  } catch (error) {\n    storageError(error);\n  }\n}\n\n");
        }
        ts.append("export async function delete").append(model).append(argument).append(") {\n")
                .append("  const result = await db.deleteFrom(").append(table.name()).append(")\n")
                .append(where(table)).append(".executeTakeFirst();\n")
                .append("  if (result.numDeletedRows !== 1n) throw new Rejection('PERSISTENCE_NOT_FOUND');\n}\n\n");
    }

    private static String where(Table table) {
        return table.keys().stream().map(column -> "    .where(" + column.name() + ", '=', "
                + encode(column, true) + ")").collect(Collectors.joining("\n"));
    }

    private static String sqlType(Column column) {
        if (column.type().equals("INTEGER")) return "number";
        if (column.type().equals("BOOLEAN")) return "boolean";
        return "string";
    }

    private static String encode(Column column, boolean required) {
        String value = "value." + column.property();
        if (required) value = "required(" + value + ")";
        if (numeric(column.field())) value += (required ? "." : "?.")
                + (column.type().equals("INTEGER") ? "toNumber()" : "toString()");
        return !required && numeric(column.field()) ? value + " ?? null" : value;
    }
}
